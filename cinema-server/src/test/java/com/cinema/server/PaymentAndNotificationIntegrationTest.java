package com.cinema.server;

import com.cinema.server.config.AppConfig;
import com.cinema.server.integration.mail.QrCodeGenerator;
import com.cinema.server.integration.payment.PaymentGateway;
import com.cinema.server.integration.payment.PayOsGateway;
import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.exception.CinemaException;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import com.cinema.server.integration.sms.SmsService;
import com.cinema.server.service.NotificationDispatcher;
import com.cinema.shared.enums.BookingStatus;
import com.cinema.shared.enums.PaymentMethod;
import com.cinema.shared.enums.SeatType;
import com.cinema.shared.model.Ticket;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.dto.BookingResultResponse;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaymentAndNotificationIntegrationTest {

    @Test
    void shouldGenerateValidPngQrCode() {
        byte[] png = QrCodeGenerator.generatePng("CINEMA|TK-001|BK-001|ST-01|B5", 200, 200);
        assertTrue(png.length > 100);
        // PNG magic header: 89 50 4E 47
        assertEquals((byte) 0x89, png[0]);
        assertEquals((byte) 0x50, png[1]);
        assertEquals((byte) 0x4E, png[2]);
        assertEquals((byte) 0x47, png[3]);
    }

    @Test
    void shouldConvertBookingIdToPayOsOrderCodeAndBack() throws Exception {
        assertEquals(254200972L, PayOsGateway.toOrderCode("BK-0F26CC8C"));
        assertEquals("BK-0F26CC8C", PayOsGateway.toBookingId(254200972L));
        assertEquals("BK-FFFFFFFF", PayOsGateway.toBookingId(PayOsGateway.toOrderCode("BK-FFFFFFFF")));
        assertThrows(CinemaException.class, () -> PayOsGateway.toOrderCode("BK-SLOW"));
    }

    /** Dựng HTTP server giả đóng vai payOS để kiểm tra: header xác thực, chữ ký HMAC-SHA256 của yêu cầu tạo link, cách đọc trạng thái (chờ / đã trả đủ / đã hủy) và xử lý mã lỗi. */
    @Test
    void shouldTalkToPayOsApiWithSignedRequestsAndReadPaymentStatus() throws Exception {
        String checksumKey = "CHECKSUM_FOR_TEST";
        AtomicReference<JsonObject> createdBody = new AtomicReference<>();
        AtomicReference<String> clientIdHeader = new AtomicReference<>();
        AtomicReference<String> statusJson = new AtomicReference<>(
                "{\"code\":\"00\",\"desc\":\"success\",\"data\":{\"status\":\"PENDING\",\"amount\":180000,\"amountPaid\":0}}");

        HttpServer fakePayOs = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        fakePayOs.createContext("/v2/payment-requests", ex -> {
            clientIdHeader.set(ex.getRequestHeaders().getFirst("x-client-id"));
            String response;
            if ("POST".equals(ex.getRequestMethod()) && ex.getRequestURI().getPath().equals("/v2/payment-requests")) {
                createdBody.set(JsonParser.parseString(
                        new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject());
                response = "{\"code\":\"00\",\"desc\":\"success\",\"data\":{\"checkoutUrl\":\"https://pay.payos.vn/web/abc\","
                        + "\"qrCode\":\"00020101021238570010A000000727\",\"paymentLinkId\":\"abc\",\"status\":\"PENDING\"}}";
            } else if (ex.getRequestURI().getPath().endsWith("/999")) {
                response = "{\"code\":\"101\",\"desc\":\"Không tìm thấy đơn\",\"data\":null}";
            } else {
                response = statusJson.get();
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        fakePayOs.start();
        try {
            String base = "http://127.0.0.1:" + fakePayOs.getAddress().getPort();
            PayOsGateway gateway = new PayOsGateway(new PayOsGateway.Settings(
                    "CLIENT-1", "API-1", checksumKey, base, "http://localhost:8080/r", "http://localhost:8080/c", 300));

            // 1. Tạo link: trả về checkoutUrl + chuỗi VietQR
            PaymentGateway.PaymentCreationResult created =
                    gateway.createPayment("BK-0F26CC8C", BigDecimal.valueOf(180000), null, "127.0.0.1");
            assertEquals("https://pay.payos.vn/web/abc", created.paymentUrl());
            assertEquals("00020101021238570010A000000727", created.qrData());
            assertEquals("CLIENT-1", clientIdHeader.get());

            // Chữ ký phải đúng công thức của payOS (5 trường theo thứ tự chữ cái)
            JsonObject body = createdBody.get();
            assertEquals(254200972L, body.get("orderCode").getAsLong());
            assertEquals("0F26CC8C", body.get("description").getAsString());
            String expectedSig = hmacHex(checksumKey, "amount=180000&cancelUrl=http://localhost:8080/c"
                    + "&description=0F26CC8C&orderCode=254200972&returnUrl=http://localhost:8080/r");
            assertEquals(expectedSig, body.get("signature").getAsString());

            // 2. Đang chờ -> rỗng
            assertTrue(gateway.queryPayment("BK-0F26CC8C").isEmpty());

            // 3. Đã trả đủ tiền -> success, kèm số tiền để đối chiếu
            statusJson.set("{\"code\":\"00\",\"desc\":\"success\",\"data\":{\"status\":\"PAID\",\"amount\":180000,\"amountPaid\":180000}}");
            PaymentGateway.PaymentCallbackResult paid = gateway.queryPayment("BK-0F26CC8C").orElseThrow();
            assertTrue(paid.validSignature());
            assertTrue(paid.success());
            assertEquals(0, BigDecimal.valueOf(180000).compareTo(paid.paidAmount()));

            statusJson.set("{\"code\":\"00\",\"desc\":\"success\",\"data\":{\"status\":\"PENDING\",\"amount\":180000,\"amountPaid\":null}}");
            assertTrue(gateway.queryPayment("BK-0F26CC8C").isEmpty());
            statusJson.set("{\"code\":\"00\",\"desc\":\"success\",\"data\":{\"status\":\"PENDING\"}}");
            assertTrue(gateway.queryPayment("BK-0F26CC8C").isEmpty());

            CinemaException fraction = assertThrows(CinemaException.class,
                    () -> gateway.createPayment("BK-0F26CC8C", new BigDecimal("2500.50"), null, null));
            assertEquals(ErrorCode.PAYMENT_FAILED, fraction.getErrorCode());

            // 4. Khách hủy trên trang payOS -> thất bại ngay (linkExpired=false); link hết hạn -> linkExpired=true
            statusJson.set("{\"code\":\"00\",\"desc\":\"success\",\"data\":{\"status\":\"CANCELLED\",\"amount\":180000,\"amountPaid\":0}}");
            PaymentGateway.PaymentCallbackResult cancelled = gateway.queryPayment("BK-0F26CC8C").orElseThrow();
            assertFalse(cancelled.success());
            assertFalse(cancelled.linkExpired());

            statusJson.set("{\"code\":\"00\",\"desc\":\"success\",\"data\":{\"status\":\"EXPIRED\",\"amount\":180000,\"amountPaid\":0}}");
            PaymentGateway.PaymentCallbackResult expired = gateway.queryPayment("BK-0F26CC8C").orElseThrow();
            assertFalse(expired.success());
            assertTrue(expired.linkExpired());

            // 5. payOS trả mã lỗi -> CinemaException PAYMENT_FAILED
            CinemaException err = assertThrows(CinemaException.class,
                    () -> gateway.queryPayment(PayOsGateway.toBookingId(999)));
            assertEquals(ErrorCode.PAYMENT_FAILED, err.getErrorCode());

            // 6. Chưa cấu hình khóa -> báo lỗi rõ ràng, không gọi mạng
            PayOsGateway notConfigured = new PayOsGateway(new PayOsGateway.Settings("", "", "", base, "r", "c", 300));
            assertThrows(CinemaException.class,
                    () -> notConfigured.createPayment("BK-0F26CC8C", BigDecimal.TEN, null, null));
        } finally {
            fakePayOs.stop(0);
        }
    }

    @Test
    void shouldVerifyPayOsWebhookSignatureWithSortedDataFields() {
        String key = "WEBHOOK_KEY";
        PayOsGateway gateway = new PayOsGateway(new PayOsGateway.Settings(
                "c", "a", key, "http://127.0.0.1:1", "r", "c", 300));
        Map<String, String> data = new LinkedHashMap<>();
        data.put("orderCode", "254200972");
        data.put("amount", "90000");
        data.put("description", "0F26CC8C");
        data.put("reference", "FT123");
        data.put("code", "00");
        data.put("desc", "Thành công");
        data.put("counterAccountName", null);
        String sign = hmacHex(key, "amount=90000&code=00&counterAccountName=&desc=Thành công"
                + "&description=0F26CC8C&orderCode=254200972&reference=FT123");
        data.put("signature", sign);

        PaymentGateway.PaymentCallbackResult ok = gateway.verifyCallback(data);
        assertTrue(ok.validSignature());
        assertTrue(ok.success());
        assertEquals("BK-0F26CC8C", ok.bookingId());

        data.put("amount", "1000"); // sửa số tiền -> chữ ký không còn khớp
        assertFalse(gateway.verifyCallback(data).validSignature());
    }

    private static String hmacHex(String key, String data) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return java.util.HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void shouldDispatchNotificationsAsynchronously() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        SmsService stubSms = new SmsService() {
            @Override
            public boolean isConfigured() {
                return true;
            }

            @Override
            public void sendBookingConfirmation(User customer, BookingResultResponse booking) {
                latch.countDown();
            }
        };

        try (NotificationDispatcher dispatcher = new NotificationDispatcher(null, stubSms)) {
            User customer = new User("USR-1", "Test", "test@example.com", "0901234567");
            Ticket ticket = new Ticket("TK-1", "BK-1", "ST-1", "Dune 2", "Room 1",
                    LocalDateTime.now().plusHours(1), "B5", SeatType.VIP,
                    BigDecimal.valueOf(112500), "CINEMA|TK-1", Instant.now());
            BookingResultResponse result = new BookingResultResponse(
                    "BK-1", BookingStatus.PAID, List.of(ticket), BigDecimal.valueOf(112500), "OK");

            dispatcher.dispatchBookingConfirmation(customer, result);
            assertTrue(latch.await(3, TimeUnit.SECONDS));
        }
    }

}
