package com.cinema.shared.protocol.dto;

import com.cinema.shared.enums.PaymentMethod;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * Thông tin khởi tạo giao dịch thanh toán (URL hoặc dữ liệu QR) trả về cho Client.
 */
public class PaymentInitResponse implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private String bookingId;
    private PaymentMethod paymentMethod;
    private String paymentUrl;
    private String qrData;
    private BigDecimal totalAmount;
    private Instant holdExpiresAt;

    public PaymentInitResponse() {
    }

    public PaymentInitResponse(String bookingId, PaymentMethod paymentMethod, String paymentUrl,
                               String qrData, BigDecimal totalAmount, Instant holdExpiresAt) {
        this.bookingId = bookingId;
        this.paymentMethod = paymentMethod;
        this.paymentUrl = paymentUrl;
        this.qrData = qrData;
        this.totalAmount = totalAmount;
        this.holdExpiresAt = holdExpiresAt;
    }

    public String getBookingId() {
        return bookingId;
    }

    public void setBookingId(String bookingId) {
        this.bookingId = bookingId;
    }

    public PaymentMethod getPaymentMethod() {
        return paymentMethod;
    }

    public void setPaymentMethod(PaymentMethod paymentMethod) {
        this.paymentMethod = paymentMethod;
    }

    public String getPaymentUrl() {
        return paymentUrl;
    }

    public void setPaymentUrl(String paymentUrl) {
        this.paymentUrl = paymentUrl;
    }

    public String getQrData() {
        return qrData;
    }

    public void setQrData(String qrData) {
        this.qrData = qrData;
    }

    public BigDecimal getTotalAmount() {
        return totalAmount;
    }

    public void setTotalAmount(BigDecimal totalAmount) {
        this.totalAmount = totalAmount;
    }

    public Instant getHoldExpiresAt() {
        return holdExpiresAt;
    }

    public void setHoldExpiresAt(Instant holdExpiresAt) {
        this.holdExpiresAt = holdExpiresAt;
    }
}
