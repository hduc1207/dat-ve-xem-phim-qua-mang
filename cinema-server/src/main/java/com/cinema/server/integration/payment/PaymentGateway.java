package com.cinema.server.integration.payment;

import com.cinema.shared.enums.PaymentMethod;
import com.cinema.shared.exception.CinemaException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/** Hợp đồng chung cho cổng thanh toán (hiện tại: payOS). */
public interface PaymentGateway {

    record PaymentCreationResult(String paymentUrl, String qrData, String transactionRef) {
    }

    record PaymentCallbackResult(boolean validSignature, boolean success, boolean linkExpired,
                                 String bookingId, String transactionCode,
                                 BigDecimal paidAmount, String message) {
        public PaymentCallbackResult(boolean validSignature, boolean success,
                                     String bookingId, String transactionCode,
                                     BigDecimal paidAmount, String message) {
            this(validSignature, success, false, bookingId, transactionCode, paidAmount, message);
        }

        public PaymentCallbackResult(boolean validSignature, boolean success,
                                     String bookingId, String transactionCode, String message) {
            this(validSignature, success, false, bookingId, transactionCode, null, message);
        }
    }

    PaymentMethod getSupportedMethod();

    PaymentCreationResult createPayment(String bookingId, BigDecimal amount,
                                        String orderInfo, String clientIp) throws CinemaException;

    default PaymentCreationResult createPayment(String bookingId, BigDecimal amount, String orderInfo,
                                                String clientIp, Instant linkExpiresAt) throws CinemaException {
        return createPayment(bookingId, amount, orderInfo, clientIp);
    }

    PaymentCallbackResult verifyCallback(Map<String, String> params);

    /** Server chủ động hỏi cổng thanh toán trạng thái đơn. */
    default Optional<PaymentCallbackResult> queryPayment(String bookingId) throws CinemaException {
        return Optional.empty();
    }

    /** Hủy link thanh toán khi khách hủy đơn (không ném lỗi). */
    default void cancelPayment(String bookingId, String reason) {
    }
}
