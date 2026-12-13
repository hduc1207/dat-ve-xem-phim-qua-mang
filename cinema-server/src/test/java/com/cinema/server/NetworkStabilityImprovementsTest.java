package com.cinema.server;

import com.cinema.server.network.ClientHandler;
import com.cinema.server.network.ClientSessionRegistry;
import com.cinema.server.network.SocketServer;
import com.cinema.server.repository.MovieRepository;
import com.cinema.server.repository.SeatRepository;
import com.cinema.server.repository.ShowtimeRepository;
import com.cinema.server.service.TicketManager;
import com.cinema.shared.enums.BookingStatus;
import com.cinema.shared.enums.MessageType;
import com.cinema.shared.enums.PaymentMethod;
import com.cinema.shared.enums.SeatStatus;
import com.cinema.shared.enums.SeatType;
import com.cinema.shared.model.Seat;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.Message;
import com.cinema.shared.protocol.SerializationFilter;
import com.cinema.shared.protocol.dto.BookingResultResponse;
import com.cinema.shared.protocol.dto.ConfirmBookingRequest;
import com.cinema.shared.protocol.dto.PaymentInitResponse;
import org.junit.jupiter.api.Test;

import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.math.BigDecimal;
import java.net.Socket;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Kiểm thử xác minh các cải tiến ổn định mạng từ diem_yeu.md:
 * - 2.1: Truyền liên tục > 3 MB trên 1 kết nối TCP không bị SerializationFilter ngắt giữa chừng.
 * - 2.6: Virtual Threads phục vụ > 200 kết nối đồng thời nhẹ nhàng.
 * - 2.7: Lệnh chậm (INIT_PAYMENT) không chặn PING/PONG trên cùng kết nối.
 */
class NetworkStabilityImprovementsTest {

    @Test
    void fix21_shouldTransmitMoreThan3MbCumulativelyOverSingleConnection() throws Exception {
        // Tạo 120 ghế (~6-8 KB serialized mỗi phản hồi GET_SEATS); 500 lượt > 3 MB tích lũy
        List<Seat> largeSeatMap = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            largeSeatMap.add(new Seat(
                    "S" + i,
                    "ST-BIG",
                    "R" + (i / 10),
                    i / 10,
                    i % 10,
                    SeatType.VIP,
                    BigDecimal.valueOf(120000),
                    SeatStatus.AVAILABLE,
                    null,
                    null
            ));
        }

        SeatRepository bigSeatRepo = new SeatRepository(null) {
            @Override
            public List<Seat> findByShowtimeId(String showtimeId) {
                return largeSeatMap;
            }
        };
        ClientSessionRegistry registry = new ClientSessionRegistry();
        TicketManager ticketManager = new TicketManager(
                new MovieRepository(null), new ShowtimeRepository(null), bigSeatRepo, registry, 300);

