package com.cinema.server;

import com.cinema.server.network.ClientSessionRegistry;
import com.cinema.server.network.SocketServer;
import com.cinema.server.repository.BookingRepository;
import com.cinema.server.repository.MovieRepository;
import com.cinema.server.repository.SeatRepository;
import com.cinema.server.repository.ShowtimeRepository;
import com.cinema.server.repository.UserRepository;
import com.cinema.server.service.AuthService;
import com.cinema.server.service.BookingService;
import com.cinema.server.service.PasswordHasher;
import com.cinema.server.service.TicketManager;
import com.cinema.shared.enums.BookingStatus;
import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.enums.MessageType;
import com.cinema.shared.enums.PaymentMethod;
import com.cinema.shared.enums.SeatStatus;
import com.cinema.shared.enums.SeatType;
import com.cinema.shared.exception.AuthException;
import com.cinema.shared.exception.InvalidBookingException;
import com.cinema.shared.model.Movie;
import com.cinema.shared.model.Seat;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.Message;
import com.cinema.shared.protocol.dto.ConfirmBookingRequest;
import com.cinema.shared.protocol.dto.LoginRequest;
import com.cinema.shared.protocol.dto.PaymentInitResponse;
import com.cinema.shared.protocol.dto.RegisterRequest;
import org.junit.jupiter.api.Test;

import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.math.BigDecimal;
import java.net.Socket;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Kiểm thử xác minh toàn bộ 6 lỗi mức Trung bình (TB-01 đến TB-06) đã được khắc phục.
 */
class MediumSeverityFixesTest {

    @Test
    void tb01_shouldRejectUnknownShowtimeWithoutCreatingLockAndCleanExpiredPerShowtime() throws Exception {
        ShowtimeRepository showtimeRepo = new ShowtimeRepository(null) {
            @Override
            public boolean existsById(String showtimeId) {
                return "ST-01".equals(showtimeId) || "ST-02".equals(showtimeId);
            }
        };
        MultiShowtimeSeatRepo seatRepo = new MultiShowtimeSeatRepo();
        ClientSessionRegistry registry = new ClientSessionRegistry();
        TicketManager ticketManager = new TicketManager(
                new MovieRepository(null), showtimeRepo, seatRepo, registry, 300, 8);

        InvalidBookingException notFound = assertThrows(InvalidBookingException.class,
                () -> ticketManager.getSeats("FAKE-SHOWTIME-999"));
        assertEquals(ErrorCode.RESOURCE_NOT_FOUND, notFound.getErrorCode());

        // Cả 2 suất đều có ghế hết hạn -> thu hồi độc lập từng suất
        seatRepo.markExpired("ST-01", "A1");
        seatRepo.markExpired("ST-02", "A1");
        int released = ticketManager.releaseExpiredHolds();
        assertEquals(2, released);
        assertEquals(SeatStatus.AVAILABLE, seatRepo.seatsByShowtime.get("ST-01").get("A1").getStatus());
        assertEquals(SeatStatus.AVAILABLE, seatRepo.seatsByShowtime.get("ST-02").get("A1").getStatus());
    }

    @Test
    void tb02_shouldEnforceMaxConnectionsAndIdleReadTimeout() throws Exception {
        MultiShowtimeSeatRepo seatRepo = new MultiShowtimeSeatRepo();
        ClientSessionRegistry registry = new ClientSessionRegistry();
        TicketManager ticketManager = new TicketManager(
                new MovieRepository(null), new ShowtimeRepository(null), seatRepo, registry, 300, 8);

        // Giới hạn tối đa 2 kết nối, timeout đọc 250ms
        try (SocketServer server = new SocketServer(
                "127.0.0.1", 0, ticketManager, registry, null, null, false, 2, 250)) {
            server.start();
            int port = server.getActualPort();

            try (Socket c1 = new Socket("127.0.0.1", port);
                 Socket c2 = new Socket("127.0.0.1", port)) {
                readWelcome(c1);
                readWelcome(c2);

                // Kết nối thứ 3 bị từ chối khi 2 slot đã đầy
                try (Socket c3 = new Socket("127.0.0.1", port)) {
                    ObjectOutputStream oos3 = new ObjectOutputStream(c3.getOutputStream());
                    oos3.flush();
                    ObjectInputStream ois3 = new ObjectInputStream(c3.getInputStream());
                    Message rejectMsg = (Message) ois3.readObject();
                    assertFalse(rejectMsg.isSuccess());
                    assertEquals(ErrorCode.SERVER_ERROR, rejectMsg.getErrorCode());
                }

                // Chờ quá readTimeout (250ms) -> c1 và c2 không gửi gì sẽ bị ngắt kết nối và nhả slot
                Thread.sleep(450);
                try (Socket c4 = new Socket("127.0.0.1", port)) {
                    ObjectOutputStream oos4 = new ObjectOutputStream(c4.getOutputStream());
                    oos4.flush();
                    ObjectInputStream ois4 = new ObjectInputStream(c4.getInputStream());
                    Message welcome4 = (Message) ois4.readObject();
                    assertEquals(MessageType.WELCOME, welcome4.getType());
                    assertTrue(welcome4.isSuccess());
                }
            }
        }
    }

