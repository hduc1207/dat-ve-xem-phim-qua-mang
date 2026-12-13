package com.cinema.shared.protocol.dto;

import com.cinema.shared.enums.BookingStatus;
import com.cinema.shared.enums.PaymentMethod;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;

/**
 * Một dòng trong danh sách "Đơn của tôi" (lệnh GET_MY_BOOKINGS).
 * Chỉ chứa thông tin tóm tắt; muốn xem vé chi tiết thì gọi CHECK_PAYMENT_STATUS.
 */
public class BookingSummary implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private final String bookingId;
    private final String showtimeId;
    private final String movieTitle;
    private final String roomName;
    private final LocalDateTime showtimeStart;
    private final String seatIds;
    private final BigDecimal totalAmount;
    private final PaymentMethod paymentMethod;
    private final BookingStatus status;
    private final Instant createdAt;

    public BookingSummary(String bookingId, String showtimeId, String movieTitle, String roomName,
                          LocalDateTime showtimeStart, String seatIds, BigDecimal totalAmount,
                          PaymentMethod paymentMethod, BookingStatus status, Instant createdAt) {
        this.bookingId = bookingId;
        this.showtimeId = showtimeId;
        this.movieTitle = movieTitle;
        this.roomName = roomName;
        this.showtimeStart = showtimeStart;
        this.seatIds = seatIds;
        this.totalAmount = totalAmount;
        this.paymentMethod = paymentMethod;
        this.status = status;
        this.createdAt = createdAt;
    }

    public String getBookingId() { return bookingId; }
    public String getShowtimeId() { return showtimeId; }
    public String getMovieTitle() { return movieTitle; }
    public String getRoomName() { return roomName; }
    public LocalDateTime getShowtimeStart() { return showtimeStart; }
    public String getSeatIds() { return seatIds; }
    public BigDecimal getTotalAmount() { return totalAmount; }
    public PaymentMethod getPaymentMethod() { return paymentMethod; }
    public BookingStatus getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
}