        try (SocketServer server = new SocketServer("127.0.0.1", 0, ticketManager, registry, null)) {
            server.start();
            try (Socket socket = new Socket("127.0.0.1", server.getActualPort())) {
                ObjectOutputStream oos = new ObjectOutputStream(socket.getOutputStream());
                oos.flush();
                ObjectInputStream ois = new ObjectInputStream(socket.getInputStream());
                ois.setObjectInputFilter(SerializationFilter.createProtocolFilter());
                ois.readObject(); // WELCOME

                int rounds = 500;
                for (int i = 0; i < rounds; i++) {
                    Message req = Message.request(MessageType.GET_SEATS, "BIG-CLI", "ST-BIG");
                    oos.reset();
                    oos.writeObject(req);
                    oos.flush();

                    Message res = (Message) ois.readObject();
                    assertTrue(res.isSuccess(), "Lượt đọc thứ " + i + " phải thành công dù đã vượt 2 MB tích lũy");
                    @SuppressWarnings("unchecked")
                    List<Seat> seats = (List<Seat>) res.getPayload();
                    assertEquals(120, seats.size());
                }
            }
        }
    }

    @Test
    void fix27_slowInitPaymentShouldNotBlockPingOnSameConnection() throws Exception {
        CountDownLatch paymentStarted = new CountDownLatch(1);
        CountDownLatch releasePayment = new CountDownLatch(1);

        ClientHandler.BookingCommandDelegate slowDelegate = new ClientHandler.BookingCommandDelegate() {
            @Override
            public PaymentInitResponse initPayment(ConfirmBookingRequest request, String clientId) {
                paymentStarted.countDown();
                try {
                    releasePayment.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                return new PaymentInitResponse(
                        "BK-SLOW", PaymentMethod.MOCK, null, "QR",
                        BigDecimal.valueOf(90000), Instant.now().plusSeconds(300));
            }

            @Override
            public BookingResultResponse confirmPayment(String bookingId, String clientId) {
                return new BookingResultResponse(bookingId, BookingStatus.PAID, List.of(), BigDecimal.ZERO, "OK");
            }

            @Override
            public BookingResultResponse checkPaymentStatus(String bookingId, String clientId, String userId) {
                return new BookingResultResponse(bookingId, BookingStatus.PENDING_PAYMENT, List.of(), BigDecimal.ZERO, "PENDING");
            }

            @Override
            public boolean cancelBooking(String bookingId, String clientId) {
                return true;
            }
        };

        ClientSessionRegistry registry = new ClientSessionRegistry();
        TicketManager ticketManager = new TicketManager(
                new MovieRepository(null), new ShowtimeRepository(null), new SeatRepository(null), registry, 300);

        try (SocketServer server = new SocketServer("127.0.0.1", 0, ticketManager, registry, slowDelegate)) {
            server.start();
            try (Socket socket = new Socket("127.0.0.1", server.getActualPort())) {
                ObjectOutputStream oos = new ObjectOutputStream(socket.getOutputStream());
                oos.flush();
                ObjectInputStream ois = new ObjectInputStream(socket.getInputStream());
                ois.setObjectInputFilter(SerializationFilter.createProtocolFilter());

                BlockingQueue<Message> incoming = new LinkedBlockingQueue<>();
                ConcurrentHashMap<String, Message> byRequestId = new ConcurrentHashMap<>();
                Thread reader = Thread.ofVirtual().start(() -> {
                    try {
                        while (!socket.isClosed()) {
                            Message m = (Message) ois.readObject();
                            if (m.getRequestId() != null) {
                                byRequestId.put(m.getRequestId(), m);
                            }
                            incoming.offer(m);
                        }
                    } catch (Exception ignored) {
                    }
                });

                // Đọc WELCOME
                assertNotNull(incoming.poll(3, TimeUnit.SECONDS));

                // Gửi lệnh INIT_PAYMENT chậm
                Message slowReq = Message.request(MessageType.INIT_PAYMENT, "CLI",
                        new ConfirmBookingRequest("ST-01", List.of("A1"),
                                new User("U1", "A", "a@example.com", "0901"), PaymentMethod.MOCK));
                oos.reset();
                oos.writeObject(slowReq);
                oos.flush();

                assertTrue(paymentStarted.await(3, TimeUnit.SECONDS));

                // Khi INIT_PAYMENT vẫn đang bị giữ chưa xong -> gửi PING phải trả PONG ngay lập tức!
                Message pingReq = Message.request(MessageType.PING, "CLI", null);
                long pingStart = System.currentTimeMillis();
                oos.reset();
                oos.writeObject(pingReq);
                oos.flush();

                Message pongMsg = null;
                long deadline = System.currentTimeMillis() + 1000;
                while (System.currentTimeMillis() < deadline) {
                    pongMsg = byRequestId.get(pingReq.getRequestId());
                    if (pongMsg != null) {
                        break;
                    }
                    Thread.sleep(10);
                }
                long pingElapsed = System.currentTimeMillis() - pingStart;
                assertNotNull(pongMsg, "PING phải được phản hồi ngay dù INIT_PAYMENT đang xử lý chậm");
                assertEquals(MessageType.PONG, pongMsg.getType());
                assertTrue(pingElapsed < 500, "PING bị chậm bất thường: " + pingElapsed + "ms");

                // Mở khóa cho INIT_PAYMENT hoàn thành
                releasePayment.countDown();
                Message payRes = null;
                deadline = System.currentTimeMillis() + 3000;
                while (System.currentTimeMillis() < deadline) {
                    payRes = byRequestId.get(slowReq.getRequestId());
                    if (payRes != null) {
                        break;
                    }
                    Thread.sleep(10);
                }
                assertNotNull(payRes);
                assertTrue(payRes.isSuccess());
                reader.interrupt();
            }
        }
    }

    @Test
    void fix26_virtualThreadsShouldServe220ConcurrentConnectionsSmoothly() throws Exception {
        ClientSessionRegistry registry = new ClientSessionRegistry();
        TicketManager ticketManager = new TicketManager(
                new MovieRepository(null), new ShowtimeRepository(null), new SeatRepository(null), registry, 300);

        int clientCount = 220;
        try (SocketServer server = new SocketServer(
                "127.0.0.1", 0, ticketManager, registry, null, null, false, 250, 10_000)) {
            server.start();
            int port = server.getActualPort();

            CyclicBarrier barrier = new CyclicBarrier(clientCount);
            AtomicInteger pongOk = new AtomicInteger();

            try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<?>> futures = new ArrayList<>();
                for (int i = 0; i < clientCount; i++) {
                    futures.add(pool.submit(() -> {
                        try (Socket s = new Socket("127.0.0.1", port)) {
                            ObjectOutputStream oos = new ObjectOutputStream(s.getOutputStream());
                            oos.flush();
                            ObjectInputStream ois = new ObjectInputStream(s.getInputStream());
                            ois.readObject(); // WELCOME

                            barrier.await(15, TimeUnit.SECONDS);
                            Message ping = Message.request(MessageType.PING, "VT", null);
                            oos.reset();
                            oos.writeObject(ping);
                            oos.flush();
                            Message pong = (Message) ois.readObject();
                            if (pong.isSuccess() && pong.getType() == MessageType.PONG) {
                                pongOk.incrementAndGet();
                            }
                        }
                        return null;
                    }));
                }
                for (Future<?> f : futures) {
                    f.get(20, TimeUnit.SECONDS);
                }
            }

            assertEquals(clientCount, pongOk.get());
        }
    }
}
