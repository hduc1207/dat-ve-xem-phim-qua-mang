package com.cinema.server.integration.payment;

import com.cinema.server.config.AppConfig;
import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.enums.PaymentMethod;
import com.cinema.shared.exception.CinemaException;
import com.cinema.shared.exception.InvalidBookingException;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Cổng thanh toán payOS (https://payos.vn) — chuyển khoản ngân hàng qua mã
 * VietQR.
 */
public class PayOsGateway implements PaymentGateway {

    private static final Logger log = LoggerFactory.getLogger(PayOsGateway.class);
    private static final Pattern BOOKING_ID = Pattern.compile("BK-[0-9A-F]{8}");
    private static final String SUCCESS_CODE = "00";

    /**
     * Cấu hình payOS. {@code baseUrl} cho phép test trỏ tới server giả lập trên
     * máy.
     */
    public record Settings(String clientId, String apiKey, String checksumKey, String baseUrl,
            String returnUrl, String cancelUrl, long linkTtlSeconds) {
        boolean isConfigured() {
            return !clientId.isBlank() && !apiKey.isBlank() && !checksumKey.isBlank();
        }
    }

    private final Settings settings;
    private final HttpClient httpClient;

    public PayOsGateway(AppConfig config) {
        this(new Settings(config.getPayOsClientId(), config.getPayOsApiKey(), config.getPayOsChecksumKey(),
                config.getPayOsBaseUrl(), config.getPayOsReturnUrl(), config.getPayOsCancelUrl(),
                config.getPaymentLinkTtlSeconds()));
    }

    public PayOsGateway(Settings settings) {
        this.settings = settings;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    public boolean isConfigured() {
        return settings.isConfigured();
    }

    @Override
    public PaymentMethod getSupportedMethod() {
        return PaymentMethod.PAYOS;
    }

    @Override
    public PaymentCreationResult createPayment(String bookingId, BigDecimal amount,
            String orderInfo, String clientIp) throws CinemaException {
        return createPayment(bookingId, amount, orderInfo, clientIp,
                Instant.now().plusSeconds(settings.linkTtlSeconds()));
    }

    @Override
    public PaymentCreationResult createPayment(String bookingId, BigDecimal amount, String orderInfo,
            String clientIp, Instant linkExpiresAt) throws CinemaException {
        ensureConfigured();
        Instant expiresAt = linkExpiresAt != null ? linkExpiresAt
                : Instant.now().plusSeconds(settings.linkTtlSeconds());
        long orderCode = toOrderCode(bookingId);
        long amountVnd;
        try {
            amountVnd = amount.longValueExact();
        } catch (ArithmeticException e) {
            throw new InvalidBookingException(ErrorCode.PAYMENT_FAILED,
                    "Số tiền " + amount.toPlainString() + " có phần lẻ, payOS chỉ nhận số tiền nguyên (VND)");
        }
        // Ngân hàng không liên kết qua payOS chỉ cho nội dung chuyển khoản tối đa 9 ký
        // tự
        String description = bookingId.substring(3); // 8 ký tự hex, ví dụ "0F26CC8C"

        // Chữ ký: 5 trường xếp theo thứ tự chữ cái, dạng key=value nối bằng '&' (theo
        // tài liệu payOS)
        String signData = "amount=" + amountVnd
                + "&cancelUrl=" + settings.cancelUrl()
                + "&description=" + description
                + "&orderCode=" + orderCode
                + "&returnUrl=" + settings.returnUrl();

        JsonObject body = new JsonObject();
        body.addProperty("orderCode", orderCode);
        body.addProperty("amount", amountVnd);
        body.addProperty("description", description);
        body.addProperty("returnUrl", settings.returnUrl());
        body.addProperty("cancelUrl", settings.cancelUrl());
        body.addProperty("expiredAt", expiresAt.getEpochSecond());
        body.addProperty("signature", hmacSha256(settings.checksumKey(), signData));

        JsonObject data = send("POST", "/v2/payment-requests", body.toString(), "tạo link thanh toán");
        String checkoutUrl = getString(data, "checkoutUrl");
        String qrCode = getString(data, "qrCode");
        log.info("payOS: đã tạo link cho đơn {} (orderCode={})", bookingId, orderCode);
        return new PaymentCreationResult(checkoutUrl, qrCode.isBlank() ? checkoutUrl : qrCode,
                getString(data, "paymentLinkId"));
    }

    /** Hỏi payOS trạng thái đơn. */
    @Override
    public Optional<PaymentCallbackResult> queryPayment(String bookingId) throws CinemaException {
        ensureConfigured();
        long orderCode = toOrderCode(bookingId);
        JsonObject data = send("GET", "/v2/payment-requests/" + orderCode, null, "tra trạng thái");

        String status = getString(data, "status");
        long amount = getLong(data, "amount");
        long amountPaid = getLong(data, "amountPaid");

        // Dữ liệu lấy trực tiếp từ payOS qua HTTPS bằng API key của ta -> tin cậy
        // (validSignature = true).
        if (amount > 0 && amountPaid >= amount) {
            return Optional.of(new PaymentCallbackResult(true, true, bookingId,
                    "PAYOS-" + orderCode, BigDecimal.valueOf(amountPaid), "Đã nhận chuyển khoản qua payOS"));
        }
        if ("CANCELLED".equalsIgnoreCase(status)) {
            return Optional.of(new PaymentCallbackResult(true, false, false, bookingId,
                    "PAYOS-" + orderCode, null, "Link thanh toán payOS đã CANCELLED"));
        }
        if ("EXPIRED".equalsIgnoreCase(status)) {
            return Optional.of(new PaymentCallbackResult(true, false, true, bookingId,
                    "PAYOS-" + orderCode, null, "Link thanh toán payOS đã EXPIRED"));
        }
        return Optional.empty(); // PENDING / PROCESSING: chờ tiếp
    }

    @Override
    public void cancelPayment(String bookingId, String reason) {
        if (!settings.isConfigured()) {
            return;
        }
        try {
            JsonObject body = new JsonObject();
            body.addProperty("cancellationReason", reason);
            send("POST", "/v2/payment-requests/" + toOrderCode(bookingId) + "/cancel", body.toString(), "hủy link");
        } catch (CinemaException e) {
            log.warn("payOS: không hủy được link của đơn {}: {}", bookingId, e.getMessage());
        }
    }

    /** Kiểm tra webhook. */
    @Override
    public PaymentCallbackResult verifyCallback(Map<String, String> params) {
        String received = params.getOrDefault("signature", "");
        String expected = hmacSha256(settings.checksumKey(), buildWebhookSignData(params));
        boolean valid = !received.isBlank() && expected.equalsIgnoreCase(received);

        String bookingId = null;
        try {
            bookingId = toBookingId(Long.parseLong(params.getOrDefault("orderCode", "")));
        } catch (NumberFormatException ignored) {
            // để bookingId = null -> nơi xử lý sẽ từ chối
        }
        boolean success = SUCCESS_CODE.equals(params.get("code"));
        BigDecimal paid = parseAmount(params.get("amount"));
        return new PaymentCallbackResult(valid, success, bookingId, params.get("reference"), paid,
                valid ? params.getOrDefault("desc", "") : "Sai chữ ký webhook payOS");
    }

    /**
     * Chuỗi ký của webhook: các trường của data xếp theo chữ cái,
     * null/"null"/"undefined" -> rỗng.
     */
    static String buildWebhookSignData(Map<String, String> params) {
        Map<String, String> sorted = new TreeMap<>(params);
        sorted.remove("signature");
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : sorted.entrySet()) {
            String v = e.getValue();
            if (v == null || "null".equals(v) || "undefined".equals(v)) {
                v = "";
            }
            if (!sb.isEmpty()) {
                sb.append('&');
            }
            sb.append(e.getKey()).append('=').append(v);
        }
        return sb.toString();
    }

    /** "BK-0F26CC8C" -> 254200972 (đọc 8 ký tự hex như số hệ 16). */
    public static long toOrderCode(String bookingId) throws InvalidBookingException {
        if (bookingId == null || !BOOKING_ID.matcher(bookingId).matches()) {
            throw new InvalidBookingException("Mã đơn không hợp lệ cho payOS: " + bookingId);
        }
        return Long.parseLong(bookingId.substring(3), 16);
    }

    /** 254200972 -> "BK-0F26CC8C". */
    public static String toBookingId(long orderCode) {
        return "BK-" + String.format("%08X", orderCode);
    }

    private JsonObject send(String method, String path, String jsonBody, String action) throws CinemaException {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(settings.baseUrl() + path))
                .timeout(Duration.ofSeconds(15))
                .header("x-client-id", settings.clientId())
                .header("x-api-key", settings.apiKey())
                .header("Content-Type", "application/json");
        builder = "POST".equals(method)
                ? builder.POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                : builder.GET();
        try {
            HttpResponse<String> res = httpClient.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonObject json = JsonParser.parseString(res.body()).getAsJsonObject();
            String code = getString(json, "code");
            if (res.statusCode() != 200 || !SUCCESS_CODE.equals(code) || !json.has("data")
                    || !json.get("data").isJsonObject()) {
                throw new CinemaException(ErrorCode.PAYMENT_FAILED,
                        "payOS từ chối " + action + ": " + getString(json, "desc") + " (code " + code + ")");
            }
            return json.getAsJsonObject("data");
        } catch (CinemaException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CinemaException(ErrorCode.PAYMENT_FAILED, "Bị gián đoạn khi gọi payOS", e);
        } catch (Exception e) {
            throw new CinemaException(ErrorCode.PAYMENT_FAILED, "Không kết nối được payOS để " + action, e);
        }
    }

    private void ensureConfigured() throws InvalidBookingException {
        if (!settings.isConfigured()) {
            throw new InvalidBookingException(ErrorCode.PAYMENT_FAILED,
                    "Chưa cấu hình PAYOS_CLIENT_ID, PAYOS_API_KEY, PAYOS_CHECKSUM_KEY trong file .env");
        }
    }

    private static String getString(JsonObject obj, String key) {
        JsonElement e = obj.get(key);
        return e == null || e.isJsonNull() ? "" : e.getAsString();
    }

    private static long getLong(JsonObject obj, String key) {
        JsonElement e = obj.get(key);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) {
            return 0;
        }
        try {
            return e.getAsBigDecimal().longValue();
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private static BigDecimal parseAmount(String raw) {
        try {
            return raw == null || raw.isBlank() ? null : new BigDecimal(raw);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static String hmacSha256(String key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Không tạo được chữ ký HMAC-SHA256", e);
        }
    }
}
