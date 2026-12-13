package com.cinema.server.integration.payment;

import com.cinema.server.config.AppConfig;
import com.cinema.shared.enums.PaymentMethod;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Cổng thanh toán giả lập nội bộ để demo nhanh khi không có kết nối Sandbox.
 */
public class MockPaymentGateway implements PaymentGateway {

    private final int callbackPort;

    public MockPaymentGateway(AppConfig config) {
        this.callbackPort = config.getPaymentCallbackPort();
    }

    @Override
    public PaymentMethod getSupportedMethod() {
        return PaymentMethod.MOCK;
    }

    @Override
    public PaymentCreationResult createPayment(String bookingId, BigDecimal amount,
                                               String orderInfo, String clientIp) {
        String qrData = "MOCK_PAY|" + bookingId + "|" + amount.toPlainString();
        String mockConfirmUrl = "http://localhost:" + callbackPort
                + "/api/payment/mock-confirm?bookingId=" + bookingId;
        return new PaymentCreationResult(mockConfirmUrl, qrData, "MOCK-" + bookingId);
    }

    @Override
    public PaymentCallbackResult verifyCallback(Map<String, String> params) {
        String bookingId = params.get("bookingId");
        boolean ok = bookingId != null && !bookingId.isBlank();
        return new PaymentCallbackResult(ok, ok, bookingId, "MOCK-TX-" + bookingId,
                ok ? "Thanh toán giả lập thành công" : "Thiếu bookingId");
    }
}
