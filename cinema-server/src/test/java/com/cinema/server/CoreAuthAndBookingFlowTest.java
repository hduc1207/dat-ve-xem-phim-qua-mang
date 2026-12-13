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
import com.cinema.shared.exception.SeatHoldExpiredException;
import com.cinema.shared.exception.TicketSoldOutException;
import com.cinema.shared.model.Movie;
import com.cinema.shared.model.Seat;
import com.cinema.shared.model.Showtime;
import com.cinema.shared.model.Ticket;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.Message;
import com.cinema.shared.protocol.dto.AuthResponse;
import com.cinema.shared.protocol.dto.BookingResultResponse;
import com.cinema.shared.protocol.dto.ConfirmBookingRequest;
import com.cinema.shared.protocol.dto.HoldSeatRequest;
import com.cinema.shared.protocol.dto.HoldSeatResponse;
import com.cinema.shared.protocol.dto.LoginRequest;
import com.cinema.shared.protocol.dto.PaymentInitResponse;
import com.cinema.shared.protocol.dto.RegisterRequest;
import com.cinema.shared.protocol.dto.SeatUpdateEvent;
import com.cinema.shared.protocol.dto.WelcomeEvent;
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
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Kiểm thử trọn vẹn luồng Core Backend & Protocol:
 * WELCOME -> REGISTER -> LOGIN -> GET_SEATS -> HOLD_SEATS -> INIT_PAYMENT (payOS) -> khách chuyển khoản
 * -> CHECK_PAYMENT_STATUS (Server hỏi payOS, chốt vé) -> Server Push.
 */
class CoreAuthAndBookingFlowTest {

