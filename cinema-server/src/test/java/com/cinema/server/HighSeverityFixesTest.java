package com.cinema.server;

import com.cinema.server.config.AppConfig;
import com.cinema.server.integration.payment.PaymentCallbackServer;
import com.cinema.server.integration.payment.PaymentGateway;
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
import com.cinema.shared.exception.CinemaException;
import com.cinema.shared.exception.InvalidBookingException;
import com.cinema.shared.exception.SeatHoldExpiredException;
import com.cinema.shared.model.Seat;
import com.cinema.shared.model.Ticket;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.Message;
import com.cinema.shared.protocol.dto.BookingResultResponse;
import com.cinema.shared.protocol.dto.ConfirmBookingRequest;
import com.cinema.shared.protocol.dto.HoldSeatRequest;
import com.cinema.shared.protocol.dto.PaymentInitResponse;
import com.cinema.shared.protocol.dto.RegisterRequest;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.math.BigDecimal;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Kiểm thử xác minh toàn bộ 7 lỗi mức Cao (C-01 đến C-07) đã được khắc phục. */
class HighSeverityFixesTest {

    @Test
    void c01_c02_c03_shouldEnforceAuthLimitSeatsUseSessionCustomerAndProtectTicketOwnership() throws Exception {
        TestSeatRepo seatRepo = new TestSeatRepo();
        TestBookingRepo bookingRepo = new TestBookingRepo(seatRepo);
        TestUserRepo userRepo = new TestUserRepo();
        ClientSessionRegistry registry = new ClientSessionRegistry();
        AuthService authService = new AuthService(userRepo, new PasswordHasher());
        TicketManager ticketManager = new TicketManager(
                new MovieRepository(null), new ShowtimeRepository(null), seatRepo, registry, 300, 4);
        FakePayOsGateway payOs = new FakePayOsGateway();
        BookingService bookingService = new BookingService(bookingRepo, ticketManager, registry,
                Map.of(PaymentMethod.PAYOS, payOs), null);

        try (SocketServer server = new SocketServer(
                "127.0.0.1", 0, ticketManager, registry, bookingService, authService, true)) {
            server.start();
            int port = server.getActualPort();

            try (SimpleTcpClient client1 = new SimpleTcpClient("127.0.0.1", port);
                 SimpleTcpClient client2 = new SimpleTcpClient("127.0.0.1", port)) {

                // C-03: Chưa đăng nhập không thể giữ ghế
                Message unauthHold = client1.request(MessageType.HOLD_SEATS,
                        new HoldSeatRequest("ST-01", List.of("A1")));
                assertFalse(unauthHold.isSuccess());
                assertEquals(ErrorCode.UNAUTHORIZED, unauthHold.getErrorCode());

                // Đăng ký cả 2 user
                assertTrue(client1.request(MessageType.REGISTER,
                        new RegisterRequest("User One", "one@example.com", "0901111111", "pass123")).isSuccess());
                assertTrue(client2.request(MessageType.REGISTER,
                        new RegisterRequest("User Two", "two@example.com", "0902222222", "pass123")).isSuccess());

                // C-03: Giữ quá maxSeatsPerHold (4 ghế) bị từ chối
                Message tooMany = client1.request(MessageType.HOLD_SEATS,
                        new HoldSeatRequest("ST-01", List.of("A1", "A2", "A3", "A4", "A5")));
                assertFalse(tooMany.isSuccess());
                assertEquals(ErrorCode.INVALID_REQUEST, tooMany.getErrorCode());

                // Giữ 3 ghế hợp lệ, sau đó giữ thêm 2 ghế (tổng 5 > 4) vẫn bị từ chối
                assertTrue(client1.request(MessageType.HOLD_SEATS,
                        new HoldSeatRequest("ST-01", List.of("A1", "A2", "A3"))).isSuccess());
                Message exceedCumulative = client1.request(MessageType.HOLD_SEATS,
                        new HoldSeatRequest("ST-01", List.of("A4", "A5")));
                assertFalse(exceedCumulative.isSuccess());

                // C-01: Client cố tình gửi thông tin customer giả mạo khi đã đăng nhập -> Server bỏ qua và lấy phiên thật
                User spoofed = new User("USR-FAKE", "Spoofed", "victim@example.com", "0999999999");
                Message initRes = client1.request(MessageType.INIT_PAYMENT,
                        new ConfirmBookingRequest("ST-01", List.of("A1", "A2", "A3"), spoofed, PaymentMethod.PAYOS));
                assertTrue(initRes.isSuccess());
                PaymentInitResponse payInit = initRes.getPayloadAs(PaymentInitResponse.class);
                assertEquals("one@example.com", bookingRepo.lastRecordedCustomerEmail);

                // Khách chuyển khoản qua payOS -> chủ đơn bấm "Kiểm tra trạng thái" -> Server hỏi payOS và chốt vé
                payOs.markPaid(payInit.getBookingId(), payInit.getTotalAmount());
                Message paid = client1.request(MessageType.CHECK_PAYMENT_STATUS, payInit.getBookingId());
                assertTrue(paid.isSuccess());
                assertEquals(BookingStatus.PAID, paid.getPayloadAs(BookingResultResponse.class).getStatus());

                // C-02: Client 2 biết mã đơn của Client 1 nhưng không thể xem vé
                Message unauthorizedCheck = client2.request(MessageType.CHECK_PAYMENT_STATUS, payInit.getBookingId());
                assertFalse(unauthorizedCheck.isSuccess());
                assertEquals(ErrorCode.UNAUTHORIZED, unauthorizedCheck.getErrorCode());

                // Chính chủ Client 1 xem được bình thường
                Message ownerCheck = client1.request(MessageType.CHECK_PAYMENT_STATUS, payInit.getBookingId());
                assertTrue(ownerCheck.isSuccess());
                assertEquals(3, ownerCheck.getPayloadAs(BookingResultResponse.class).getTickets().size());
            }
        }
    }

