package com.cinema.server;

import com.cinema.server.integration.payment.PaymentGateway;
import com.cinema.shared.enums.PaymentMethod;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Cổng payOS giả dùng trong test: không gọi mạng. */
class FakePayOsGateway implements PaymentGateway {

    final Map<String, BigDecimal> paid = new ConcurrentHashMap<>();
    final Map<String, Boolean> cancelled = new ConcurrentHashMap<>();
    final Map<String, String> cancelledLinks = new ConcurrentHashMap<>();
    final java.util.Set<String> explodeOnQuery = ConcurrentHashMap.newKeySet();
    volatile RuntimeException failCreate;

    void markPaid(String bookingId, BigDecimal amount) {
        paid.put(bookingId, amount);
    }

    void markCancelled(String bookingId) {
        cancelled.put(bookingId, true);
    }

    @Override
    public PaymentMethod getSupportedMethod() {
        return PaymentMethod.PAYOS;
    }

    @Override
    public PaymentCreationResult createPayment(String bookingId, BigDecimal amount, String orderInfo, String clientIp) {
        if (failCreate != null) {
            throw failCreate;
        }
        return new PaymentCreationResult("https://pay.payos.vn/web/fake-" + bookingId,
                "VIETQR-FAKE|" + bookingId + "|" + amount, "link-" + bookingId);
    }

    @Override
    public Optional<PaymentCallbackResult> queryPayment(String bookingId) {
        if (explodeOnQuery.contains(bookingId)) {
            throw new IllegalStateException("Dữ liệu payOS bất thường");
        }
        BigDecimal amount = paid.get(bookingId);
        if (amount != null) {
            return Optional.of(new PaymentCallbackResult(true, true, bookingId, "PAYOS-TEST", amount, "Đã nhận tiền"));
        }
        if (cancelled.containsKey(bookingId)) {
            return Optional.of(new PaymentCallbackResult(true, false, bookingId, "PAYOS-TEST", null, "CANCELLED"));
        }
        return Optional.empty();
    }

    @Override
    public void cancelPayment(String bookingId, String reason) {
        cancelledLinks.put(bookingId, reason);
        if (!paid.containsKey(bookingId)) {
            cancelled.put(bookingId, true);
        }
    }

    @Override
    public PaymentCallbackResult verifyCallback(Map<String, String> params) {
        return new PaymentCallbackResult("ok".equals(params.get("signature")), true,
                params.get("bookingId"), params.get("reference"), null, "");
    }
}
