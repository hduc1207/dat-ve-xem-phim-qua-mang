package com.cinema.server;

import com.cinema.server.config.AppConfig;
import com.cinema.server.integration.payment.PayOsGateway;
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
    void nt01_shouldRejectPaymentWhenGatewayNotConfigured() throws Exception {
        StubSeatRepo seatRepo = new StubSeatRepo();
        StubBookingRepo bookingRepo = new StubBookingRepo(seatRepo);
        ClientSessionRegistry registry = new ClientSessionRegistry();
        TicketManager ticketManager = new TicketManager(
                new MovieRepository(null), new ShowtimeRepository(null), seatRepo, registry, 300);

        // Server chưa cấu hình cổng thanh toán nào (thiếu khóa payOS trong .env)
        BookingService bookingService = new BookingService(bookingRepo, ticketManager, registry, Map.of(), null);

        ticketManager.holdSeats("ST-01", List.of("B1"), "CLI-1");
        User customer = new User("USR-1", "Nguyen A", "a@example.com", "0901234567");

        assertThrows(InvalidBookingException.class, () -> bookingService.initPayment(
                new ConfirmBookingRequest("ST-01", List.of("B1"), customer, PaymentMethod.PAYOS), "CLI-1"));

        // Ghế vẫn đang được giữ cho khách (chưa bị nhả)
        assertEquals(SeatStatus.HOLDING, seatRepo.seat.getStatus());
    }

    @Test
    void nt02_invalidCallbackSignatureMustNotCancelOrderOrReleaseSeats() throws Exception {
        StubSeatRepo seatRepo = new StubSeatRepo();
        StubBookingRepo bookingRepo = new StubBookingRepo(seatRepo);
        ClientSessionRegistry registry = new ClientSessionRegistry();
        TicketManager ticketManager = new TicketManager(
                new MovieRepository(null), new ShowtimeRepository(null), seatRepo, registry, 300);

        BookingService bookingService = new BookingService(
                bookingRepo, ticketManager, registry, Map.of(PaymentMethod.PAYOS, new FakePayOsGateway()), null);

        ticketManager.holdSeats("ST-01", List.of("B1"), "CLI-OWNER");
        User customer = new User("USR-1", "Owner", "owner@example.com", "0901234567");
        PaymentInitResponse init = bookingService.initPayment(
                new ConfirmBookingRequest("ST-01", List.of("B1"), customer, PaymentMethod.PAYOS), "CLI-OWNER");

        // Kẻ tấn công gửi callback sai chữ ký
        CinemaException ex = assertThrows(CinemaException.class, () -> bookingService.handlePaymentCallback(
                PaymentMethod.PAYOS,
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
    void nt04_paymentCallbackServerShouldEscapeHtmlAndVerifyPayOsWebhookSignature() throws Exception {
        String checksumKey = "test-checksum-key";
        PayOsGateway payOs = new PayOsGateway(new PayOsGateway.Settings(
                "cid", "key", checksumKey, "http://127.0.0.1:1", "http://r", "http://c", 300));
        List<String> processed = new java.util.concurrent.CopyOnWriteArrayList<>();

        try (PaymentCallbackServer callbackServer = new PaymentCallbackServer(
                0,
                Map.of(PaymentMethod.PAYOS, payOs),
                (method, result, raw) -> {
                    processed.add(result.bookingId());
                    throw new IllegalStateException("Secret SQL table \"Users\" error");
                })) {
            callbackServer.start();
            int port = callbackServer.getActualPort();
            HttpClient http = HttpClient.newHttpClient();

            // 1. Các endpoint cũ (mock/VNPay/MoMo) không còn tồn tại
            HttpResponse<String> mockRes = http.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/payment/mock-confirm?bookingId=BK-1"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(404, mockRes.statusCode());

            // 2. Trang quay về escape XSS và có security headers
            HttpResponse<String> returnRes = http.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port
                            + "/api/payment/payos-return?orderCode=%3Cscript%3Ealert(1)%3C/script%3E&cancel=false"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, returnRes.statusCode());
            assertFalse(returnRes.body().contains("<script>"));
            assertTrue(returnRes.body().contains("&lt;script&gt;"));
            assertEquals("nosniff", returnRes.headers().firstValue("X-Content-Type-Options").orElse(""));

            // 3. Webhook sai chữ ký -> 400, không xử lý đơn
            String forged = "{\"code\":\"00\",\"desc\":\"success\",\"success\":true,"
                    + "\"data\":{\"orderCode\":254200972,\"amount\":90000,\"code\":\"00\",\"desc\":\"ok\",\"reference\":\"R1\"},"
                    + "\"signature\":\"deadbeef\"}";
            HttpResponse<String> forgedRes = postJson(http, port, forged);
            assertEquals(400, forgedRes.statusCode());
            assertTrue(processed.isEmpty());

            // 4. Webhook đúng chữ ký -> được xử lý; lỗi nội bộ không lộ ra ngoài, vẫn trả 200 cho payOS
            String signData = "amount=90000&code=00&desc=ok&orderCode=254200972&reference=R1";
            String signature = hmacHex(checksumKey, signData);
            String valid = forged.replace("deadbeef", signature);
            HttpResponse<String> validRes = postJson(http, port, valid);
            assertEquals(200, validRes.statusCode());
            assertFalse(validRes.body().contains("Secret SQL table"));
            assertEquals(List.of("BK-0F26CC8C"), processed);
        }
    }

    private static HttpResponse<String> postJson(HttpClient http, int port, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/payment/payos-webhook"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static String hmacHex(String key, String data) throws Exception {
        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return java.util.HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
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
