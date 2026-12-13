package com.cinema.server;

import com.cinema.server.config.AppConfig;
import com.cinema.server.integration.payment.MockPaymentGateway;
import com.cinema.server.integration.payment.PaymentCallbackServer;
import com.cinema.server.integration.payment.PaymentGateway;
import com.cinema.server.network.ClientSessionRegistry;
import com.cinema.server.network.SocketServer;
import com.cinema.server.repository.BookingRepository;
import com.cinema.server.repository.MovieRepository;
import com.cinema.server.repository.SeatRepository;
import com.cinema.server.repository.ShowtimeRepository;
import com.cinema.server.service.BookingService;
import com.cinema.server.service.TicketManager;
import com.cinema.shared.enums.BookingStatus;
import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.enums.MessageType;
import com.cinema.shared.enums.PaymentMethod;
import com.cinema.shared.enums.SeatStatus;
import com.cinema.shared.enums.SeatType;
import com.cinema.shared.exception.CinemaException;
import com.cinema.shared.exception.InvalidBookingException;
import com.cinema.shared.model.Seat;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.Message;
import com.cinema.shared.protocol.dto.BookingResultResponse;
import com.cinema.shared.protocol.dto.ConfirmBookingRequest;
import com.cinema.shared.protocol.dto.PaymentInitResponse;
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
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Kiểm thử xác minh 4 lỗi mức Nghiêm trọng (NT-01 đến NT-04) đã được khắc phục.
 */
class CriticalSecurityFixesTest {

    @Test
    void nt01_shouldBlockMockPaymentWhenDisabledAndRejectMismatchedCallbackMethod() throws Exception {
        StubSeatRepo seatRepo = new StubSeatRepo();
        StubBookingRepo bookingRepo = new StubBookingRepo(seatRepo);
        ClientSessionRegistry registry = new ClientSessionRegistry();
        TicketManager ticketManager = new TicketManager(
                new MovieRepository(null), new ShowtimeRepository(null), seatRepo, registry, 300);

        PaymentGateway stubVnPay = new PaymentGateway() {
            @Override
            public PaymentMethod getSupportedMethod() {
                return PaymentMethod.VNPAY;
            }

            @Override
            public PaymentCreationResult createPayment(String bookingId, BigDecimal amount, String info, String ip) {
                return new PaymentCreationResult("https://sandbox.vnpay/pay", "qr", bookingId);
            }

            @Override
            public PaymentCallbackResult verifyCallback(Map<String, String> params) {
                return new PaymentCallbackResult(true, true, params.get("vnp_TxnRef"), "TX-1", "OK");
            }
        };

        // Chế độ không bật MOCK (payment.mode != MOCK)
        BookingService bookingService = new BookingService(
                bookingRepo, ticketManager, registry, Map.of(PaymentMethod.VNPAY, stubVnPay), null);

        ticketManager.holdSeats("ST-01", List.of("B1"), "CLI-1");
        User customer = new User("USR-1", "Nguyen A", "a@example.com", "0901234567");

        // Không cho phép chọn MOCK khi server tắt MOCK
        assertThrows(InvalidBookingException.class, () -> bookingService.initPayment(
                new ConfirmBookingRequest("ST-01", List.of("B1"), customer, PaymentMethod.MOCK), "CLI-1"));

        // Tạo đơn bằng VNPAY
        PaymentInitResponse vnPayInit = bookingService.initPayment(
                new ConfirmBookingRequest("ST-01", List.of("B1"), customer, PaymentMethod.VNPAY), "CLI-1");

        // Không cho phép dùng callback MOCK để chốt đơn VNPAY
        assertThrows(InvalidBookingException.class, () -> bookingService.handlePaymentCallback(
                PaymentMethod.MOCK,
                new PaymentGateway.PaymentCallbackResult(true, true, vnPayInit.getBookingId(), "FAKE", "Mock"),
                "raw"));

        assertEquals(SeatStatus.HOLDING, seatRepo.seat.getStatus());
        assertEquals(BookingStatus.PENDING_PAYMENT, bookingRepo.status);
    }