    @Test
    void tb03_broadcastShouldNotBlockCallerWhenAClientNeverReads() throws Exception {
        MultiShowtimeSeatRepo seatRepo = new MultiShowtimeSeatRepo();
        ClientSessionRegistry registry = new ClientSessionRegistry();
        TicketManager ticketManager = new TicketManager(
                new MovieRepository(null), new ShowtimeRepository(null), seatRepo, registry, 300, 8);

        try (SocketServer server = new SocketServer("127.0.0.1", 0, ticketManager, registry, null)) {
            server.start();
            int port = server.getActualPort();

            // slowClient kết nối, xem ST-01 nhưng không bao giờ đọc tiếp từ socket
            try (Socket slowClient = new Socket("127.0.0.1", port)) {
                slowClient.setReceiveBufferSize(1024);
                ObjectOutputStream oos = new ObjectOutputStream(slowClient.getOutputStream());
                oos.flush();
                ObjectInputStream ois = new ObjectInputStream(slowClient.getInputStream());
                ois.readObject(); // WELCOME

                oos.writeObject(Message.request(MessageType.GET_SEATS, "SLOW", "ST-01"));
                oos.flush();
                ois.readObject(); // GET_SEATS response

                long start = System.currentTimeMillis();
                List<Seat> dummyUpdate = List.of(seatRepo.seatsByShowtime.get("ST-01").get("A1"));
                for (int i = 0; i < 200; i++) {
                    registry.broadcastSeatUpdate("ST-01", dummyUpdate);
                }
                long elapsedMs = System.currentTimeMillis() - start;
                assertTrue(elapsedMs < 1000, "Broadcast bất đồng bộ không được bị treo bởi slow client (elapsed=" + elapsedMs + "ms)");
            }
        }
    }

    @Test
    void tb04_manualReleaseSeatsShouldCancelPendingBooking() throws Exception {
        MultiShowtimeSeatRepo seatRepo = new MultiShowtimeSeatRepo();
        SimpleBookingRepo bookingRepo = new SimpleBookingRepo(seatRepo);
        ClientSessionRegistry registry = new ClientSessionRegistry();
        TicketManager ticketManager = new TicketManager(
                new MovieRepository(null), new ShowtimeRepository(null), seatRepo, registry, 300, 8);
        BookingService bookingService = new BookingService(bookingRepo, ticketManager, registry,
                Map.of(PaymentMethod.PAYOS, new FakePayOsGateway()), null);
        ticketManager.setLifecycleListener(bookingService);

        ticketManager.holdSeats("ST-01", List.of("A1"), "CLI-1");
        User customer = new User("USR-1", "Nguyen A", "a@example.com", "0901234567");
        PaymentInitResponse pay = bookingService.initPayment(
                new ConfirmBookingRequest("ST-01", List.of("A1"), customer, PaymentMethod.PAYOS), "CLI-1");
        assertEquals(BookingStatus.PENDING_PAYMENT, bookingRepo.statuses.get(pay.getBookingId()));

        // Nhả ghế thủ công -> đơn PENDING_PAYMENT phải được cập nhật thành CANCELLED
        assertTrue(ticketManager.releaseSeats("ST-01", List.of("A1"), "CLI-1"));
        assertEquals(BookingStatus.CANCELLED, bookingRepo.statuses.get(pay.getBookingId()));
    }

