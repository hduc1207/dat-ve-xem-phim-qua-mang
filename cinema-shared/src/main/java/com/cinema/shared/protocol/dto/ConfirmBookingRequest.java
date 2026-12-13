package com.cinema.shared.protocol.dto;

import com.cinema.shared.enums.PaymentMethod;
import com.cinema.shared.model.User;

import java.io.Serial;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Yêu cầu khởi tạo thanh toán cho các ghế khách đang tạm giữ.
 */
public class ConfirmBookingRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private String showtimeId;
    private List<String> seatIds;
    private User customer;
    private PaymentMethod paymentMethod;

    public ConfirmBookingRequest() {
    }

    public ConfirmBookingRequest(String showtimeId, List<String> seatIds,
                                 User customer, PaymentMethod paymentMethod) {
        this.showtimeId = showtimeId;
        this.seatIds = seatIds != null ? new ArrayList<>(seatIds) : Collections.emptyList();
        this.customer = customer;
        this.paymentMethod = paymentMethod;
    }

    public String getShowtimeId() {
        return showtimeId;
    }

    public void setShowtimeId(String showtimeId) {
        this.showtimeId = showtimeId;
    }

    public List<String> getSeatIds() {
        return seatIds;
    }

    public void setSeatIds(List<String> seatIds) {
        this.seatIds = seatIds != null ? new ArrayList<>(seatIds) : Collections.emptyList();
    }

    public User getCustomer() {
        return customer;
    }

    public void setCustomer(User customer) {
        this.customer = customer;
    }

    public PaymentMethod getPaymentMethod() {
        return paymentMethod;
    }

    public void setPaymentMethod(PaymentMethod paymentMethod) {
        this.paymentMethod = paymentMethod;
    }
}
