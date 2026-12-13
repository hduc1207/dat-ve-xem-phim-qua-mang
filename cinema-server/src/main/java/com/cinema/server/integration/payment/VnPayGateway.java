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
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Tích hợp cổng thanh toán VNPay Sandbox (ký HMAC-SHA512 + truy vấn giao dịch qua HttpClient).
 */
public class VnPayGateway implements PaymentGateway {

    private static final DateTimeFormatter VNP_TIME_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    private final AppConfig config;
    private final HttpClient httpClient;

    public VnPayGateway(AppConfig config) {
        this.config = config;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    public PaymentMethod getSupportedMethod() {
        return PaymentMethod.VNPAY;
    }

    @Override
    public PaymentCreationResult createPayment(String bookingId, BigDecimal amount,
                                               String orderInfo, String clientIp) throws CinemaException {
        String tmnCode = config.getVnPayTmnCode();
        String hashSecret = config.getVnPayHashSecret();
        if (tmnCode.isBlank() || hashSecret.isBlank()) {
            throw new InvalidBookingException(ErrorCode.PAYMENT_FAILED,
                    "Chưa cấu hình VNPAY_TMN_CODE hoặc VNPAY_HASH_SECRET trong file .env");
        }

        LocalDateTime now = LocalDateTime.now(VN_ZONE);
        long vnpAmount = amount.multiply(BigDecimal.valueOf(100)).longValue();

        Map<String, String> params = new TreeMap<>();
        params.put("vnp_Version", "2.1.0");
        params.put("vnp_Command", "pay");
        params.put("vnp_TmnCode", tmnCode);
        params.put("vnp_Amount", String.valueOf(vnpAmount));
        params.put("vnp_CurrCode", "VND");
        params.put("vnp_TxnRef", bookingId);
        params.put("vnp_OrderInfo", orderInfo != null ? orderInfo : "Thanh toan ve xem phim " + bookingId);
        params.put("vnp_OrderType", "other");
        params.put("vnp_Locale", "vn");
        params.put("vnp_ReturnUrl", config.getVnPayReturnUrl());
        params.put("vnp_IpAddr", (clientIp != null && !clientIp.isBlank()) ? clientIp : "127.0.0.1");
        params.put("vnp_CreateDate", VNP_TIME_FMT.format(now));
        long expireSeconds = Math.max(60L, config.getSeatHoldDurationSeconds() - 15L);
        params.put("vnp_ExpireDate", VNP_TIME_FMT.format(now.plusSeconds(expireSeconds)));

        String query = buildEncodedQuery(params);
        String secureHash = hmacSha512(hashSecret, query);
        String paymentUrl = config.getVnPayPayUrl() + "?" + query + "&vnp_SecureHash=" + secureHash;

        return new PaymentCreationResult(paymentUrl, paymentUrl, bookingId);
    }

    @Override
    public PaymentCallbackResult verifyCallback(Map<String, String> params) {
        String receivedHash = params.get("vnp_SecureHash");
        String hashSecret = config.getVnPayHashSecret();
        if (receivedHash == null || hashSecret.isBlank()) {
            return new PaymentCallbackResult(false, false, params.get("vnp_TxnRef"), null, "Thiếu chữ ký VNPay");
        }

        Map<String, String> sorted = new TreeMap<>(params);
        sorted.remove("vnp_SecureHash");
        sorted.remove("vnp_SecureHashType");

        String signData = buildEncodedQuery(sorted);
        String expectedHash = hmacSha512(hashSecret, signData);
        boolean validSignature = MessageDigest.isEqual(
                expectedHash.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8),
                receivedHash.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));

        String responseCode = params.get("vnp_ResponseCode");
        String txStatus = params.getOrDefault("vnp_TransactionStatus", responseCode);
        boolean success = validSignature && "00".equals(responseCode) && "00".equals(txStatus);

        String bookingId = params.get("vnp_TxnRef");
        String transactionNo = params.get("vnp_TransactionNo");
        BigDecimal paidAmount = parseVnpAmount(params.get("vnp_Amount"));
        String message = success ? "Thanh toán VNPay thành công"
                : (!validSignature ? "Sai chữ ký bảo mật VNPay" : "VNPay trả về mã lỗi: " + responseCode);

        return new PaymentCallbackResult(validSignature, success, bookingId, transactionNo, paidAmount, message);
    }

    private BigDecimal parseVnpAmount(String rawAmount) {
        if (rawAmount == null || rawAmount.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(rawAmount.trim()).divide(BigDecimal.valueOf(100));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Gọi REST API querydr của VNPay bằng java.net.http.HttpClient để truy vấn trạng thái giao dịch.
     */
    public JsonObject queryTransaction(String bookingId, String createDate, String clientIp) throws CinemaException {
        String tmnCode = config.getVnPayTmnCode();
        String hashSecret = config.getVnPayHashSecret();
        if (tmnCode.isBlank() || hashSecret.isBlank()) {
            throw new InvalidBookingException(ErrorCode.PAYMENT_FAILED, "Chưa cấu hình VNPay Sandbox trong .env");
        }

        String requestId = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String version = "2.1.0";
        String command = "querydr";
        String orderInfo = "Truy van giao dich " + bookingId;
        String nowStr = VNP_TIME_FMT.format(LocalDateTime.now(VN_ZONE));
        String ip = (clientIp != null && !clientIp.isBlank()) ? clientIp : "127.0.0.1";

        String hashData = String.join("|",
                requestId, version, command, tmnCode, bookingId, createDate, nowStr, ip, orderInfo);
        String secureHash = hmacSha512(hashSecret, hashData);

        JsonObject body = new JsonObject();
        body.addProperty("vnp_RequestId", requestId);
        body.addProperty("vnp_Version", version);
        body.addProperty("vnp_Command", command);
        body.addProperty("vnp_TmnCode", tmnCode);
        body.addProperty("vnp_TxnRef", bookingId);
        body.addProperty("vnp_OrderInfo", orderInfo);
        body.addProperty("vnp_TransactionDate", createDate);
        body.addProperty("vnp_CreateDate", nowStr);
        body.addProperty("vnp_IpAddr", ip);
        body.addProperty("vnp_SecureHash", secureHash);

        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(config.getVnPayApiUrl()))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return JsonParser.parseString(response.body()).getAsJsonObject();
        } catch (Exception e) {
            throw new CinemaException(ErrorCode.PAYMENT_FAILED, "Lỗi gọi HTTP API querydr VNPay: " + e.getMessage(), e);
        }
    }

    static String buildEncodedQuery(Map<String, String> sortedParams) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : sortedParams.entrySet()) {
            String value = entry.getValue();
            if (value == null || value.isEmpty()) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append('&');
            }
            sb.append(URLEncoder.encode(entry.getKey(), StandardCharsets.US_ASCII))
                    .append('=')
                    .append(URLEncoder.encode(value, StandardCharsets.US_ASCII));
        }
        return sb.toString();
    }

    static String hmacSha512(String key, String data) {
        try {
            Mac hmac = Mac.getInstance("HmacSHA512");
            hmac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA512"));
            byte[] bytes = hmac.doFinal(data.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Không thể tạo chữ ký HMAC-SHA512", e);
        }
    }
}