    @Test
    void c04_c05_c06_c07_shouldHandlePayOsWebhookIdempotencyAmountCheckPaidExpiredAndRestartRecovery() throws Exception {
        TestSeatRepo seatRepo = new TestSeatRepo();
        TestBookingRepo bookingRepo = new TestBookingRepo(seatRepo);
        ClientSessionRegistry registry = new ClientSessionRegistry();
        TicketManager ticketManager = new TicketManager(
                new MovieRepository(null), new ShowtimeRepository(null), seatRepo, registry, 300, 8);

        Map<PaymentMethod, PaymentGateway> gateways = Map.of(PaymentMethod.PAYOS, new FakePayOsGateway());
        BookingService service1 = new BookingService(bookingRepo, ticketManager, registry, gateways, null);

        User owner = new User("USR-1", "Nguyen A", "a@example.com", "0901234567");

        ticketManager.holdSeats("ST-01", List.of("A1"), "CLI-1");
        PaymentInitResponse wrongAmtBooking = service1.initPayment(
                new ConfirmBookingRequest("ST-01", List.of("A1"), owner, PaymentMethod.PAYOS), "CLI-1");
        assertThrows(CinemaException.class, () -> service1.handlePaymentCallback(
                PaymentMethod.PAYOS,
                new PaymentGateway.PaymentCallbackResult(true, true, wrongAmtBooking.getBookingId(),
                        "TX-BAD-AMT", BigDecimal.valueOf(1000), "OK"),
                "raw"));
        assertEquals(SeatStatus.HOLDING, seatRepo.seats.get("A1").getStatus());
        assertEquals(BookingStatus.PENDING_PAYMENT, bookingRepo.persisted.get(wrongAmtBooking.getBookingId()).status());

        ticketManager.holdSeats("ST-01", List.of("A2"), "CLI-2");
        PaymentInitResponse restartBooking = service1.initPayment(
                new ConfirmBookingRequest("ST-01", List.of("A2"), owner, PaymentMethod.PAYOS), "CLI-2");

        // Tạo service2 với pendingBookings hoàn toàn trống (mô phỏng Server vừa khởi động lại)
        BookingService service2 = new BookingService(bookingRepo, ticketManager, registry, gateways, null);

        // Bắn đồng thời 2 callback giống ReturnURL và IPN vào service2
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            CyclicBarrier barrier = new CyclicBarrier(2);
            Callable<Boolean> cbTask = () -> {
                barrier.await(5, TimeUnit.SECONDS);
                service2.handlePaymentCallback(
                        PaymentMethod.PAYOS,
                        new PaymentGateway.PaymentCallbackResult(true, true, restartBooking.getBookingId(),
                                "TX-OK", BigDecimal.valueOf(90000), "OK"),
                        "raw");
                return true;
            };
            Future<Boolean> f1 = pool.submit(cbTask);
            Future<Boolean> f2 = pool.submit(cbTask);
            assertTrue(f1.get(5, TimeUnit.SECONDS));
            assertTrue(f2.get(5, TimeUnit.SECONDS));
        }
        assertEquals(SeatStatus.BOOKED, seatRepo.seats.get("A2").getStatus());
        assertEquals(1, bookingRepo.confirmPaidCount.getOrDefault(restartBooking.getBookingId(), 0));

