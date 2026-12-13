package com.cinema.server;

import com.cinema.server.network.ClientSessionRegistry;
import com.cinema.server.network.SocketServer;
import com.cinema.server.repository.MovieRepository;
import com.cinema.server.repository.SeatRepository;
import com.cinema.server.repository.ShowtimeRepository;
import com.cinema.server.service.SeatHoldExpirationTask;
import com.cinema.server.service.TicketManager;
import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.enums.MessageType;
import com.cinema.shared.enums.SeatStatus;
import com.cinema.shared.enums.SeatType;
import com.cinema.shared.exception.TicketSoldOutException;
import com.cinema.shared.model.Movie;
import com.cinema.shared.model.Seat;
import com.cinema.shared.model.Showtime;
import com.cinema.shared.protocol.Message;
import com.cinema.shared.protocol.dto.HoldSeatRequest;
import com.cinema.shared.protocol.dto.HoldSeatResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.math.BigDecimal;
import java.net.Socket;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Kiểm thử chịu tải & tranh chấp (Race Condition) qua TCP Socket thật.
 */
class ConcurrencyBookingLoadTest {

    private SocketServer server;
    private SeatHoldExpirationTask expirationTask;

    @AfterEach
    void tearDown() {
        if (expirationTask != null) {
            expirationTask.close();
        }
        if (server != null) {
            server.close();
        }
    }

    private TicketManager startTestServer(int holdDurationSeconds) throws IOException {
        InMemoryMovieRepo movieRepo = new InMemoryMovieRepo();
        InMemoryShowtimeRepo showtimeRepo = new InMemoryShowtimeRepo();
        InMemorySeatRepo seatRepo = new InMemorySeatRepo();
        ClientSessionRegistry registry = new ClientSessionRegistry();

        TicketManager ticketManager = new TicketManager(
                movieRepo, showtimeRepo, seatRepo, registry, holdDurationSeconds);
        server = new SocketServer("127.0.0.1", 0, ticketManager, registry, null);
        server.start();
        return ticketManager;
    }

    @Test
    void test100ConcurrentClientsRaceForSameSeat() throws Exception {
        startTestServer(300);
        int clientCount = 100;
        int port = server.getActualPort();

        List<TestTcpClient> clients = new ArrayList<>();
        for (int i = 0; i < clientCount; i++) {
            clients.add(new TestTcpClient("127.0.0.1", port, "LOAD-" + i));
        }

        CyclicBarrier startGate = new CyclicBarrier(clientCount);
        AtomicInteger successCount = new AtomicInteger();
        AtomicInteger soldOutCount = new AtomicInteger();
        List<Throwable> unexpectedErrors = new CopyOnWriteArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(clientCount)) {
            List<Future<?>> futures = new ArrayList<>();
            for (TestTcpClient client : clients) {
                futures.add(pool.submit(() -> {
                    try {
                        startGate.await(10, TimeUnit.SECONDS);
                        Message res = client.sendAndAwait(
                                MessageType.HOLD_SEATS,
                                new HoldSeatRequest("ST-01", List.of("B5"))
                        );
                        if (res.isSuccess()) {
                            HoldSeatResponse payload = res.getPayloadAs(HoldSeatResponse.class);
                            assertNotNull(payload);
                            assertEquals(1, payload.getHeldSeats().size());
                            successCount.incrementAndGet();
                        } else if (res.getErrorCode() == ErrorCode.TICKET_SOLD_OUT) {
                            assertTrue(res.getErrorSeatIds().contains("B5"));
                            soldOutCount.incrementAndGet();
                        } else {
                            unexpectedErrors.add(new AssertionError("Lỗi không mong đợi: " + res.getErrorCode() + " - " + res.getErrorMessage()));
                        }
                    } catch (Throwable t) {
                        unexpectedErrors.add(t);
                    }
                }));
            }

            for (Future<?> f : futures) {
                f.get(20, TimeUnit.SECONDS);
            }
        } finally {
            for (TestTcpClient client : clients) {
                client.close();
            }
        }