    private SocketServer server;
    private final FakePayOsGateway payOs = new FakePayOsGateway();
    private BookingService bookingService;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.close();
        }
    }

    private int startFullCoreServer() throws IOException {
        InMemoryMovieRepo movieRepo = new InMemoryMovieRepo();
        InMemoryShowtimeRepo showtimeRepo = new InMemoryShowtimeRepo();
        InMemorySeatRepo seatRepo = new InMemorySeatRepo();
        InMemoryUserRepo userRepo = new InMemoryUserRepo();
        InMemoryBookingRepo bookingRepo = new InMemoryBookingRepo(seatRepo);

        ClientSessionRegistry registry = new ClientSessionRegistry();
        AuthService authService = new AuthService(userRepo, new PasswordHasher());
        TicketManager ticketManager = new TicketManager(movieRepo, showtimeRepo, seatRepo, registry, 300);
        bookingService = new BookingService(bookingRepo, ticketManager, registry,
                Map.of(PaymentMethod.PAYOS, payOs), null);
        ticketManager.setLifecycleListener(bookingService);

        server = new SocketServer("127.0.0.1", 0, ticketManager, registry, bookingService, authService);
        server.start();
        return server.getActualPort();
    }

    @Test
    void shouldCompleteWelcomeAuthHoldConfirmBookingAndBroadcastPush() throws Exception {
        int port = startFullCoreServer();

        try (PushAwareTcpClient client1 = new PushAwareTcpClient("127.0.0.1", port);
             PushAwareTcpClient client2 = new PushAwareTcpClient("127.0.0.1", port)) {

            // 1. Server tự đẩy gói WELCOME kèm clientId ngay khi kết nối
            WelcomeEvent welcome1 = client1.awaitWelcome();
            WelcomeEvent welcome2 = client2.awaitWelcome();
            assertNotNull(welcome1.getClientId());
            assertTrue(welcome1.getClientId().startsWith("CLI-"));
            assertEquals(300, welcome1.getHoldDurationSeconds());
            assertFalse(welcome1.getClientId().equals(welcome2.getClientId()));

            // 2. Đăng ký & kiểm tra trùng email
            Message regRes = client1.request(MessageType.REGISTER,
                    new RegisterRequest("Nguyen Van A", "vana@example.com", "0901234567", "secret123"));
            assertTrue(regRes.isSuccess());
            AuthResponse auth1 = regRes.getPayloadAs(AuthResponse.class);
            assertEquals("vana@example.com", auth1.getUser().getEmail());
            assertEquals(welcome1.getClientId(), auth1.getSessionClientId());

            Message dupReg = client2.request(MessageType.REGISTER,
                    new RegisterRequest("Duplicate", "vana@example.com", "0909999999", "secret123"));
            assertFalse(dupReg.isSuccess());
            assertEquals(ErrorCode.EMAIL_ALREADY_EXISTS, dupReg.getErrorCode());

            // 3. Đăng xuất -> Đăng nhập sai mật khẩu -> Đăng nhập đúng mật khẩu
            assertTrue(client1.request(MessageType.LOGOUT, null).getPayloadAs(Boolean.class));
            Message wrongLogin = client1.request(MessageType.LOGIN,
                    new LoginRequest("vana@example.com", "wrong-pass"));
            assertFalse(wrongLogin.isSuccess());
            assertEquals(ErrorCode.AUTH_FAILED, wrongLogin.getErrorCode());

            Message okLogin = client1.request(MessageType.LOGIN,
                    new LoginRequest("vana@example.com", "secret123"));
            assertTrue(okLogin.isSuccess());

            // 4. Client 2 mở xem suất chiếu ST-01 để nhận Server Push
            Message seatsRes2 = client2.request(MessageType.GET_SEATS, "ST-01");
            assertTrue(seatsRes2.isSuccess());

            // 5. Client 1 giữ ghế B1, B2 -> Client 2 nhận push HOLDING
            Message holdResMsg = client1.request(MessageType.HOLD_SEATS,
                    new HoldSeatRequest("ST-01", List.of("B1", "B2")));
            assertTrue(holdResMsg.isSuccess());
            HoldSeatResponse holdRes = holdResMsg.getPayloadAs(HoldSeatResponse.class);
            assertEquals(BigDecimal.valueOf(180000), holdRes.getTotalAmount());

            SeatUpdateEvent holdPush = client2.awaitSeatPush();
            assertEquals("ST-01", holdPush.getShowtimeId());
            assertTrue(holdPush.getUpdatedSeats().stream()
                    .allMatch(s -> s.getStatus() == SeatStatus.HOLDING
                            && welcome1.getClientId().equals(s.getHeldByClientId())));

            // 6. Client 1 tạo đơn thanh toán payOS (customer=null -> tự lấy authenticatedUser)
            Message initPayMsg = client1.request(MessageType.INIT_PAYMENT,
                    new ConfirmBookingRequest("ST-01", List.of("B1", "B2"), null, PaymentMethod.PAYOS));
            assertTrue(initPayMsg.isSuccess());
            PaymentInitResponse initPay = initPayMsg.getPayloadAs(PaymentInitResponse.class);
            assertTrue(initPay.getBookingId().startsWith("BK-"));
            assertEquals(BigDecimal.valueOf(180000), initPay.getTotalAmount());

            // Khách quét VietQR và chuyển khoản -> bấm "Kiểm tra trạng thái": Server hỏi payOS và chốt vé
            payOs.markPaid(initPay.getBookingId(), initPay.getTotalAmount());
            Message confirmMsg = client1.request(MessageType.CHECK_PAYMENT_STATUS, initPay.getBookingId());
            assertTrue(confirmMsg.isSuccess());
            BookingResultResponse bookingResult = confirmMsg.getPayloadAs(BookingResultResponse.class);
            assertEquals(BookingStatus.PAID, bookingResult.getStatus());
            assertEquals(2, bookingResult.getTickets().size());
            assertTrue(bookingResult.getTickets().get(0).getQrContent().startsWith("CINEMA|"));

            // 7. Client 2 nhận push BOOKED và không thể giữ ghế B1 nữa
            SeatUpdateEvent bookedPush = client2.awaitSeatPush();
            assertTrue(bookedPush.getUpdatedSeats().stream().allMatch(s -> s.getStatus() == SeatStatus.BOOKED));

            Message tryBuyB1 = client2.request(MessageType.HOLD_SEATS,
                    new HoldSeatRequest("ST-01", List.of("B1")));
            assertFalse(tryBuyB1.isSuccess());
            assertEquals(ErrorCode.TICKET_SOLD_OUT, tryBuyB1.getErrorCode());

            // 8. Kiểm tra hủy đơn đang chờ thanh toán sẽ nhả lại ghế
            assertTrue(client2.request(MessageType.HOLD_SEATS,
                    new HoldSeatRequest("ST-01", List.of("B3"))).isSuccess());
            User guest = new User(null, "Guest User", "guest@example.com", "0912345678");
            PaymentInitResponse guestPay = client2.request(MessageType.INIT_PAYMENT,
                    new ConfirmBookingRequest("ST-01", List.of("B3"), guest, PaymentMethod.PAYOS))
                    .getPayloadAs(PaymentInitResponse.class);

            Message cancelMsg = client2.request(MessageType.CANCEL_BOOKING, guestPay.getBookingId());
            assertTrue(cancelMsg.isSuccess());
            assertTrue(cancelMsg.getPayloadAs(Boolean.class));

            // B3 đã quay về AVAILABLE -> Client 1 giữ được B3
            assertTrue(client1.request(MessageType.HOLD_SEATS,
                    new HoldSeatRequest("ST-01", List.of("B3"))).isSuccess());
        }
    }

    /**
     * Kiểm thử các lỗi logic đã sửa (xem BAO_CAO_SUA_LOI.docx):
     *  #1 INIT_PAYMENT lặp lại không tạo đơn trùng / không gia hạn vô hạn
     *  #2 Đăng xuất nhả ghế + người sau không xem được đơn của người trước
     *  #4 Chủ đơn hủy được đơn từ phiên (kết nối) khác
     */
    @Test
    void shouldFixDuplicatePendingLogoutLeakAndCrossSessionOwnership() throws Exception {
        int port = startFullCoreServer();

        try (PushAwareTcpClient c1 = new PushAwareTcpClient("127.0.0.1", port);
             PushAwareTcpClient c2 = new PushAwareTcpClient("127.0.0.1", port)) {
            c1.awaitWelcome();
            c2.awaitWelcome();
            assertTrue(c1.request(MessageType.REGISTER,
                    new RegisterRequest("User A", "a@example.com", "0901000001", "secret123")).isSuccess());
            assertTrue(c2.request(MessageType.REGISTER,
                    new RegisterRequest("User B", "b@example.com", "0901000002", "secret123")).isSuccess());

            // --- #1: gọi INIT_PAYMENT 2 lần cho cùng bộ ghế -> cùng 1 đơn ---
            assertTrue(c1.request(MessageType.HOLD_SEATS,
                    new HoldSeatRequest("ST-01", List.of("B4", "B5"))).isSuccess());
            PaymentInitResponse first = c1.request(MessageType.INIT_PAYMENT,
                    new ConfirmBookingRequest("ST-01", List.of("B4", "B5"), null, PaymentMethod.PAYOS))
                    .getPayloadAs(PaymentInitResponse.class);
            PaymentInitResponse again = c1.request(MessageType.INIT_PAYMENT,
                    new ConfirmBookingRequest("ST-01", List.of("B5", "B4"), null, PaymentMethod.PAYOS))
                    .getPayloadAs(PaymentInitResponse.class);
            assertEquals(first.getBookingId(), again.getBookingId(), "Không được tạo đơn trùng");
            assertEquals(first.getHoldExpiresAt(), again.getHoldExpiresAt(), "Không được gia hạn giữ ghế lần 2");

            // Tạo đơn khác chỉ chứa 1 phần ghế của đơn đang chờ -> bị từ chối
            Message partial = c1.request(MessageType.INIT_PAYMENT,
                    new ConfirmBookingRequest("ST-01", List.of("B4"), null, PaymentMethod.PAYOS));
            assertFalse(partial.isSuccess());
            assertEquals(ErrorCode.BOOKING_INVALID_STATE, partial.getErrorCode());

            // --- #4: A đăng nhập ở kết nối khác (c2) vẫn hủy được đơn của mình ---
            assertTrue(c2.request(MessageType.LOGOUT, null).isSuccess());
            assertTrue(c2.request(MessageType.LOGIN, new LoginRequest("a@example.com", "secret123")).isSuccess());
            Message cancel = c2.request(MessageType.CANCEL_BOOKING, first.getBookingId());
            assertTrue(cancel.isSuccess(), "Chủ đơn phải hủy được từ phiên khác: " + cancel.getErrorMessage());
            assertTrue(cancel.getPayloadAs(Boolean.class));
            // Ghế B4, B5 (do c1 giữ) đã được nhả -> c2 giữ lại được
            assertTrue(c2.request(MessageType.HOLD_SEATS,
                    new HoldSeatRequest("ST-01", List.of("B4"))).isSuccess());

            // --- #2: A (c1) giữ ghế + tạo đơn rồi đăng xuất ---
            assertTrue(c1.request(MessageType.HOLD_SEATS,
                    new HoldSeatRequest("ST-01", List.of("B6"))).isSuccess());
            PaymentInitResponse leaked = c1.request(MessageType.INIT_PAYMENT,
                    new ConfirmBookingRequest("ST-01", List.of("B6"), null, PaymentMethod.PAYOS))
                    .getPayloadAs(PaymentInitResponse.class);
            assertTrue(c1.request(MessageType.LOGOUT, null).isSuccess());

            // Người khác (C) đăng nhập cùng cửa sổ c1 -> không xem/hủy được đơn của A
            assertTrue(c1.request(MessageType.REGISTER,
                    new RegisterRequest("User C", "c@example.com", "0901000003", "secret123")).isSuccess());
            Message peek = c1.request(MessageType.CHECK_PAYMENT_STATUS, leaked.getBookingId());
            assertFalse(peek.isSuccess(), "C không được xem đơn của A");
            // Đơn đã bị hủy khi A đăng xuất (RESOURCE_NOT_FOUND với repo giả lập trong RAM),
            // hoặc còn bản ghi trong CSDL thật nhưng bị chặn quyền (UNAUTHORIZED)
            assertTrue(peek.getErrorCode() == ErrorCode.UNAUTHORIZED
                    || peek.getErrorCode() == ErrorCode.RESOURCE_NOT_FOUND, "code=" + peek.getErrorCode());

            // Ghế B6 đã được nhả khi A đăng xuất -> người khác giữ được ngay
            assertTrue(c2.request(MessageType.HOLD_SEATS,
                    new HoldSeatRequest("ST-01", List.of("B6"))).isSuccess());
        }
    }

    /**
     * Server tự hỏi payOS định kỳ (pollPendingPayments):
     *  - Khách đã chuyển khoản -> Server chốt vé và PUSH BOOKING_COMPLETED về đúng Client (không cần Client hỏi).
     *  - Khách hủy trên trang payOS -> đơn bị hủy, ghế được nhả cho người khác.
     *  - Khách hủy đơn trên ứng dụng -> link payOS cũng bị hủy.
     */
    @Test
    void shouldPollPayOsAndPushTicketsOrReleaseSeats() throws Exception {
        int port = startFullCoreServer();

        try (PushAwareTcpClient c1 = new PushAwareTcpClient("127.0.0.1", port);
             PushAwareTcpClient c2 = new PushAwareTcpClient("127.0.0.1", port)) {
            c1.awaitWelcome();
            c2.awaitWelcome();
            assertTrue(c1.request(MessageType.REGISTER,
                    new RegisterRequest("Payer", "payer@example.com", "0901000009", "secret123")).isSuccess());

            // Đã chuyển khoản -> lượt hỏi định kỳ chốt vé và đẩy vé về Client 1
            assertTrue(c1.request(MessageType.HOLD_SEATS, new HoldSeatRequest("ST-01", List.of("B1"))).isSuccess());
            PaymentInitResponse paidOrder = c1.request(MessageType.INIT_PAYMENT,
                    new ConfirmBookingRequest("ST-01", List.of("B1"), null, PaymentMethod.PAYOS))
                    .getPayloadAs(PaymentInitResponse.class);
            assertTrue(paidOrder.getQrData().startsWith("VIETQR-FAKE"));
            bookingService.pollPendingPayments();             // chưa trả tiền -> không có gì xảy ra
            payOs.markPaid(paidOrder.getBookingId(), paidOrder.getTotalAmount());
            bookingService.pollPendingPayments();
            BookingResultResponse pushed = c1.awaitBookingPush();
            assertEquals(paidOrder.getBookingId(), pushed.getBookingId());
            assertEquals(BookingStatus.PAID, pushed.getStatus());
            assertEquals(1, pushed.getTickets().size());

            // Khách hủy trên trang payOS -> ghế B2 được nhả, người khác giữ được
            assertTrue(c1.request(MessageType.HOLD_SEATS, new HoldSeatRequest("ST-01", List.of("B2"))).isSuccess());
            PaymentInitResponse cancelledOrder = c1.request(MessageType.INIT_PAYMENT,
                    new ConfirmBookingRequest("ST-01", List.of("B2"), null, PaymentMethod.PAYOS))
                    .getPayloadAs(PaymentInitResponse.class);
            payOs.markCancelled(cancelledOrder.getBookingId());
            bookingService.pollPendingPayments();
            assertTrue(c2.request(MessageType.HOLD_SEATS, new HoldSeatRequest("ST-01", List.of("B2"))).isSuccess());

            // Hủy đơn trên ứng dụng -> link payOS cũng bị hủy
            assertTrue(c1.request(MessageType.HOLD_SEATS, new HoldSeatRequest("ST-01", List.of("B3"))).isSuccess());
            PaymentInitResponse appCancel = c1.request(MessageType.INIT_PAYMENT,
                    new ConfirmBookingRequest("ST-01", List.of("B3"), null, PaymentMethod.PAYOS))
                    .getPayloadAs(PaymentInitResponse.class);
            assertTrue(c1.request(MessageType.CANCEL_BOOKING, appCancel.getBookingId()).getPayloadAs(Boolean.class));
            assertTrue(payOs.cancelledLinks.containsKey(appCancel.getBookingId()));
        }
    }

    // =========================================================================
    // Helper TCP Client có luồng đọc Push & In-memory Test Repositories
    // =========================================================================

    private static final class PushAwareTcpClient implements AutoCloseable {
        private final Socket socket;
        private final ObjectOutputStream oos;
        private final ObjectInputStream ois;
        private final BlockingQueue<WelcomeEvent> welcomes = new LinkedBlockingQueue<>();
        private final BlockingQueue<SeatUpdateEvent> seatPushes = new LinkedBlockingQueue<>();
        private final BlockingQueue<BookingResultResponse> bookingPushes = new LinkedBlockingQueue<>();
        private final Map<String, BlockingQueue<Message>> pendingResponses = new ConcurrentHashMap<>();
        private final Thread readerThread;
        private volatile boolean open = true;

        PushAwareTcpClient(String host, int port) throws IOException {
            this.socket = new Socket(host, port);
            this.oos = new ObjectOutputStream(socket.getOutputStream());
            this.oos.flush();
            this.ois = new ObjectInputStream(socket.getInputStream());
            this.readerThread = new Thread(this::readLoop, "test-client-reader");
            this.readerThread.setDaemon(true);
            this.readerThread.start();
        }

        private void readLoop() {
            try {
                while (open && !socket.isClosed()) {
                    Message msg = (Message) ois.readObject();
                    if (msg.getType() == MessageType.WELCOME) {
                        welcomes.offer(msg.getPayloadAs(WelcomeEvent.class));
                    } else if (msg.getType() == MessageType.SEAT_UPDATED) {
                        seatPushes.offer(msg.getPayloadAs(SeatUpdateEvent.class));
                    } else if (msg.getType() == MessageType.BOOKING_COMPLETED) {
                        bookingPushes.offer(msg.getPayloadAs(BookingResultResponse.class));
                    } else if (msg.getRequestId() != null) {
                        BlockingQueue<Message> q = pendingResponses.get(msg.getRequestId());
                        if (q != null) {
                            q.offer(msg);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }

        WelcomeEvent awaitWelcome() throws InterruptedException {
            WelcomeEvent w = welcomes.poll(5, TimeUnit.SECONDS);
            assertNotNull(w, "Phải nhận được gói WELCOME ngay khi kết nối");
            return w;
        }

        SeatUpdateEvent awaitSeatPush() throws InterruptedException {
            SeatUpdateEvent e = seatPushes.poll(5, TimeUnit.SECONDS);
            assertNotNull(e, "Phải nhận được gói push SEAT_UPDATED");
            return e;
        }

        BookingResultResponse awaitBookingPush() throws InterruptedException {
            BookingResultResponse r = bookingPushes.poll(5, TimeUnit.SECONDS);
            assertNotNull(r, "Phải nhận được gói push BOOKING_COMPLETED");
            return r;
        }

        Message request(MessageType type, Object payload) throws Exception {
            Message req = Message.request(type, "TEST-CLIENT", payload);
            BlockingQueue<Message> q = new LinkedBlockingQueue<>(1);
            pendingResponses.put(req.getRequestId(), q);
            synchronized (oos) {
                oos.reset();
                oos.writeObject(req);
                oos.flush();
            }
            Message res = q.poll(5, TimeUnit.SECONDS);
            pendingResponses.remove(req.getRequestId());
            assertNotNull(res, "Timeout chờ phản hồi cho lệnh " + type);
            return res;
        }

        @Override
        public void close() throws IOException {
            open = false;
            socket.close();
            readerThread.interrupt();
        }
    }

    private static final class InMemoryUserRepo extends UserRepository {
        private final Map<String, UserRecord> byEmail = new ConcurrentHashMap<>();

        InMemoryUserRepo() {
            super(null);
        }

        @Override
        public Optional<UserRecord> findByEmail(String email) {
            return Optional.ofNullable(byEmail.get(email.trim().toLowerCase()));
        }

        @Override
        public User createUser(String fullName, String email, String phone, String passwordHash, String role) {
            User user = new User("USR-" + UUID.randomUUID().toString().substring(0, 6),
                    fullName, email.toLowerCase(), phone, role);
            byEmail.put(email.toLowerCase(), new UserRecord(user, passwordHash));
            return user;
        }

        @Override
        public User activateGuestAccount(String userId, String fullName, String phone, String passwordHash) {
            throw new UnsupportedOperationException();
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

    private static final class InMemorySeatRepo extends SeatRepository {
        final Map<String, Seat> seats = new LinkedHashMap<>();

        InMemorySeatRepo() {
            super(null);
            for (int c = 1; c <= 6; c++) {
                String id = "B" + c;
                seats.put(id, new Seat(id, "ST-01", "B", 1, c - 1,
                        SeatType.STANDARD, BigDecimal.valueOf(90000),
                        SeatStatus.AVAILABLE, null, null));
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
                Seat s = seats.get(seatId);
                if (s == null || s.getStatus() != SeatStatus.AVAILABLE) {
                    conflicts.add(seatId);
                }
            }
            if (!conflicts.isEmpty()) {
                throw new TicketSoldOutException("Ghế đã có người giữ/mua: " + conflicts, conflicts);
            }
            List<Seat> held = new ArrayList<>();
            for (String seatId : seatIds) {
                Seat s = seats.get(seatId);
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
            for (String seatId : seatIds) {
                Seat s = seats.get(seatId);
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
            List<Seat> released = new ArrayList<>();
            for (Seat s : seats.values()) {
                if (s.getStatus() == SeatStatus.HOLDING && clientId.equals(s.getHeldByClientId())) {
                    s.setStatus(SeatStatus.AVAILABLE);
                    s.setHeldByClientId(null);
                    s.setHoldExpiresAt(null);
                    released.add(new Seat(s));
                }
            }
            return released.isEmpty() ? Map.of() : Map.of("ST-01", released);
        }

        @Override
        public Map<String, List<Seat>> releaseExpiredHolds(Instant now) {
            return Map.of();
        }
    }

    private static final class InMemoryBookingRepo extends BookingRepository {
        private final InMemorySeatRepo seatRepo;
        private final Map<String, List<Ticket>> ticketsByBooking = new ConcurrentHashMap<>();

        InMemoryBookingRepo(InMemorySeatRepo seatRepo) {
            super(null, seatRepo);
            this.seatRepo = seatRepo;
        }

        @Override
        public PendingBookingRecord createPendingBooking(String showtimeId, List<String> seatIds,
                                                         String clientId, User customer,
                                                         PaymentMethod paymentMethod, Instant now)
                throws SeatHoldExpiredException {
            BigDecimal total = BigDecimal.ZERO;
            Instant expiresAt = null;
            for (String id : seatIds) {
                Seat s = seatRepo.seats.get(id);
                if (s == null || s.getStatus() != SeatStatus.HOLDING || !clientId.equals(s.getHeldByClientId())) {
                    throw new SeatHoldExpiredException("Ghế không còn giữ hợp lệ: " + id, List.of(id));
                }
                total = total.add(s.getPrice());
                expiresAt = s.getHoldExpiresAt();
            }
            String bookingId = "BK-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
            return new PendingBookingRecord(bookingId, total, expiresAt);
        }

        @Override
        public BookingConfirmationResult confirmBookingPaid(String bookingId, String showtimeId,
                                                              List<String> seatIds, String clientId,
                                                              String transactionCode, String rawResponse,
                                                              Instant now) throws SeatHoldExpiredException {
            List<Seat> bookedSeats = new ArrayList<>();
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
                bookedSeats.add(new Seat(s));

                String tk = "TK-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
                tickets.add(new Ticket(tk, bookingId, showtimeId, "Dune 2", "Phòng 01",
                        LocalDateTime.now().plusHours(2), id, s.getType(), s.getPrice(),
                        "CINEMA|" + tk + "|" + bookingId + "|" + showtimeId + "|" + id, now));
                total = total.add(s.getPrice());
            }
            ticketsByBooking.put(bookingId, tickets);
            return new BookingConfirmationResult(tickets, bookedSeats, total);
        }

        @Override
        public void updateBookingFailedOrCancelled(String bookingId, BookingStatus status, String rawResponse) {
        }

        @Override
        public List<Ticket> findTicketsByBookingId(String bookingId) {
            return ticketsByBooking.getOrDefault(bookingId, List.of());
        }
    }
}
