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
import com.cinema.server.service.PasswordResetService;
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
import com.cinema.shared.protocol.dto.ResetPasswordRequest;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Kiểm thử trọn vẹn luồng Core Backend & Protocol: WELCOME -> REGISTER -> LOGIN -> GET_SEATS -> HOLD_SEATS -> INIT_PAYMENT (payOS) -> khách chuyển khoản -> CHECK_PAYMENT_STATUS (Server hỏi payOS, chốt vé) -> Server Push. */
class CoreAuthAndBookingFlowTest {

    private SocketServer server;
    private final FakePayOsGateway payOs = new FakePayOsGateway();
    private BookingService bookingService;
    private InMemoryBookingRepo bookingRepo;
    private TicketManager ticketManager;
    private ClientSessionRegistry registry;
    private final BlockingQueue<String> sentOtps = new LinkedBlockingQueue<>();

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
        bookingRepo = new InMemoryBookingRepo(seatRepo);

        registry = new ClientSessionRegistry();
        AuthService authService = new AuthService(userRepo, new PasswordHasher());
        authService.setPasswordResetService(new PasswordResetService(userRepo, new PasswordHasher(),
                new PasswordResetService.OtpSender() {
                    @Override
                    public boolean isConfigured() {
                        return true;
                    }

                    @Override
                    public void sendOtp(User user, String otp, long ttlMinutes) {
                        sentOtps.offer(otp);
                    }
                }));
        ticketManager = new TicketManager(movieRepo, showtimeRepo, seatRepo, registry, 300);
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

    /** Kiểm thử các lỗi logic đã sửa (xem BAO_CAO_SUA_LOI.docx): #1 INIT_PAYMENT lặp lại không tạo đơn trùng / không gia hạn vô hạn #2 Đăng xuất nhả ghế + người sau không xem được đơn của người trước #4 Chủ đơn hủy được đơn từ phiên (kết nối) khác */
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

            assertTrue(c2.request(MessageType.LOGOUT, null).isSuccess());
            assertTrue(c2.request(MessageType.LOGIN, new LoginRequest("a@example.com", "secret123")).isSuccess());
            Message cancel = c2.request(MessageType.CANCEL_BOOKING, first.getBookingId());
            assertTrue(cancel.isSuccess(), "Chủ đơn phải hủy được từ phiên khác: " + cancel.getErrorMessage());
            assertTrue(cancel.getPayloadAs(Boolean.class));
            // Ghế B4, B5 (do c1 giữ) đã được nhả -> c2 giữ lại được
            assertTrue(c2.request(MessageType.HOLD_SEATS,
                    new HoldSeatRequest("ST-01", List.of("B4"))).isSuccess());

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
            // Đơn đã bị hủy khi A đăng xuất (RESOURCE_NOT_FOUND với repo giả lập trong RAM), hoặc còn bản ghi trong CSDL thật nhưng bị chặn quyền (UNAUTHORIZED)
            assertTrue(peek.getErrorCode() == ErrorCode.UNAUTHORIZED
                    || peek.getErrorCode() == ErrorCode.RESOURCE_NOT_FOUND, "code=" + peek.getErrorCode());

