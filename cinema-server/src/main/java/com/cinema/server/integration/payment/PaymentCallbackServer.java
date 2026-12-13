package com.cinema.server.integration.payment;

import com.cinema.shared.enums.PaymentMethod;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * HTTP Server nhúng (com.sun.net.httpserver) nhận trang quay về và webhook từ payOS.
 */
public class PaymentCallbackServer implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(PaymentCallbackServer.class);

    public interface CallbackProcessor {
        void onPaymentCallback(PaymentMethod method, PaymentGateway.PaymentCallbackResult result, String rawPayload)
                throws Exception;
    }

    private final int port;
    private final Map<PaymentMethod, PaymentGateway> gateways;
    private final CallbackProcessor callbackProcessor;
    private HttpServer httpServer;

    public PaymentCallbackServer(int port,
                                 Map<PaymentMethod, PaymentGateway> gateways,
                                 CallbackProcessor callbackProcessor) {
        this.port = port;
        this.gateways = gateways;
        this.callbackProcessor = callbackProcessor;
    }

    public void start() throws IOException {
        this.httpServer = HttpServer.create(new InetSocketAddress(port), 0);
        httpServer.createContext("/api/payment/payos-return", this::handlePayOsReturn);
        httpServer.createContext("/api/payment/payos-webhook", this::handlePayOsWebhook);
        httpServer.setExecutor(Executors.newCachedThreadPool());
        httpServer.start();
        log.info("Đang lắng nghe HTTP callback tại cổng {}", getActualPort());
    }

    public int getActualPort() {
        return httpServer != null ? httpServer.getAddress().getPort() : port;
    }

    /**
     * Trình duyệt của khách quay về đây sau khi thanh toán / hủy trên trang payOS.
     * URL này KHÔNG có chữ ký nên không dùng để chốt vé: chỉ hiển thị thông báo. Việc chốt vé
     * do Server tự hỏi payOS (hoặc webhook có chữ ký) đảm nhận.
     */
    private void handlePayOsReturn(HttpExchange exchange) throws IOException {
        Map<String, String> q = parseQuery(exchange.getRequestURI().getRawQuery());
        boolean cancelled = "true".equalsIgnoreCase(q.get("cancel")) || "CANCELLED".equalsIgnoreCase(q.get("status"));
        String title = cancelled ? "Bạn đã hủy thanh toán" : "Đã ghi nhận yêu cầu thanh toán";
        String color = cancelled ? "#dc2626" : "#16a34a";
        String html = """
                <!DOCTYPE html>
                <html lang="vi">
                <head><meta charset="UTF-8"><title>%s</title></head>
                <body style="font-family:Arial,sans-serif;text-align:center;padding:40px;">
                    <h2 style="color:%s;">%s</h2>
                    <p>Mã đơn payOS: <b>%s</b></p>
                    <p style="color:#666;">Hãy quay lại ứng dụng đặt vé: vé sẽ hiện ra ngay khi hệ thống xác nhận đã nhận tiền.</p>
                </body>
                </html>
                """.formatted(escapeHtml(title), color, escapeHtml(title), escapeHtml(q.getOrDefault("orderCode", "N/A")));
        sendResponse(exchange, 200, "text/html; charset=UTF-8", html);
    }

    /**
     * payOS gọi webhook (POST JSON) khi có giao dịch. Chỉ hoạt động khi Server có địa chỉ public
     * (ví dụ qua ngrok) và đã đăng ký URL trên my.payos.vn. Nếu không có, Server vẫn biết kết quả
     * nhờ tự hỏi định kỳ (BookingService.pollPendingPayments).
     */
    private void handlePayOsWebhook(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendResponse(exchange, 405, "application/json", "{\"success\":false}");
            return;
        }
        PaymentGateway gateway = gateways.get(PaymentMethod.PAYOS);
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        PaymentGateway.PaymentCallbackResult result;
        try {
            result = gateway.verifyCallback(flattenPayOsWebhook(body));
        } catch (RuntimeException e) {
            sendResponse(exchange, 400, "application/json", "{\"success\":false}");
            return;
        }
        if (!result.validSignature()) {
            log.warn("Từ chối webhook payOS sai chữ ký");
            sendResponse(exchange, 400, "application/json", "{\"success\":false}");
            return;
        }
        try {
            callbackProcessor.onPaymentCallback(PaymentMethod.PAYOS, result, body);
        } catch (Exception e) {
            // Ví dụ webhook thử của payOS (orderCode không có thật) -> vẫn trả 200 để payOS ghi nhận URL hợp lệ
            log.info("Webhook payOS không chốt được đơn {}: {}", result.bookingId(), e.getMessage());
        }
        sendResponse(exchange, 200, "application/json", "{\"success\":true}");
    }

    /** Lấy các trường trong "data" của webhook + "signature" ở cấp ngoài thành một Map phẳng. */
    static Map<String, String> flattenPayOsWebhook(String body) {
        JsonObject root = JsonParser.parseString(body).getAsJsonObject();
        Map<String, String> map = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("data").entrySet()) {
            JsonElement v = e.getValue();
            map.put(e.getKey(), v.isJsonNull() ? "" : v.getAsString());
        }
        JsonElement sig = root.get("signature");
        map.put("signature", sig == null || sig.isJsonNull() ? "" : sig.getAsString());
        return map;
    }

    static String escapeHtml(String input) {
        if (input == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    private Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> map = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return map;
        }
        for (String pair : rawQuery.split("&")) {
            int idx = pair.indexOf('=');
            if (idx > 0) {
                String key = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8);
                String val = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
                map.put(key, val);
            }
        }
        return map;
    }

    private void sendResponse(HttpExchange exchange, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        if (contentType.startsWith("text/html")) {
            exchange.getResponseHeaders().set("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'");
        }
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        } else {
            exchange.close();
        }
    }

    @Override
    public void close() {
        if (httpServer != null) {
            httpServer.stop(0);
        }
    }
}
