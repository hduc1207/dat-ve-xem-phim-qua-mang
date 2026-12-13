package com.cinema.server.integration.payment;

import com.cinema.shared.enums.PaymentMethod;
import com.cinema.shared.exception.CinemaException;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Hợp đồng chung cho các cổng thanh toán (Mock, VNPay Sandbox, MoMo Sandbox).
 */
public interface PaymentGateway {

    record PaymentCreationResult(String paymentUrl, String qrData, String transactionRef) {
    }

    record PaymentCallbackResult(boolean validSignature, boolean success,
                                 String bookingId, String transactionCode,
                                 BigDecimal paidAmount, String message) {
        public PaymentCallbackResult(boolean validSignature, boolean success,
                                     String bookingId, String transactionCode, String message) {
            this(validSignature, success, bookingId, transactionCode, null, message);
        }
    }

    PaymentMethod getSupportedMethod();

    PaymentCreationResult createPayment(String bookingId, BigDecimal amount,
                                        String orderInfo, String clientIp) throws CinemaException;

    PaymentCallbackResult verifyCallback(Map<String, String> params);
}