        assertTrue(unexpectedErrors.isEmpty(), () -> "Có lỗi ngoại lệ: " + unexpectedErrors);
        assertEquals(1, successCount.get(), "Phải có đúng 1 Client đặt giữ ghế thành công");
        assertEquals(clientCount - 1, soldOutCount.get(), "99 Client còn lại phải nhận TICKET_SOLD_OUT");
    }

    @Test
    void testOverlappingMultiSeatBookingIsAtomicAndDeadlockFree() throws Exception {
        startTestServer(300);
        int port = server.getActualPort();

        try (TestTcpClient clientA = new TestTcpClient("127.0.0.1", port, "CLI-A");
             TestTcpClient clientB = new TestTcpClient("127.0.0.1", port, "CLI-B");
             ExecutorService pool = Executors.newFixedThreadPool(2)) {

            CyclicBarrier barrier = new CyclicBarrier(2);
            Future<Message> futureA = pool.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return clientA.sendAndAwait(MessageType.HOLD_SEATS,
                        new HoldSeatRequest("ST-01", List.of("B4", "B5")));
            });
            Future<Message> futureB = pool.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return clientB.sendAndAwait(MessageType.HOLD_SEATS,
                        new HoldSeatRequest("ST-01", List.of("B5", "B6")));
            });

            Message resA = futureA.get(10, TimeUnit.SECONDS);
            Message resB = futureB.get(10, TimeUnit.SECONDS);

            assertTrue(resA.isSuccess() ^ resB.isSuccess(), "Chỉ đúng 1 trong 2 Client được giữ thành công");
            Message loser = resA.isSuccess() ? resB : resA;
            assertEquals(ErrorCode.TICKET_SOLD_OUT, loser.getErrorCode());

            // Kiểm tra nguyên tắc All-or-Nothing: ghế không giao nhau của bên thua vẫn phải AVAILABLE
            Message seatsRes = clientA.sendAndAwait(MessageType.GET_SEATS, "ST-01");
            @SuppressWarnings("unchecked")
            List<Seat> seats = (List<Seat>) seatsRes.getPayload();
            String expectedFreeSeat = resA.isSuccess() ? "B6" : "B4";
            Seat freeSeat = seats.stream().filter(s -> s.getSeatId().equals(expectedFreeSeat)).findFirst().orElseThrow();
            assertEquals(SeatStatus.AVAILABLE, freeSeat.getStatus());
        }
    }

    @Test
    void testClientDisconnectAutomaticallyReleasesHeldSeats() throws Exception {
        startTestServer(300);
        int port = server.getActualPort();

        TestTcpClient client1 = new TestTcpClient("127.0.0.1", port, "CLI-1");
        Message hold1 = client1.sendAndAwait(MessageType.HOLD_SEATS, new HoldSeatRequest("ST-01", List.of("A1")));
        assertTrue(hold1.isSuccess());

        // Đóng socket đột ngột không gửi RELEASE_SEATS
        client1.close();

        try (TestTcpClient client2 = new TestTcpClient("127.0.0.1", port, "CLI-2")) {
            boolean reacquired = false;
            long deadline = System.currentTimeMillis() + 3000;
            while (System.currentTimeMillis() < deadline) {
                Message retry = client2.sendAndAwait(MessageType.HOLD_SEATS, new HoldSeatRequest("ST-01", List.of("A1")));
                if (retry.isSuccess()) {
                    reacquired = true;
                    break;
                }
                Thread.sleep(50);
            }
            assertTrue(reacquired, "Ghế A1 phải tự nhả sau khi Client 1 ngắt kết nối đột ngột");
        }
    }

    @Test
    void testHoldExpirationTaskReleasesExpiredSeats() throws Exception {
        TicketManager ticketManager = startTestServer(1); // TTL 1 giây
        expirationTask = new SeatHoldExpirationTask(ticketManager, 150L);
        expirationTask.start();

        int port = server.getActualPort();
        try (TestTcpClient client1 = new TestTcpClient("127.0.0.1", port, "CLI-TTL-1");
             TestTcpClient client2 = new TestTcpClient("127.0.0.1", port, "CLI-TTL-2")) {

            Message hold1 = client1.sendAndAwait(MessageType.HOLD_SEATS, new HoldSeatRequest("ST-01", List.of("A2")));
            assertTrue(hold1.isSuccess());

            // Ngay lập tức Client 2 chưa thể đặt A2
            Message immediate = client2.sendAndAwait(MessageType.HOLD_SEATS, new HoldSeatRequest("ST-01", List.of("A2")));
            assertFalse(immediate.isSuccess());
            assertEquals(ErrorCode.TICKET_SOLD_OUT, immediate.getErrorCode());

            // Sau khi hết TTL 1 giây, SeatHoldExpirationTask phải thu hồi để Client 2 đặt được
            boolean acquiredAfterExpiry = false;
            long deadline = System.currentTimeMillis() + 3500;
            while (System.currentTimeMillis() < deadline) {
                Message retry = client2.sendAndAwait(MessageType.HOLD_SEATS, new HoldSeatRequest("ST-01", List.of("A2")));
                if (retry.isSuccess()) {
                    acquiredAfterExpiry = true;
                    break;
                }
                Thread.sleep(100);
            }
            assertTrue(acquiredAfterExpiry, "Ghế A2 phải tự quay về AVAILABLE sau khi hết hạn giữ");
        }
    }

    // =========================================================================
    // Helper TCP Client & In-Memory Test Repositories (Không cần SQL Server)
    // =========================================================================

    private static final class TestTcpClient implements AutoCloseable {
        private final String senderId;
        private final Socket socket;
        private final ObjectOutputStream oos;
        private final ObjectInputStream ois;

        TestTcpClient(String host, int port, String senderId) throws IOException {
            this.senderId = senderId;
            this.socket = new Socket(host, port);
            this.socket.setSoTimeout(10_000);
            this.oos = new ObjectOutputStream(socket.getOutputStream());
            this.oos.flush();
            this.ois = new ObjectInputStream(socket.getInputStream());
        }

        Message sendAndAwait(MessageType type, Object payload) throws IOException, ClassNotFoundException {
            Message req = Message.request(type, senderId, payload);
            oos.reset();
            oos.writeObject(req);
            oos.flush();

            while (true) {
                Message msg = (Message) ois.readObject();
                // Bỏ qua các gói Server Push (SEAT_UPDATED) nếu đang chờ đúng requestId
                if (req.getRequestId().equals(msg.getRequestId())) {
                    return msg;
                }
            }
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }

    private static final class InMemoryMovieRepo extends MovieRepository {
        InMemoryMovieRepo() {
            super(null);
        }

        @Override
        public List<Movie> findAll() {
            return List.of(new Movie("MOV-01", "Dune 2", "Sci-Fi", 166, "T13", null, "Test"));
        }
    }

    private static final class InMemoryShowtimeRepo extends ShowtimeRepository {
        InMemoryShowtimeRepo() {
            super(null);
        }

        @Override
        public List<Showtime> findByMovieId(String movieId) {
            return List.of(new Showtime("ST-01", "MOV-01", "Dune 2", "ROOM-01",
                    "Phòng 01", LocalDateTime.now().plusHours(2), BigDecimal.valueOf(90000)));
        }
    }

    /**
     * Cố tình KHÔNG đồng bộ bên trong để chứng minh khóa synchronized của TicketManager
     * thực sự ngăn chặn Race Condition (có độ trễ nhỏ giữa bước kiểm tra và cập nhật).
     */
    private static final class InMemorySeatRepo extends SeatRepository {
        private final Map<String, Seat> seats = new LinkedHashMap<>();

        InMemorySeatRepo() {
            super(null);
            for (String row : List.of("A", "B")) {
                int rIdx = row.equals("A") ? 0 : 1;
                for (int c = 1; c <= 6; c++) {
                    String id = row + c;
                    seats.put(id, new Seat(id, "ST-01", row, rIdx, c - 1,
                            SeatType.STANDARD, BigDecimal.valueOf(90000),
                            SeatStatus.AVAILABLE, null, null));
                }
            }
        }

        @Override
        public List<Seat> findByShowtimeId(String showtimeId) {
            return seats.values().stream().map(Seat::new).toList();
        }

        @Override
        public List<Seat> holdSeatsAtomically(String showtimeId, List<String> seatIds,
                                              String clientId, Instant expiresAt) throws TicketSoldOutException {
            List<String> conflicts = new ArrayList<>();
            for (String seatId : seatIds) {
                Seat seat = seats.get(seatId);
                if (seat == null || seat.getStatus() != SeatStatus.AVAILABLE) {
                    conflicts.add(seatId);
                }
            }
            if (!conflicts.isEmpty()) {
                throw new TicketSoldOutException("Ghế đã có người đặt: " + conflicts, conflicts);
            }

            // Cửa sổ trễ nhỏ mô phỏng thao tác DB để kích hoạt Race Condition nếu thiếu synchronized
            Thread.yield();

            List<Seat> updated = new ArrayList<>();
            for (String seatId : seatIds) {
                Seat seat = seats.get(seatId);
                seat.setStatus(SeatStatus.HOLDING);
                seat.setHeldByClientId(clientId);
                seat.setHoldExpiresAt(expiresAt);
                updated.add(new Seat(seat));
            }
            return updated;
        }

        @Override
        public List<Seat> releaseSeats(String showtimeId, List<String> seatIds, String clientId) {
            List<Seat> released = new ArrayList<>();
            for (String seatId : seatIds) {
                Seat seat = seats.get(seatId);
                if (seat != null && seat.getStatus() == SeatStatus.HOLDING && clientId.equals(seat.getHeldByClientId())) {
                    seat.setStatus(SeatStatus.AVAILABLE);
                    seat.setHeldByClientId(null);
                    seat.setHoldExpiresAt(null);
                    released.add(new Seat(seat));
                }
            }
            return released;
        }

        @Override
        public Map<String, List<Seat>> releaseSeatsHeldByClient(String clientId) {
            List<Seat> released = new ArrayList<>();
            for (Seat seat : seats.values()) {
                if (seat.getStatus() == SeatStatus.HOLDING && clientId.equals(seat.getHeldByClientId())) {
                    seat.setStatus(SeatStatus.AVAILABLE);
                    seat.setHeldByClientId(null);
                    seat.setHoldExpiresAt(null);
                    released.add(new Seat(seat));
                }
            }
            return released.isEmpty() ? Map.of() : Map.of("ST-01", released);
        }

        @Override
        public Map<String, List<Seat>> releaseExpiredHolds(Instant now) {
            List<Seat> released = new ArrayList<>();
            for (Seat seat : seats.values()) {
                if (seat.getStatus() == SeatStatus.HOLDING
                        && seat.getHoldExpiresAt() != null
                        && !seat.getHoldExpiresAt().isAfter(now)) {
                    seat.setStatus(SeatStatus.AVAILABLE);
                    seat.setHeldByClientId(null);
                    seat.setHoldExpiresAt(null);
                    released.add(new Seat(seat));
                }
            }
            return released.isEmpty() ? Map.of() : Map.of("ST-01", released);
        }
    }
}