    @Test
    void nt02_invalidCallbackSignatureMustNotCancelOrderOrReleaseSeats() throws Exception {
        StubSeatRepo seatRepo = new StubSeatRepo();
        StubBookingRepo bookingRepo = new StubBookingRepo(seatRepo);
        ClientSessionRegistry registry = new ClientSessionRegistry();
        TicketManager ticketManager = new TicketManager(
                new MovieRepository(null), new ShowtimeRepository(null), seatRepo, registry, 300);

        PaymentGateway stubVnPay = new PaymentGateway() {
            @Override
            public PaymentMethod getSupportedMethod() {
                return PaymentMethod.VNPAY;
            }

            @Override
            public PaymentCreationResult createPayment(String bookingId, BigDecimal amount, String info, String ip) {
                return new PaymentCreationResult("https://sandbox.vnpay/pay", "qr", bookingId);
            }

            @Override
            public PaymentCallbackResult verifyCallback(Map<String, String> params) {
                return new PaymentCallbackResult(false, false, params.get("vnp_TxnRef"), null, "Bad sig");
            }
        };

        BookingService bookingService = new BookingService(
                bookingRepo, ticketManager, registry, Map.of(PaymentMethod.VNPAY, stubVnPay), null);

        ticketManager.holdSeats("ST-01", List.of("B1"), "CLI-OWNER");
        User customer = new User("USR-1", "Owner", "owner@example.com", "0901234567");
        PaymentInitResponse init = bookingService.initPayment(
                new ConfirmBookingRequest("ST-01", List.of("B1"), customer, PaymentMethod.VNPAY), "CLI-OWNER");

        // Kẻ tấn công gửi callback sai chữ ký
        CinemaException ex = assertThrows(CinemaException.class, () -> bookingService.handlePaymentCallback(
                PaymentMethod.VNPAY,
                new PaymentGateway.PaymentCallbackResult(false, false, init.getBookingId(), null, "Sai chữ ký"),
                "forged"));
        assertEquals(ErrorCode.PAYMENT_FAILED, ex.getErrorCode());

        // Ghế và đơn của chủ sở hữu vẫn phải được giữ nguyên
        assertEquals(SeatStatus.HOLDING, seatRepo.seat.getStatus());
        assertEquals("CLI-OWNER", seatRepo.seat.getHeldByClientId());
        assertEquals(BookingStatus.PENDING_PAYMENT, bookingRepo.status);

        // Đơn vẫn có thể check status bình thường bởi chủ sở hữu
        BookingResultResponse status = bookingService.checkPaymentStatus(init.getBookingId(), "CLI-OWNER");
        assertEquals(BookingStatus.PENDING_PAYMENT, status.getStatus());
    }

    @Test
    void nt03_socketServerShouldRejectUntrustedDeserializationGadgetAndStayHealthy() throws Exception {
        StubSeatRepo seatRepo = new StubSeatRepo();
        ClientSessionRegistry registry = new ClientSessionRegistry();
        TicketManager ticketManager = new TicketManager(
                new MovieRepository(null), new ShowtimeRepository(null), seatRepo, registry, 300);

        try (SocketServer server = new SocketServer("127.0.0.1", 0, ticketManager, registry, null)) {
            server.start();
            int port = server.getActualPort();

            // Client độc hại gửi PriorityQueue qua ObjectOutputStream
            try (Socket malicious = new Socket("127.0.0.1", port)) {
                ObjectOutputStream oos = new ObjectOutputStream(malicious.getOutputStream());
                oos.flush();
                ObjectInputStream ois = new ObjectInputStream(malicious.getInputStream());
                ois.readObject(); // Đọc WELCOME

                PriorityQueue<String> untrustedObj = new PriorityQueue<>();
                untrustedObj.add("boom");
                oos.writeObject(untrustedObj);
                oos.flush();
            }

            // Server vẫn sống và phục vụ Client hợp lệ bình thường
            try (Socket legitimate = new Socket("127.0.0.1", port)) {
                ObjectOutputStream oos = new ObjectOutputStream(legitimate.getOutputStream());
                oos.flush();
                ObjectInputStream ois = new ObjectInputStream(legitimate.getInputStream());
                ois.readObject(); // WELCOME

                Message ping = Message.request(MessageType.PING, "LEGIT", null);
                oos.writeObject(ping);
                oos.flush();
                Message pong = (Message) ois.readObject();
                assertTrue(pong.isSuccess());
                assertEquals(MessageType.PONG, pong.getType());
            }
        }
    }

