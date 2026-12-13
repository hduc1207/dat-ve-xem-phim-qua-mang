package com.cinema.server.integration.payment;

import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.enums.PaymentMethod;
import com.cinema.shared.exception.CinemaException;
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
 * HTTP Server nhúng (com.sun.net.httpserver) lắng nghe ReturnURL / IPN từ cổng thanh toán.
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
        httpServer.createContext("/api/payment/vnpay-return", this::handleVnPayReturn);
        httpServer.createContext("/api/payment/vnpay-ipn", this::handleVnPayIpn);
        httpServer.createContext("/api/payment/momo-return", this::handleMoMoReturn);
        httpServer.createContext("/api/payment/momo-ipn", this::handleMoMoIpn);
        if (gateways.containsKey(PaymentMethod.MOCK)) {
            httpServer.createContext("/api/payment/mock-confirm", this::handleMockConfirm);
        }
        httpServer.setExecutor(Executors.newCachedThreadPool());
        httpServer.start();
        log.info("Đang lắng nghe HTTP callback tại cổng {}", getActualPort());
    }

    public int getActualPort() {
        return httpServer != null ? httpServer.getAddress().getPort() : port;
    }

    private void handleVnPayReturn(HttpExchange exchange) throws IOException {
        PaymentGateway gateway = gateways.get(PaymentMethod.VNPAY);
        if (gateway == null) {
            sendResponse(exchange, 404, "text/plain; charset=UTF-8", "Cổng thanh toán không khả dụng");
            return;
        }
        Map<String, String> params = parseQuery(exchange.getRequestURI().getRawQuery());
        PaymentGateway.PaymentCallbackResult result = gateway.verifyCallback(params);
        processAndRespondHtml(exchange, PaymentMethod.VNPAY, result, params.toString());
    }

    private void handleVnPayIpn(HttpExchange exchange) throws IOException {
        PaymentGateway gateway = gateways.get(PaymentMethod.VNPAY);
        if (gateway == null) {
            sendVnPayIpnJson(exchange, "99", "Gateway unavailable");
            return;
        }
        Map<String, String> params = parseQuery(exchange.getRequestURI().getRawQuery());
        PaymentGateway.PaymentCallbackResult result = gateway.verifyCallback(params);
        if (!result.validSignature()) {
            sendVnPayIpnJson(exchange, "97", "Invalid Checksum");
            return;
        }
        try {
            callbackProcessor.onPaymentCallback(PaymentMethod.VNPAY, result, params.toString());
            sendVnPayIpnJson(exchange, "00", "Confirm Success");
        } catch (CinemaException e) {
            if (e.getErrorCode() == ErrorCode.RESOURCE_NOT_FOUND || e.getErrorCode() == ErrorCode.BOOKING_INVALID_STATE) {
                sendVnPayIpnJson(exchange, "01", "Order not Found");
            } else if (e.getMessage() != null && e.getMessage().contains("Số tiền")) {
                sendVnPayIpnJson(exchange, "04", "Invalid Amount");
            } else {
                sendVnPayIpnJson(exchange, "00", "Confirm Success");
            }
        } catch (Exception e) {
            log.error("Lỗi xử lý VNPay IPN: {}", e.getMessage());
            sendVnPayIpnJson(exchange, "99", "Unknown error");
        }
    }

    private void sendVnPayIpnJson(HttpExchange exchange, String rspCode, String message) throws IOException {
        JsonObject json = new JsonObject();
        json.addProperty("RspCode", rspCode);
        json.addProperty("Message", message);
        sendResponse(exchange, 200, "application/json; charset=UTF-8", json.toString());
    }

    private void handleMoMoReturn(HttpExchange exchange) throws IOException {
        PaymentGateway gateway = gateways.get(PaymentMethod.MOMO);
        if (gateway == null) {
            sendResponse(exchange, 404, "text/plain; charset=UTF-8", "Cổng thanh toán không khả dụng");
            return;
        }
        Map<String, String> params = parseQuery(exchange.getRequestURI().getRawQuery());
        PaymentGateway.PaymentCallbackResult result = gateway.verifyCallback(params);
        processAndRespondHtml(exchange, PaymentMethod.MOMO, result, params.toString());
    }

    private void handleMoMoIpn(HttpExchange exchange) throws IOException {
        PaymentGateway gateway = gateways.get(PaymentMethod.MOMO);
        if (gateway == null) {
            JsonObject err = new JsonObject();
            err.addProperty("message", "Payment gateway unavailable");
            sendResponse(exchange, 404, "application/json; charset=UTF-8", err.toString());
            return;
        }
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, String> params = parseJsonToMap(body);
        PaymentGateway.PaymentCallbackResult result = gateway.verifyCallback(params);
        try {
            callbackProcessor.onPaymentCallback(PaymentMethod.MOMO, result, body);
            sendResponse(exchange, 204, "application/json; charset=UTF-8", "");
        } catch (Exception e) {
            log.error("Lỗi xử lý MoMo IPN: {}", e.getMessage());
            JsonObject err = new JsonObject();
            err.addProperty("message", "Không thể xử lý IPN thanh toán");
            sendResponse(exchange, 500, "application/json; charset=UTF-8", err.toString());
        }
    }

    private void handleMockConfirm(HttpExchange exchange) throws IOException {
        PaymentGateway gateway = gateways.get(PaymentMethod.MOCK);
        if (gateway == null) {
            sendResponse(exchange, 404, "text/plain; charset=UTF-8", "Cổng thanh toán giả lập đã bị tắt");
            return;
        }
        Map<String, String> params = parseQuery(exchange.getRequestURI().getRawQuery());
        PaymentGateway.PaymentCallbackResult result = gateway.verifyCallback(params);
        processAndRespondHtml(exchange, PaymentMethod.MOCK, result, params.toString());
    }

    private void processAndRespondHtml(HttpExchange exchange,
                                       PaymentMethod method,
                                       PaymentGateway.PaymentCallbackResult result,
                                       String rawPayload) throws IOException {
        try {
            callbackProcessor.onPaymentCallback(method, result, rawPayload);
            String title = result.success() ? "Thanh toán thành công!" : "Thanh toán chưa hoàn tất";
            String color = result.success() ? "#16a34a" : "#dc2626";
            String safeBookingId = escapeHtml(result.bookingId() != null ? result.bookingId() : "N/A");
            String safeMessage = escapeHtml(result.message() != null ? result.message() : "");
            String html = """
                    <!DOCTYPE html>
                    <html lang="vi">
                    <head><meta charset="UTF-8"><title>%s</title></head>
                    <body style="font-family:Arial,sans-serif;text-align:center;padding:40px;">
                        <h2 style="color:%s;">%s</h2>
                        <p>Mã đơn hàng: <b>%s</b></p>
                        <p>%s</p>
                        <p style="color:#666;">Bạn có thể đóng cửa sổ này và quay lại ứng dụng đặt vé.</p>
                    </body>
                    </html>
                    """.formatted(escapeHtml(title), color, escapeHtml(title), safeBookingId, safeMessage);
            sendResponse(exchange, 200, "text/html; charset=UTF-8", html);
        } catch (Exception e) {
            log.error("Lỗi xử lý callback ({}): {}", method, e.getMessage());
            String errHtml = """
                    <!DOCTYPE html>
                    <html lang="vi">
                    <head><meta charset="UTF-8"><title>Lỗi thanh toán</title></head>
                    <body style="font-family:Arial,sans-serif;text-align:center;padding:40px;">
                        <h3 style="color:#dc2626;">Không thể xử lý giao dịch thanh toán.</h3>
                        <p style="color:#666;">Vui lòng kiểm tra lại hoặc liên hệ hỗ trợ.</p>
                    </body>
                    </html>
                    """;
            sendResponse(exchange, 400, "text/html; charset=UTF-8", errHtml);
        }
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

    private Map<String, String> parseJsonToMap(String body) {
        Map<String, String> map = new LinkedHashMap<>();
        if (body == null || body.isBlank()) {
            return map;
        }
        JsonObject obj = JsonParser.parseString(body).getAsJsonObject();
        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
            JsonElement val = entry.getValue();
            map.put(entry.getKey(), val.isJsonNull() ? "" : val.getAsString());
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
