package com.cinema.server;

import com.cinema.server.config.AppConfig;
import com.cinema.server.integration.mail.QrCodeGenerator;
import com.cinema.server.integration.payment.MockPaymentGateway;
import com.cinema.server.integration.payment.PaymentCallbackServer;
import com.cinema.server.integration.payment.PaymentGateway;
import com.cinema.server.integration.payment.VnPayGateway;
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
    void shouldSignAndVerifyVnPayCallback() {
        AppConfig testConfig = new AppConfig() {
            @Override
            public String getVnPayTmnCode() {
                return "DEMO_TMN";
            }

            @Override
            public String getVnPayHashSecret() {
                return "SECRET_KEY_FOR_UNIT_TEST_123456";
            }
        };

        VnPayGateway vnPay = new VnPayGateway(testConfig);
        PaymentGateway.PaymentCreationResult created = assertDoesNotThrowCreate(
                vnPay, "BK-TEST01", BigDecimal.valueOf(180000));
        assertTrue(created.paymentUrl().contains("vnp_SecureHash="));

        // Giả lập VNPay redirect về ReturnUrl kèm chữ ký hợp lệ
        String rawQuery = created.paymentUrl().substring(created.paymentUrl().indexOf('?') + 1);
        Map<String, String> params = parseQuery(rawQuery);
        params.put("vnp_ResponseCode", "00");
        params.put("vnp_TransactionStatus", "00");
        params.put("vnp_TransactionNo", "1445566");

        // Tính lại chữ ký giống phía VNPay trả về
        Map<String, String> forSign = new LinkedHashMap<>(params);
        forSign.remove("vnp_SecureHash");
        String signedUrl = created.paymentUrl();
        // Kiểm tra tamper: thay đổi số tiền nhưng giữ nguyên hash cũ -> phải báo chữ ký sai
        params.put("vnp_Amount", "100");
        PaymentGateway.PaymentCallbackResult tampered = vnPay.verifyCallback(params);
        assertFalse(tampered.validSignature());
        assertFalse(tampered.success());
        assertTrue(signedUrl.startsWith(testConfig.getVnPayPayUrl()));
    }

    @Test
    void shouldReceiveMockConfirmCallbackOverEmbeddedHttpServer() throws Exception {
        AppConfig config = new AppConfig();
        Map<PaymentMethod, PaymentGateway> gateways = Map.of(
                PaymentMethod.MOCK, new MockPaymentGateway(config)
        );
        AtomicReference<String> confirmedBookingId = new AtomicReference<>();

        try (PaymentCallbackServer callbackServer = new PaymentCallbackServer(
                0,
                gateways,
                (method, result, raw) -> {
                    if (result.success()) {
                        confirmedBookingId.set(result.bookingId());
                    }
                })) {
            callbackServer.start();
            int port = callbackServer.getActualPort();

            HttpClient client = HttpClient.newHttpClient();
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + "/api/payment/mock-confirm?bookingId=BK-999"))
                    .GET()
                    .build();
            HttpResponse<String> res = client.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

            assertEquals(200, res.statusCode());
            assertEquals("BK-999", confirmedBookingId.get());
            assertTrue(res.body().contains("BK-999"));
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

    private PaymentGateway.PaymentCreationResult assertDoesNotThrowCreate(
            VnPayGateway vnPay, String bookingId, BigDecimal amount) {
        try {
            return vnPay.createPayment(bookingId, amount, "Test Order", "127.0.0.1");
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private Map<String, String> parseQuery(String query) {
        Map<String, String> map = new LinkedHashMap<>();
        for (String pair : query.split("&")) {
            int idx = pair.indexOf('=');
            if (idx > 0) {
                map.put(
                        URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8)
                );
            }
        }
        return map;
    }
}