            // Ghế B6 đã được nhả khi A đăng xuất -> người khác giữ được ngay
            assertTrue(c2.request(MessageType.HOLD_SEATS,
                    new HoldSeatRequest("ST-01", List.of("B6"))).isSuccess());
        }
    }

    /** Server tự hỏi payOS định kỳ (pollPendingPayments): - Khách đã chuyển khoản -> Server chốt vé và PUSH BOOKING_COMPLETED về đúng Client (không cần Client hỏi). */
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

    private PaymentInitResponse holdAndInit(PushAwareTcpClient c, String email, String seat) throws Exception {
        assertTrue(c.request(MessageType.REGISTER,
                new RegisterRequest("Khach " + seat, email, "0901000" + Math.abs(email.hashCode() % 1000), "secret123")).isSuccess());
        assertTrue(c.request(MessageType.HOLD_SEATS, new HoldSeatRequest("ST-01", List.of(seat))).isSuccess());
        Message init = c.request(MessageType.INIT_PAYMENT,
                new ConfirmBookingRequest("ST-01", List.of(seat), null, PaymentMethod.PAYOS));
        assertTrue(init.isSuccess(), init.getErrorMessage());
        return init.getPayloadAs(PaymentInitResponse.class);
    }

    @Test
    void dashboardMonitorShouldTrackActionsHoldsAndPaymentPerClient() throws Exception {
        int port = startFullCoreServer();
        try (PushAwareTcpClient c = new PushAwareTcpClient("127.0.0.1", port)) {
            c.awaitWelcome();
            PaymentInitResponse order = holdAndInit(c, "monitor@example.com", "C9");
            var monitor = registry.getActivityMonitor();
            String clientId = registry.getActiveSessionsSnapshot().get(0).clientId();

            var view = monitor.view(clientId);
            assertEquals("monitor@example.com", view.user());
            assertTrue(view.lastAction().startsWith("Bấm thanh toán ghế C9"), view.lastAction());
            assertEquals(1, view.heldSeatCount());
            assertNotNull(view.earliestHoldExpiry());
            assertTrue(view.earliestHoldExpiry().isAfter(java.time.Instant.now()));
            assertEquals(com.cinema.server.monitor.ClientActivityMonitor.PaymentStage.PENDING, view.payment().stage());
            assertEquals(order.getBookingId(), view.payment().bookingId());

            payOs.markPaid(order.getBookingId(), order.getTotalAmount());
            bookingService.pollPendingPayments();
            c.awaitBookingPush();
            view = monitor.view(clientId);
            assertEquals(com.cinema.server.monitor.ClientActivityMonitor.PaymentStage.PAID, view.payment().stage());
            assertEquals(0, view.heldSeatCount());

            assertFalse(c.request(MessageType.HOLD_SEATS, new HoldSeatRequest("ST-01", List.of("C9"))).isSuccess());
            view = monitor.view(clientId);
            assertTrue(view.lastActionFailed(), view.lastAction());

            var history = monitor.history(clientId, 100).stream().map(e -> e.text()).toList();
            assertTrue(history.stream().anyMatch(h -> h.startsWith("Giữ ghế C9")), history.toString());
            assertTrue(history.stream().anyMatch(h -> h.startsWith("Đã thanh toán đơn " + order.getBookingId())), history.toString());
        }
    }

    @Test
    void forgotPasswordOverNetworkShouldResetWithOtpAndNeverLogSecrets() throws Exception {
        int port = startFullCoreServer();
        try (PushAwareTcpClient c = new PushAwareTcpClient("127.0.0.1", port)) {
            c.awaitWelcome();
            assertTrue(c.request(MessageType.REGISTER,
                    new RegisterRequest("Quen Mat Khau", "forgot@example.com", "0901111222", "old-pass1")).isSuccess());
            assertTrue(c.request(MessageType.LOGOUT, null).isSuccess());

            Message unknown = c.request(MessageType.FORGOT_PASSWORD, "nobody@example.com");
            Message known = c.request(MessageType.FORGOT_PASSWORD, "Forgot@Example.com");
            assertTrue(unknown.isSuccess());
            assertTrue(known.isSuccess());
            assertEquals(unknown.getPayloadAs(String.class), known.getPayloadAs(String.class));

            String otp = sentOtps.poll(5, TimeUnit.SECONDS);
            assertNotNull(otp, "Phải gửi mã OTP cho email đã đăng ký");
            assertNull(sentOtps.poll(200, TimeUnit.MILLISECONDS), "Không được gửi mã cho email chưa đăng ký");

            String wrongOtp = otp.equals("000000") ? "111111" : "000000";
            Message wrong = c.request(MessageType.RESET_PASSWORD,
                    new ResetPasswordRequest("forgot@example.com", wrongOtp, "new-pass1"));
            assertFalse(wrong.isSuccess());
            assertEquals(ErrorCode.AUTH_FAILED, wrong.getErrorCode());

            assertTrue(c.request(MessageType.RESET_PASSWORD,
                    new ResetPasswordRequest("forgot@example.com", otp, "new-pass1")).isSuccess());

            assertFalse(c.request(MessageType.LOGIN, new LoginRequest("forgot@example.com", "old-pass1")).isSuccess());
            assertTrue(c.request(MessageType.LOGIN, new LoginRequest("forgot@example.com", "new-pass1")).isSuccess());

            String clientId = registry.getActiveSessionsSnapshot().get(0).clientId();
            List<String> history = registry.getActivityMonitor().history(clientId, 100).stream()
                    .map(e -> e.text()).toList();
            assertTrue(history.stream().anyMatch(h -> h.startsWith("Quên mật khẩu: xin mã OTP")), history.toString());
            assertTrue(history.stream().anyMatch(h -> h.startsWith("Đặt lại mật khẩu bằng OTP")), history.toString());
            for (String h : history) {
                assertFalse(h.contains(otp) || h.contains("new-pass1") || h.contains("old-pass1"),
                        "Nhật ký lộ bí mật: " + h);
            }
        }
    }

    @Test
    void dashboardMonitorShouldReportExpiredHolds() {
        var monitor = new com.cinema.server.monitor.ClientActivityMonitor();
        java.time.Instant now = java.time.Instant.now();
        monitor.onSeatsHeld("CL-1", "ST-01", List.of("A1", "A2"), now.minusSeconds(1));
        monitor.onSeatsHeld("CL-1", "ST-02", List.of("B1"), now.plusSeconds(300));
        monitor.expireHolds(now);
        var view = monitor.view("CL-1");
        assertEquals(1, view.heldSeatCount());
        assertEquals("ST-02", view.holds().get(0).showtimeId());
        assertTrue(monitor.history("CL-1", 10).get(0).text().startsWith("Hết giờ giữ ghế A1, A2 (ST-01)"));
    }

    @Test
    void p1_lateTransferAfterSeatsReleasedShouldBeRecordedForRefund() throws Exception {
        int port = startFullCoreServer();
        try (PushAwareTcpClient c = new PushAwareTcpClient("127.0.0.1", port)) {
            c.awaitWelcome();
            PaymentInitResponse order = holdAndInit(c, "late@example.com", "C1");

            assertTrue(c.request(MessageType.LOGOUT, null).isSuccess());
            assertEquals(BookingStatus.CANCELLED, bookingRepo.statuses.get(order.getBookingId()));
            assertEquals(1, bookingService.getWatchedAbandonedCount());

            payOs.markPaid(order.getBookingId(), order.getTotalAmount());
            bookingService.pollPendingPayments();
            assertTrue(payOs.cancelledLinks.containsKey(order.getBookingId()), "Link payOS phải được hủy");
            assertEquals(BookingStatus.PAID_EXPIRED, bookingRepo.statuses.get(order.getBookingId()));
            assertEquals(0, bookingService.getWatchedAbandonedCount());
        }
    }

    @Test
    void p1_abandonedUnpaidOrderShouldOnlyCancelLink() throws Exception {
        int port = startFullCoreServer();
        try (PushAwareTcpClient c = new PushAwareTcpClient("127.0.0.1", port)) {
            c.awaitWelcome();
            PaymentInitResponse order = holdAndInit(c, "unpaid@example.com", "C2");
            assertTrue(c.request(MessageType.LOGOUT, null).isSuccess());
            bookingService.pollPendingPayments();
            assertTrue(payOs.cancelledLinks.containsKey(order.getBookingId()));
            assertEquals(BookingStatus.CANCELLED, bookingRepo.statuses.get(order.getBookingId()));
            assertEquals(0, bookingService.getWatchedAbandonedCount());
        }
    }

    @Test
    void p1_cancelAfterTransferShouldIssueTicketsInsteadOfCancelling() throws Exception {
        int port = startFullCoreServer();
        try (PushAwareTcpClient c = new PushAwareTcpClient("127.0.0.1", port)) {
            c.awaitWelcome();
            PaymentInitResponse order = holdAndInit(c, "paidcancel@example.com", "C3");
            payOs.markPaid(order.getBookingId(), order.getTotalAmount());

            Message cancel = c.request(MessageType.CANCEL_BOOKING, order.getBookingId());
            assertFalse(cancel.isSuccess());
            assertEquals(ErrorCode.BOOKING_INVALID_STATE, cancel.getErrorCode());
            assertEquals(order.getBookingId(), c.awaitBookingPush().getBookingId());
            assertEquals(BookingStatus.PAID, bookingRepo.statuses.get(order.getBookingId()));
        }
    }

    @Test
    void p2_unexpectedErrorForOneOrderShouldNotStopPollingOthers() throws Exception {
        int port = startFullCoreServer();
        try (PushAwareTcpClient c1 = new PushAwareTcpClient("127.0.0.1", port);
             PushAwareTcpClient c2 = new PushAwareTcpClient("127.0.0.1", port)) {
            c1.awaitWelcome();
            c2.awaitWelcome();
            PaymentInitResponse broken = holdAndInit(c1, "broken@example.com", "C4");
            PaymentInitResponse good = holdAndInit(c2, "good@example.com", "C5");
            payOs.explodeOnQuery.add(broken.getBookingId());
            payOs.markPaid(good.getBookingId(), good.getTotalAmount());

            bookingService.pollPendingPayments();
            assertEquals(good.getBookingId(), c2.awaitBookingPush().getBookingId());
        }
    }

    @Test
    void p3_overpaymentIssuesTicketsAndUnderpaymentKeepsWaiting() throws Exception {
        int port = startFullCoreServer();
        try (PushAwareTcpClient c1 = new PushAwareTcpClient("127.0.0.1", port);
             PushAwareTcpClient c2 = new PushAwareTcpClient("127.0.0.1", port)) {
            c1.awaitWelcome();
            c2.awaitWelcome();
            PaymentInitResponse under = holdAndInit(c1, "under@example.com", "C6");
            payOs.markPaid(under.getBookingId(), under.getTotalAmount().subtract(BigDecimal.valueOf(1000)));
            bookingService.pollPendingPayments();
            assertEquals(BookingStatus.PENDING_PAYMENT, bookingRepo.statuses.get(under.getBookingId()));
            assertFalse(c2.request(MessageType.HOLD_SEATS, new HoldSeatRequest("ST-01", List.of("C6"))).isSuccess(),
                    "Ghế của đơn trả thiếu vẫn phải được giữ");

            PaymentInitResponse over = holdAndInit(c2, "over@example.com", "C7");
            payOs.markPaid(over.getBookingId(), over.getTotalAmount().add(BigDecimal.valueOf(50000)));
            bookingService.pollPendingPayments();
            BookingResultResponse pushed = c2.awaitBookingPush();
            assertEquals(over.getBookingId(), pushed.getBookingId());
            assertEquals(BookingStatus.PAID, pushed.getStatus());
        }
    }

    @Test
    void p4_restartShouldRestorePendingOrdersAndKeepPolling() throws Exception {
        int port = startFullCoreServer();
        try (PushAwareTcpClient c = new PushAwareTcpClient("127.0.0.1", port)) {
            c.awaitWelcome();
            PaymentInitResponse order = holdAndInit(c, "restart@example.com", "C8");

            BookingService afterRestart = new BookingService(bookingRepo, ticketManager, registry,
                    Map.of(PaymentMethod.PAYOS, payOs), null);
            assertEquals(1, afterRestart.restorePendingBookings());

            payOs.markPaid(order.getBookingId(), order.getTotalAmount());
            afterRestart.pollPendingPayments();
            assertEquals(BookingStatus.PAID, bookingRepo.statuses.get(order.getBookingId()));
        }
    }

    @Test
    void p5_unexpectedErrorWhenCreatingLinkShouldMarkOrderFailed() throws Exception {
        int port = startFullCoreServer();
        try (PushAwareTcpClient c = new PushAwareTcpClient("127.0.0.1", port)) {
            c.awaitWelcome();
            assertTrue(c.request(MessageType.REGISTER,
                    new RegisterRequest("Khach", "fail@example.com", "0901000555", "secret123")).isSuccess());
            assertTrue(c.request(MessageType.HOLD_SEATS, new HoldSeatRequest("ST-01", List.of("C9"))).isSuccess());
            payOs.failCreate = new ArithmeticException("Rounding necessary");

            Message init = c.request(MessageType.INIT_PAYMENT,
                    new ConfirmBookingRequest("ST-01", List.of("C9"), null, PaymentMethod.PAYOS));
            assertFalse(init.isSuccess());
            assertEquals(ErrorCode.PAYMENT_FAILED, init.getErrorCode());
            assertTrue(bookingRepo.statuses.containsValue(BookingStatus.FAILED));
            assertFalse(bookingRepo.statuses.containsValue(BookingStatus.PENDING_PAYMENT));
        }
    }

    @Test
    void p6_legacyPaymentMethodsShouldBeReadableFromDatabase() {
        assertEquals(PaymentMethod.PAYOS, PaymentMethod.fromDatabase("PAYOS"));
        assertEquals(PaymentMethod.PAYOS, PaymentMethod.fromDatabase(" payos "));
        assertEquals(null, PaymentMethod.fromDatabase("MOCK"));
        assertEquals(null, PaymentMethod.fromDatabase("VNPAY"));
        assertEquals(null, PaymentMethod.fromDatabase(null));
    }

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

        @Override
        public boolean updatePasswordHash(String userId, String passwordHash) {
            for (Map.Entry<String, UserRecord> e : byEmail.entrySet()) {
                if (e.getValue().user().getId().equals(userId)) {
                    e.setValue(new UserRecord(e.getValue().user(), passwordHash));
                    return true;
                }
            }
            return false;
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
            for (int c = 1; c <= 9; c++) {
                String id = "C" + c;
                seats.put(id, new Seat(id, "ST-01", "C", 2, c - 1,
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
        final Map<String, BookingStatus> statuses = new ConcurrentHashMap<>();
        private final Map<String, PersistedBookingRecord> snapshots = new ConcurrentHashMap<>();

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
            statuses.put(bookingId, BookingStatus.PENDING_PAYMENT);
            snapshots.put(bookingId, new PersistedBookingRecord(bookingId, customer.getId(), showtimeId,
                    List.copyOf(seatIds), clientId, paymentMethod, BookingStatus.PENDING_PAYMENT, total, customer));
            return new PendingBookingRecord(bookingId, customer.getId(), total, expiresAt);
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
            statuses.put(bookingId, BookingStatus.PAID);
            return new BookingConfirmationResult(tickets, bookedSeats, total);
        }

        @Override
        public void updateBookingFailedOrCancelled(String bookingId, BookingStatus status, String rawResponse) {
            statuses.computeIfPresent(bookingId, (k, old) -> old == BookingStatus.PENDING_PAYMENT ? status : old);
        }

        @Override
        public void markBookingPaidExpired(String bookingId, String transactionCode, String rawResponse, Instant now) {
            statuses.computeIfPresent(bookingId, (k, old) -> old == BookingStatus.PAID ? old : BookingStatus.PAID_EXPIRED);
        }

        @Override
        public PersistedBookingRecord findBookingSnapshot(String bookingId) {
            PersistedBookingRecord r = snapshots.get(bookingId);
            if (r == null) {
                return null;
            }
            return new PersistedBookingRecord(r.bookingId(), r.userId(), r.showtimeId(), r.seatIds(),
                    r.heldByClientId(), r.paymentMethod(), statuses.get(bookingId), r.totalAmount(), r.customer());
        }

        @Override
        public List<String> findPendingBookingIds() {
            return statuses.entrySet().stream()
                    .filter(e -> e.getValue() == BookingStatus.PENDING_PAYMENT)
                    .map(Map.Entry::getKey).toList();
        }

        @Override
        public List<Ticket> findTicketsByBookingId(String bookingId) {
            return ticketsByBooking.getOrDefault(bookingId, List.of());
        }
    }
}
