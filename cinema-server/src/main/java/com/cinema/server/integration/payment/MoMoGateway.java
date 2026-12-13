package com.cinema.server.integration.payment;

import com.cinema.server.config.AppConfig;
import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.enums.PaymentMethod;
import com.cinema.shared.exception.CinemaException;
import com.cinema.shared.exception.InvalidBookingException;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Tích hợp cổng thanh toán MoMo Sandbox (HTTP POST REST API + chữ ký HMAC-SHA256).
 */
public class MoMoGateway implements PaymentGateway {

    private final AppConfig config;
    private final HttpClient httpClient;

    public MoMoGateway(AppConfig config) {
        this.config = config;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    public PaymentMethod getSupportedMethod() {
        return PaymentMethod.MOMO;
    }

    @Override
    public PaymentCreationResult createPayment(String bookingId, BigDecimal amount,
                                               String orderInfo, String clientIp) throws CinemaException {
        String partnerCode = config.getMoMoPartnerCode();
        String accessKey = config.getMoMoAccessKey();
        String secretKey = config.getMoMoSecretKey();
        if (partnerCode.isBlank() || accessKey.isBlank() || secretKey.isBlank()) {
            throw new InvalidBookingException(ErrorCode.PAYMENT_FAILED,
                    "Chưa cấu hình MOMO_PARTNER_CODE, MOMO_ACCESS_KEY hoặc MOMO_SECRET_KEY trong .env");
        }

        String requestId = UUID.randomUUID().toString();
        String amountStr = String.valueOf(amount.longValue());
        String info = orderInfo != null ? orderInfo : "Thanh toan ve xem phim " + bookingId;
        String redirectUrl = config.getMoMoReturnUrl();
        String ipnUrl = config.getMoMoIpnUrl();
        String requestType = "captureWallet";
        String extraData = "";

        String rawSignature = "accessKey=" + accessKey
                + "&amount=" + amountStr
                + "&extraData=" + extraData
                + "&ipnUrl=" + ipnUrl
                + "&orderId=" + bookingId
                + "&orderInfo=" + info
                + "&partnerCode=" + partnerCode
                + "&redirectUrl=" + redirectUrl
                + "&requestId=" + requestId
                + "&requestType=" + requestType;
        String signature = hmacSha256(secretKey, rawSignature);

        JsonObject payload = new JsonObject();
        payload.addProperty("partnerCode", partnerCode);
        payload.addProperty("requestId", requestId);
        payload.addProperty("amount", amount.longValue());
        payload.addProperty("orderId", bookingId);
        payload.addProperty("orderInfo", info);
        payload.addProperty("redirectUrl", redirectUrl);
        payload.addProperty("ipnUrl", ipnUrl);
        payload.addProperty("requestType", requestType);
        payload.addProperty("extraData", extraData);
        payload.addProperty("lang", "vi");
        payload.addProperty("signature", signature);

        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(config.getMoMoEndpoint()))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload.toString(), StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();

            int resultCode = json.has("resultCode") ? json.get("resultCode").getAsInt() : -1;
            if (resultCode != 0) {
                String msg = json.has("message") ? json.get("message").getAsString() : "Lỗi MoMo";
                throw new CinemaException(ErrorCode.PAYMENT_FAILED, "MoMo từ chối khởi tạo giao dịch: " + msg);
            }

            String payUrl = json.has("payUrl") ? json.get("payUrl").getAsString() : "";
            String qrCodeUrl = json.has("qrCodeUrl") ? json.get("qrCodeUrl").getAsString() : payUrl;
            return new PaymentCreationResult(payUrl, qrCodeUrl, requestId);
        } catch (CinemaException e) {
            throw e;
        } catch (Exception e) {
            throw new CinemaException(ErrorCode.PAYMENT_FAILED, "Lỗi gọi HTTP API MoMo: " + e.getMessage(), e);
        }
    }

    @Override
    public PaymentCallbackResult verifyCallback(Map<String, String> params) {
        String secretKey = config.getMoMoSecretKey();
        String receivedSig = params.get("signature");
        String orderId = params.get("orderId");
        if (secretKey.isBlank() || receivedSig == null) {
            return new PaymentCallbackResult(false, false, orderId, null, "Thiếu chữ ký MoMo");
        }

        String rawSignature = "accessKey=" + config.getMoMoAccessKey()
                + "&amount=" + params.getOrDefault("amount", "")
                + "&extraData=" + params.getOrDefault("extraData", "")
                + "&message=" + params.getOrDefault("message", "")
                + "&orderId=" + params.getOrDefault("orderId", "")
                + "&orderInfo=" + params.getOrDefault("orderInfo", "")
                + "&orderType=" + params.getOrDefault("orderType", "")
                + "&partnerCode=" + params.getOrDefault("partnerCode", "")
                + "&payType=" + params.getOrDefault("payType", "")
                + "&requestId=" + params.getOrDefault("requestId", "")
                + "&responseTime=" + params.getOrDefault("responseTime", "")
                + "&resultCode=" + params.getOrDefault("resultCode", "")
                + "&transId=" + params.getOrDefault("transId", "");
        String expectedSig = hmacSha256(secretKey, rawSignature);
        boolean validSig = MessageDigest.isEqual(
                expectedSig.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8),
                receivedSig.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
        boolean success = validSig && "0".equals(params.get("resultCode"));

        BigDecimal paidAmount = parseMoMoAmount(params.get("amount"));
        return new PaymentCallbackResult(
                validSig,
                success,
                orderId,
                params.get("transId"),
                paidAmount,
                success ? "Thanh toán MoMo thành công" : params.getOrDefault("message", "Thanh toán MoMo thất bại")
        );
    }

    private BigDecimal parseMoMoAmount(String rawAmount) {
        if (rawAmount == null || rawAmount.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(rawAmount.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static String hmacSha256(String key, String data) {
        try {
            Mac hmac = Mac.getInstance("HmacSHA256");
            hmac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] bytes = hmac.doFinal(data.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Không thể tạo chữ ký HMAC-SHA256", e);
        }
    }
}