    @Test
    void tb05_unexpectedExceptionShouldNotLeakInternalDetailsToClient() throws Exception {
        MovieRepository failingMovieRepo = new MovieRepository(null) {
            @Override
            public List<Movie> findAll() {
                throw new IllegalStateException("INTERNAL_SECRET_SQL_TABLE_NAME");
            }
        };
        MultiShowtimeSeatRepo seatRepo = new MultiShowtimeSeatRepo();
        ClientSessionRegistry registry = new ClientSessionRegistry();
        TicketManager ticketManager = new TicketManager(
                failingMovieRepo, new ShowtimeRepository(null), seatRepo, registry, 300, 8);

        try (SocketServer server = new SocketServer("127.0.0.1", 0, ticketManager, registry, null)) {
            server.start();
            try (Socket socket = new Socket("127.0.0.1", server.getActualPort())) {
                ObjectOutputStream oos = new ObjectOutputStream(socket.getOutputStream());
                oos.flush();
                ObjectInputStream ois = new ObjectInputStream(socket.getInputStream());
                ois.readObject(); // WELCOME

                oos.writeObject(Message.request(MessageType.GET_MOVIES, "CLI", null));
                oos.flush();
                Message res = (Message) ois.readObject();
                assertFalse(res.isSuccess());
                assertEquals(ErrorCode.SERVER_ERROR, res.getErrorCode());
                assertFalse(res.getErrorMessage().contains("INTERNAL_SECRET_SQL_TABLE_NAME"));
            }
        }
    }

    @Test
    void tb06_shouldBlockGuestEmailTakeoverAndRateLimitLoginFailures() throws Exception {
        Map<String, UserRepository.UserRecord> store = new ConcurrentHashMap<>();
        // Có sẵn tài khoản khách vãng lai chưa có mật khẩu
        User guest = new User("USR-GUEST", "Guest", "guest@example.com", "0901234567", "CUSTOMER");
        store.put("guest@example.com", new UserRepository.UserRecord(guest, null));

        UserRepository userRepo = new UserRepository(null) {
            @Override
            public Optional<UserRecord> findByEmail(String email) {
                return Optional.ofNullable(store.get(email.trim().toLowerCase()));
            }

            @Override
            public User createUser(String fullName, String email, String phone, String passwordHash, String role) {
                User u = new User("USR-" + UUID.randomUUID().toString().substring(0, 6),
                        fullName, email.toLowerCase(), phone, role);
                store.put(email.toLowerCase(), new UserRecord(u, passwordHash));
                return u;
            }
        };

        AuthService authService = new AuthService(userRepo, new PasswordHasher(), 3, 60);

        // Không cho phép đăng ký đè vào email khách vãng lai đã có trong hệ thống
        AuthException dupEx = assertThrows(AuthException.class, () -> authService.register(
                new RegisterRequest("Attacker", "guest@example.com", "0999", "secret123")));
        assertEquals(ErrorCode.EMAIL_ALREADY_EXISTS, dupEx.getErrorCode());

        // Đăng ký tài khoản hợp lệ mới
        authService.register(new RegisterRequest("Real User", "real@example.com", "0909", "correct123"));

        // Nhập sai 3 lần -> lần thứ 4 dù đúng mật khẩu vẫn bị khóa tạm thời
        for (int i = 0; i < 3; i++) {
            assertThrows(AuthException.class,
                    () -> authService.login(new LoginRequest("real@example.com", "wrong"), "10.0.0.1"));
        }
        AuthException lockedEx = assertThrows(AuthException.class,
                () -> authService.login(new LoginRequest("real@example.com", "correct123"), "10.0.0.1"));
        assertEquals(ErrorCode.AUTH_FAILED, lockedEx.getErrorCode());
    }

    private void readWelcome(Socket socket) throws Exception {
        ObjectOutputStream oos = new ObjectOutputStream(socket.getOutputStream());
        oos.flush();
        ObjectInputStream ois = new ObjectInputStream(socket.getInputStream());
        Message welcome = (Message) ois.readObject();
        assertEquals(MessageType.WELCOME, welcome.getType());
    }

    private static final class MultiShowtimeSeatRepo extends SeatRepository {
        final Map<String, Map<String, Seat>> seatsByShowtime = new LinkedHashMap<>();

        MultiShowtimeSeatRepo() {
            super(null);
            for (String st : List.of("ST-01", "ST-02")) {
                Map<String, Seat> map = new LinkedHashMap<>();
                map.put("A1", new Seat("A1", st, "A", 0, 0,
                        SeatType.STANDARD, BigDecimal.valueOf(90000), SeatStatus.AVAILABLE, null, null));
                seatsByShowtime.put(st, map);
            }
        }