    @Test
    void nt04_paymentCallbackServerShouldEscapeHtmlAndHideMockWhenDisabled() throws Exception {
        AppConfig config = new AppConfig();
        PaymentGateway stubMoMo = new PaymentGateway() {
            @Override
            public PaymentMethod getSupportedMethod() {
                return PaymentMethod.MOMO;
            }

            @Override
            public PaymentCreationResult createPayment(String bookingId, BigDecimal amount, String info, String ip) {
                return new PaymentCreationResult("", "", bookingId);
            }

            @Override
            public PaymentCallbackResult verifyCallback(Map<String, String> params) {
                return new PaymentCallbackResult(true, false, params.get("orderId"), null, params.get("message"));
            }
        };

        // Không đăng ký MOCK gateway
        try (PaymentCallbackServer callbackServer = new PaymentCallbackServer(
                0,
                Map.of(PaymentMethod.MOMO, stubMoMo),
                (method, result, raw) -> {
                    throw new IllegalStateException("Secret SQL table \"Users\" error");
                })) {
            callbackServer.start();
            int port = callbackServer.getActualPort();
            HttpClient http = HttpClient.newHttpClient();

            // 1. Endpoint /api/payment/mock-confirm không tồn tại khi MOCK tắt (trả 404 từ HttpServer)
            HttpResponse<String> mockRes = http.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/payment/mock-confirm?bookingId=BK-1"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(404, mockRes.statusCode());

            // 2. HTML error không lộ exception nội bộ & có security headers
            HttpResponse<String> htmlErrRes = http.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port
                            + "/api/payment/momo-return?orderId=BK-1&message=%3Cscript%3Ealert(1)%3C/script%3E"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(400, htmlErrRes.statusCode());
            assertFalse(htmlErrRes.body().contains("<script>"));
            assertFalse(htmlErrRes.body().contains("Secret SQL table"));
            assertEquals("nosniff", htmlErrRes.headers().firstValue("X-Content-Type-Options").orElse(""));

            // 3. MoMo IPN trả JSON hợp lệ do Gson tạo, không vỡ bởi dấu ngoặc kép trong exception
            HttpResponse<String> ipnRes = http.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/payment/momo-ipn"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"orderId\":\"BK-1\",\"message\":\"err\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(500, ipnRes.statusCode());
            JsonObject parsed = JsonParser.parseString(ipnRes.body()).getAsJsonObject();
            assertTrue(parsed.has("message"));
            assertFalse(parsed.get("message").getAsString().contains("Secret SQL table"));
        }

        // 4. Kiểm tra HTML thành công cũng escape XSS trong message/orderId
        try (PaymentCallbackServer xssServer = new PaymentCallbackServer(
                0,
                Map.of(PaymentMethod.MOCK, new MockPaymentGateway(config) {
                    @Override
                    public PaymentCallbackResult verifyCallback(Map<String, String> params) {
                        return new PaymentCallbackResult(true, true, params.get("bookingId"), "TX", "<script>alert(1)</script>");
                    }
                }),
                (method, result, raw) -> {})) {
            xssServer.start();
            int port = xssServer.getActualPort();
            HttpClient http = HttpClient.newHttpClient();
            HttpResponse<String> okRes = http.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port
                            + "/api/payment/mock-confirm?bookingId=%3Cimg%20src=x%20onerror=alert(1)%3E"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, okRes.statusCode());
            assertFalse(okRes.body().contains("<script>"));
            assertFalse(okRes.body().contains("<img src=x"));
            assertTrue(okRes.body().contains("&lt;script&gt;alert(1)&lt;/script&gt;"));
        }
    }

    private static final class StubSeatRepo extends SeatRepository {
        final Seat seat = new Seat("B1", "ST-01", "B", 1, 0,
                SeatType.STANDARD, BigDecimal.valueOf(90000), SeatStatus.AVAILABLE, null, null);

        StubSeatRepo() {
            super(null);
        }

        @Override
        public List<Seat> findByShowtimeId(String showtimeId) {
            return List.of(new Seat(seat));
        }

        @Override
        public List<Seat> holdSeatsAtomically(String showtimeId, List<String> seatIds, String clientId, Instant expiresAt) {
            seat.setStatus(SeatStatus.HOLDING);
            seat.setHeldByClientId(clientId);
            seat.setHoldExpiresAt(expiresAt);
            return List.of(new Seat(seat));
        }

        @Override
        public List<Seat> releaseSeats(String showtimeId, List<String> seatIds, String clientId) {
            seat.setStatus(SeatStatus.AVAILABLE);
            seat.setHeldByClientId(null);
            seat.setHoldExpiresAt(null);
            return List.of(new Seat(seat));
        }
    }

    private static final class StubBookingRepo extends BookingRepository {
        BookingStatus status = BookingStatus.PENDING_PAYMENT;
        private final StubSeatRepo seatRepo;

        StubBookingRepo(StubSeatRepo seatRepo) {
            super(null, seatRepo);
            this.seatRepo = seatRepo;
        }

        @Override
        public PendingBookingRecord createPendingBooking(String showtimeId, List<String> seatIds, String clientId,
                                                         User customer, PaymentMethod paymentMethod, Instant now) {
            status = BookingStatus.PENDING_PAYMENT;
            return new PendingBookingRecord("BK-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(),
                    seatRepo.seat.getPrice(), seatRepo.seat.getHoldExpiresAt());
        }

        @Override
        public void updateBookingFailedOrCancelled(String bookingId, BookingStatus status, String rawResponse) {
            this.status = status;
        }
    }
}