        try (PaymentCallbackServer callbackServer = new PaymentCallbackServer(
                0, gateways, service2::handlePaymentCallback)) {
            callbackServer.start();
            int port = callbackServer.getActualPort();
            HttpClient http = HttpClient.newHttpClient();
            String body = "{\"data\":{\"bookingId\":\"" + restartBooking.getBookingId()
                    + "\",\"reference\":\"R1\"},\"signature\":\"%s\"}";

            HttpResponse<String> badSig = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port
                            + "/api/payment/payos-webhook")).POST(HttpRequest.BodyPublishers.ofString(body.formatted("WRONG"))).build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(400, badSig.statusCode());

            HttpResponse<String> again = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port
                            + "/api/payment/payos-webhook")).POST(HttpRequest.BodyPublishers.ofString(body.formatted("ok"))).build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, again.statusCode());
            assertEquals(1, bookingRepo.confirmPaidCount.getOrDefault(restartBooking.getBookingId(), 0));
        }

        // C-04: Đơn đã hết hạn giữ ghế nhưng vẫn nhận tiền từ cổng ngoài -> ghi PAID_EXPIRED
        ticketManager.holdSeats("ST-01", List.of("A3"), "CLI-3");
        PaymentInitResponse expBooking = service2.initPayment(
                new ConfirmBookingRequest("ST-01", List.of("A3"), owner, PaymentMethod.PAYOS), "CLI-3");
        // Giả lập ghế A3 đã bị thu hồi do hết hạn trước khi callback tới
        seatRepo.seats.get("A3").setStatus(SeatStatus.AVAILABLE);
        seatRepo.seats.get("A3").setHeldByClientId(null);

        assertThrows(SeatHoldExpiredException.class, () -> service2.handlePaymentCallback(
                PaymentMethod.PAYOS,
                new PaymentGateway.PaymentCallbackResult(true, true, expBooking.getBookingId(),
                        "TX-LATE", BigDecimal.valueOf(90000), "OK"),
                "raw"));
        assertEquals(BookingStatus.PAID_EXPIRED, bookingRepo.persisted.get(expBooking.getBookingId()).status());

    }

    private static final class SimpleTcpClient implements AutoCloseable {
        private final Socket socket;
        private final ObjectOutputStream oos;
        private final ObjectInputStream ois;

        SimpleTcpClient(String host, int port) throws Exception {
            this.socket = new Socket(host, port);
            this.oos = new ObjectOutputStream(socket.getOutputStream());
            this.oos.flush();
            this.ois = new ObjectInputStream(socket.getInputStream());
            ois.readObject(); // WELCOME
        }

        Message request(MessageType type, Object payload) throws Exception {
            Message req = Message.request(type, "TEST", payload);
            oos.reset();
            oos.writeObject(req);
            oos.flush();
            while (true) {
                Message msg = (Message) ois.readObject();
                if (req.getRequestId().equals(msg.getRequestId())) {
                    return msg;
                }
            }
        }

        @Override
        public void close() throws Exception {
            socket.close();
        }
    }

    private static final class TestUserRepo extends UserRepository {
        private final Map<String, UserRecord> users = new ConcurrentHashMap<>();

        TestUserRepo() {
            super(null);
        }

        @Override
        public Optional<UserRecord> findByEmail(String email) {
            return Optional.ofNullable(users.get(email.trim().toLowerCase()));
        }

        @Override
        public User createUser(String fullName, String email, String phone, String passwordHash, String role) {
            User u = new User("USR-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(),
                    fullName, email.toLowerCase(), phone, role);
            users.put(email.toLowerCase(), new UserRecord(u, passwordHash));
            return u;
        }
    }

    @Test
    void pastShowtime_shouldRejectHoldAndPaymentInit() throws Exception {
        java.util.concurrent.atomic.AtomicBoolean started = new java.util.concurrent.atomic.AtomicBoolean(false);
        ShowtimeRepository showtimeRepo = new ShowtimeRepository(null) {
            @Override
            public boolean hasStarted(String showtimeId) {
                return started.get();
            }
        };
        TestSeatRepo seatRepo = new TestSeatRepo();
        TestBookingRepo bookingRepo = new TestBookingRepo(seatRepo);
        ClientSessionRegistry registry = new ClientSessionRegistry();
        TicketManager ticketManager = new TicketManager(
                new MovieRepository(null), showtimeRepo, seatRepo, registry, 300, 8);
        BookingService service = new BookingService(bookingRepo, ticketManager, registry,
                Map.of(PaymentMethod.PAYOS, new FakePayOsGateway()), null);
        User owner = new User("USR-1", "Nguyen A", "a@example.com", "0901234567");

        ticketManager.holdSeats("ST-01", List.of("A1"), "CLI-1");

        started.set(true);
        InvalidBookingException holdEx = assertThrows(InvalidBookingException.class,
                () -> ticketManager.holdSeats("ST-01", List.of("A2"), "CLI-1"));
        assertEquals(ErrorCode.BOOKING_INVALID_STATE, holdEx.getErrorCode());
        assertEquals(SeatStatus.AVAILABLE, seatRepo.seats.get("A2").getStatus());

        InvalidBookingException payEx = assertThrows(InvalidBookingException.class, () -> service.initPayment(
                new ConfirmBookingRequest("ST-01", List.of("A1"), owner, PaymentMethod.PAYOS), "CLI-1"));
        assertEquals(ErrorCode.BOOKING_INVALID_STATE, payEx.getErrorCode());
        assertTrue(bookingRepo.persisted.isEmpty(), "Không được tạo đơn cho suất đã bắt đầu");
    }

    @Test
    void paymentLink_shouldExpireBeforeSeatHold() throws Exception {
        List<Instant> linkExpiries = new java.util.concurrent.CopyOnWriteArrayList<>();
        FakePayOsGateway gateway = new FakePayOsGateway() {
            @Override
            public PaymentCreationResult createPayment(String bookingId, BigDecimal amount, String orderInfo,
                                                       String clientIp, Instant linkExpiresAt) {
                linkExpiries.add(linkExpiresAt);
                return super.createPayment(bookingId, amount, orderInfo, clientIp);
            }
        };
        TestSeatRepo seatRepo = new TestSeatRepo();
        TestBookingRepo bookingRepo = new TestBookingRepo(seatRepo);
        ClientSessionRegistry registry = new ClientSessionRegistry();
        TicketManager ticketManager = new TicketManager(
                new MovieRepository(null), new ShowtimeRepository(null), seatRepo, registry, 300, 8);
        BookingService service = new BookingService(bookingRepo, ticketManager, registry,
                Map.of(PaymentMethod.PAYOS, gateway), null);
        User owner = new User("USR-1", "Nguyen A", "a@example.com", "0901234567");

        ticketManager.holdSeats("ST-01", List.of("A1", "A2"), "CLI-1");
        Instant before = Instant.now();
        PaymentInitResponse init = service.initPayment(
                new ConfirmBookingRequest("ST-01", List.of("A1", "A2"), owner, PaymentMethod.PAYOS), "CLI-1");

        assertEquals(1, linkExpiries.size(), "Phải truyền hạn link cho cổng thanh toán");
        Instant linkExpiresAt = linkExpiries.get(0);
        assertEquals(linkExpiresAt, init.getHoldExpiresAt());
        assertFalse(linkExpiresAt.isBefore(before.plusSeconds(300)));
        for (String seatId : List.of("A1", "A2")) {
            assertEquals(linkExpiresAt.plusSeconds(60), seatRepo.seats.get(seatId).getHoldExpiresAt());
        }
    }

    @Test
    void expiredLink_withinConfirmMarginShouldKeepSeatsHeld() throws Exception {
        TestSeatRepo seatRepo = new TestSeatRepo();
        TestBookingRepo bookingRepo = new TestBookingRepo(seatRepo);
        ClientSessionRegistry registry = new ClientSessionRegistry();
        TicketManager ticketManager = new TicketManager(
                new MovieRepository(null), new ShowtimeRepository(null), seatRepo, registry, 300, 8);
        BookingService service = new BookingService(bookingRepo, ticketManager, registry,
                Map.of(PaymentMethod.PAYOS, new FakePayOsGateway()), null, 300, 60);
        User owner = new User("USR-1", "Nguyen A", "a@example.com", "0901234567");

        ticketManager.holdSeats("ST-01", List.of("A1"), "CLI-1");
        PaymentInitResponse init = service.initPayment(
                new ConfirmBookingRequest("ST-01", List.of("A1"), owner, PaymentMethod.PAYOS), "CLI-1");

        // Link QR báo EXPIRED nhưng đang trong 60s vùng đệm -> chưa hủy đơn, chưa nhả ghế
        service.handlePaymentCallback(PaymentMethod.PAYOS,
                new PaymentGateway.PaymentCallbackResult(true, false, true, init.getBookingId(),
                        "TX-EXP", null, "Link thanh toán payOS đã EXPIRED"),
                "POLL:EXPIRED");
        assertEquals(SeatStatus.HOLDING, seatRepo.seats.get("A1").getStatus());
        assertEquals(BookingStatus.PENDING_PAYMENT, bookingRepo.persisted.get(init.getBookingId()).status());

        // Webhook/poll báo PAID về trễ trong vùng đệm vẫn chốt vé thành công
        service.handlePaymentCallback(PaymentMethod.PAYOS,
                new PaymentGateway.PaymentCallbackResult(true, true, init.getBookingId(),
                        "TX-LATE-OK", BigDecimal.valueOf(90000), "PAID"),
                "POLL:PAID");
        assertEquals(SeatStatus.BOOKED, seatRepo.seats.get("A1").getStatus());
        assertEquals(BookingStatus.PAID, bookingRepo.persisted.get(init.getBookingId()).status());
    }

    private static final class TestSeatRepo extends SeatRepository {
        final Map<String, Seat> seats = new LinkedHashMap<>();

        TestSeatRepo() {
            super(null);
            for (int c = 1; c <= 6; c++) {
                String id = "A" + c;
                seats.put(id, new Seat(id, "ST-01", "A", 0, c - 1,
                        SeatType.STANDARD, BigDecimal.valueOf(90000), SeatStatus.AVAILABLE, null, null));
            }
        }

        @Override
        public List<Seat> findByShowtimeId(String showtimeId) {
            return seats.values().stream().map(Seat::new).toList();
        }

        @Override
        public List<Seat> holdSeatsAtomically(String showtimeId, List<String> seatIds,
                                              String clientId, Instant expiresAt) {
            List<Seat> held = new ArrayList<>();
            for (String id : seatIds) {
                Seat s = seats.get(id);
                s.setStatus(SeatStatus.HOLDING);
                s.setHeldByClientId(clientId);
                s.setHoldExpiresAt(expiresAt);
                held.add(new Seat(s));
            }
            return held;
        }

        @Override
        public List<Seat> releaseSeats(String showtimeId, List<String> seatIds, String clientId) {
            List<Seat> released = new ArrayList<>();
            for (String id : seatIds) {
                Seat s = seats.get(id);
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
        public Map<String, List<Seat>> releaseSeatsHeldByClient(String clientId) {
            return Map.of();
        }
    }

    private static final class TestBookingRepo extends BookingRepository {
        private final TestSeatRepo seatRepo;
        final Map<String, PersistedBookingRecord> persisted = new ConcurrentHashMap<>();
        final Map<String, List<Ticket>> ticketsMap = new ConcurrentHashMap<>();
        final Map<String, Integer> confirmPaidCount = new ConcurrentHashMap<>();
        volatile String lastRecordedCustomerEmail;

        TestBookingRepo(TestSeatRepo seatRepo) {
            super(null, seatRepo);
            this.seatRepo = seatRepo;
        }

        @Override
        public PendingBookingRecord createPendingBooking(String showtimeId, List<String> seatIds, String clientId,
                                                         User customer, PaymentMethod paymentMethod,
                                                         Instant now, Instant extendedHoldExpiresAt) {
            lastRecordedCustomerEmail = customer.getEmail();
            String bookingId = "BK-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
            BigDecimal total = BigDecimal.ZERO;
            for (String id : seatIds) {
                Seat s = seatRepo.seats.get(id);
                if (extendedHoldExpiresAt != null) {
                    s.setHoldExpiresAt(extendedHoldExpiresAt);
                }
                total = total.add(s.getPrice());
            }
            String userId = customer.getId() != null ? customer.getId() : "USR-GUEST";
            persisted.put(bookingId, new PersistedBookingRecord(
                    bookingId, userId, showtimeId, seatIds, clientId,
                    paymentMethod, BookingStatus.PENDING_PAYMENT, total, customer));
            return new PendingBookingRecord(bookingId, userId, total, extendedHoldExpiresAt);
        }

        @Override
        public BookingConfirmationResult confirmBookingPaid(String bookingId, String showtimeId, List<String> seatIds,
                                                              String clientId, String transactionCode,
                                                              String rawResponse, Instant now)
                throws SeatHoldExpiredException {
            List<Seat> booked = new ArrayList<>();
            List<Ticket> tickets = new ArrayList<>();
            BigDecimal total = BigDecimal.ZERO;
            for (String id : seatIds) {
                Seat s = seatRepo.seats.get(id);
                if (s == null || s.getStatus() != SeatStatus.HOLDING || !clientId.equals(s.getHeldByClientId())) {
                    throw new SeatHoldExpiredException("Hết hạn giữ ghế: " + id, List.of(id));
                }
                s.setStatus(SeatStatus.BOOKED);
                s.setHeldByClientId(null);
                s.setHoldExpiresAt(null);
                booked.add(new Seat(s));

                String tk = "TK-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
                tickets.add(new Ticket(tk, bookingId, showtimeId, "Dune 2", "Room 1",
                        LocalDateTime.now().plusHours(2), id, s.getType(), s.getPrice(), "CINEMA|" + tk, now));
                total = total.add(s.getPrice());
            }
            PersistedBookingRecord old = persisted.get(bookingId);
            persisted.put(bookingId, new PersistedBookingRecord(
                    bookingId, old.userId(), showtimeId, seatIds, clientId,
                    old.paymentMethod(), BookingStatus.PAID, total, old.customer()));
            ticketsMap.put(bookingId, tickets);
            confirmPaidCount.merge(bookingId, 1, Integer::sum);
            return new BookingConfirmationResult(tickets, booked, total);
        }

        @Override
        public void markBookingPaidExpired(String bookingId, String transactionCode, String rawResponse, Instant now) {
            PersistedBookingRecord old = persisted.get(bookingId);
            if (old != null) {
                persisted.put(bookingId, new PersistedBookingRecord(
                        bookingId, old.userId(), old.showtimeId(), old.seatIds(), old.heldByClientId(),
                        old.paymentMethod(), BookingStatus.PAID_EXPIRED, old.totalAmount(), old.customer()));
            }
        }

        @Override
        public void updateBookingFailedOrCancelled(String bookingId, BookingStatus status, String rawResponse) {
            PersistedBookingRecord old = persisted.get(bookingId);
            if (old != null) {
                persisted.put(bookingId, new PersistedBookingRecord(
                        bookingId, old.userId(), old.showtimeId(), old.seatIds(), old.heldByClientId(),
                        old.paymentMethod(), status, old.totalAmount(), old.customer()));
            }
        }

        @Override
        public PersistedBookingRecord findBookingSnapshot(String bookingId) {
            return persisted.get(bookingId);
        }

        @Override
        public List<Ticket> findTicketsByBookingId(String bookingId) {
            return ticketsMap.getOrDefault(bookingId, List.of());
        }
    }
}