        void markExpired(String showtimeId, String seatId) {
            Seat s = seatsByShowtime.get(showtimeId).get(seatId);
            s.setStatus(SeatStatus.HOLDING);
            s.setHeldByClientId("CLI-OLD");
            s.setHoldExpiresAt(Instant.now().minusSeconds(10));
        }

        @Override
        public List<Seat> findByShowtimeId(String showtimeId) {
            return seatsByShowtime.getOrDefault(showtimeId, Map.of()).values().stream().map(Seat::new).toList();
        }

        @Override
        public List<Seat> holdSeatsAtomically(String showtimeId, List<String> seatIds, String clientId, Instant expiresAt) {
            List<Seat> held = new java.util.ArrayList<>();
            for (String id : seatIds) {
                Seat s = seatsByShowtime.get(showtimeId).get(id);
                s.setStatus(SeatStatus.HOLDING);
                s.setHeldByClientId(clientId);
                s.setHoldExpiresAt(expiresAt);
                held.add(new Seat(s));
            }
            return held;
        }

        @Override
        public List<Seat> releaseSeats(String showtimeId, List<String> seatIds, String clientId) {
            List<Seat> released = new java.util.ArrayList<>();
            for (String id : seatIds) {
                Seat s = seatsByShowtime.get(showtimeId).get(id);
                if (s != null && s.getStatus() == SeatStatus.HOLDING && clientId.equals(s.getHeldByClientId())) {
                    s.setStatus(SeatStatus.AVAILABLE);
                    s.setHeldByClientId(null);
                    s.setHoldExpiresAt(null);
                    released.add(new Seat(s));
                }
            }
            return released;
        }

        @Override
        public List<String> findShowtimeIdsWithExpiredHolds(Instant now) {
            List<String> ids = new java.util.ArrayList<>();
            for (Map.Entry<String, Map<String, Seat>> entry : seatsByShowtime.entrySet()) {
                boolean hasExpired = entry.getValue().values().stream().anyMatch(
                        s -> s.getStatus() == SeatStatus.HOLDING
                                && s.getHoldExpiresAt() != null
                                && !s.getHoldExpiresAt().isAfter(now));
                if (hasExpired) {
                    ids.add(entry.getKey());
                }
            }
            return ids;
        }

        @Override
        public List<Seat> releaseExpiredHoldsForShowtime(String showtimeId, Instant now) {
            List<Seat> released = new java.util.ArrayList<>();
            for (Seat s : seatsByShowtime.getOrDefault(showtimeId, Map.of()).values()) {
                if (s.getStatus() == SeatStatus.HOLDING
                        && s.getHoldExpiresAt() != null
                        && !s.getHoldExpiresAt().isAfter(now)) {
                    s.setStatus(SeatStatus.AVAILABLE);
                    s.setHeldByClientId(null);
                    s.setHoldExpiresAt(null);
                    released.add(new Seat(s));
                }
            }
            return released;
        }

        @Override
        public Map<String, List<Seat>> releaseSeatsHeldByClient(String clientId) {
            return Map.of();
        }
    }

    private static final class SimpleBookingRepo extends BookingRepository {
        private final MultiShowtimeSeatRepo seatRepo;
        final Map<String, BookingStatus> statuses = new ConcurrentHashMap<>();

        SimpleBookingRepo(MultiShowtimeSeatRepo seatRepo) {
            super(null, seatRepo);
            this.seatRepo = seatRepo;
        }

        @Override
        public PendingBookingRecord createPendingBooking(String showtimeId, List<String> seatIds, String clientId,
                                                         User customer, PaymentMethod paymentMethod,
                                                         Instant now, Instant extendedHoldExpiresAt) {
            String bookingId = "BK-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
            statuses.put(bookingId, BookingStatus.PENDING_PAYMENT);
            BigDecimal total = seatIds.stream()
                    .map(id -> seatRepo.seatsByShowtime.get(showtimeId).get(id).getPrice())
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            return new PendingBookingRecord(bookingId, customer.getId(), total, extendedHoldExpiresAt);
        }

        @Override
        public void updateBookingFailedOrCancelled(String bookingId, BookingStatus status, String rawResponse) {
            statuses.put(bookingId, status);
        }
    }
}
