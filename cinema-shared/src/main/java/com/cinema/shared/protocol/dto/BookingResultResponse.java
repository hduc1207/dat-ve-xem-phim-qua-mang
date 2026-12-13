package com.cinema.shared.protocol.dto;

import com.cinema.shared.enums.BookingStatus;
import com.cinema.shared.model.Ticket;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Kết quả đơn đặt vé kèm danh sách vé điện tử (khi thanh toán hoàn tất).
 */
public class BookingResultResponse implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private String bookingId;
    private BookingStatus status;
    private List<Ticket> tickets;
    private BigDecimal totalAmount;
    private String message;

    public BookingResultResponse() {
    }

    public BookingResultResponse(String bookingId, BookingStatus status, List<Ticket> tickets,
                                 BigDecimal totalAmount, String message) {
        this.bookingId = bookingId;
        this.status = status;
        this.tickets = tickets != null ? new ArrayList<>(tickets) : Collections.emptyList();
        this.totalAmount = totalAmount;
        this.message = message;
    }

    public String getBookingId() {
        return bookingId;
    }

    public void setBookingId(String bookingId) {
        this.bookingId = bookingId;
    }

    public BookingStatus getStatus() {
        return status;
    }

    public void setStatus(BookingStatus status) {
        this.status = status;
    }

    public List<Ticket> getTickets() {
        return tickets;
    }

    public void setTickets(List<Ticket> tickets) {
        this.tickets = tickets != null ? new ArrayList<>(tickets) : Collections.emptyList();
    }

    public BigDecimal getTotalAmount() {
        return totalAmount;
    }

    public void setTotalAmount(BigDecimal totalAmount) {
        this.totalAmount = totalAmount;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }
}
