package com.cinema.shared.model;

import com.cinema.shared.enums.SeatType;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * Vé xem phim điện tử đã được phát hành sau khi thanh toán thành công.
 */
public class Ticket implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private String ticketCode;
    private String bookingId;
    private String showtimeId;
    private String movieTitle;
    private String roomName;
    private LocalDateTime showtimeStart;
    private String seatId;
    private SeatType seatType;
    private BigDecimal finalPrice;
    private String qrContent;
    private Instant issuedAt;

    public Ticket() {
    }

    public Ticket(String ticketCode, String bookingId, String showtimeId, String movieTitle,
                  String roomName, LocalDateTime showtimeStart, String seatId,
                  SeatType seatType, BigDecimal finalPrice, String qrContent, Instant issuedAt) {
        this.ticketCode = ticketCode;
        this.bookingId = bookingId;
        this.showtimeId = showtimeId;
        this.movieTitle = movieTitle;
        this.roomName = roomName;
        this.showtimeStart = showtimeStart;
        this.seatId = seatId;
        this.seatType = seatType;
        this.finalPrice = finalPrice;
        this.qrContent = qrContent;
        this.issuedAt = issuedAt;
    }

    public String getTicketCode() {
        return ticketCode;
    }

    public void setTicketCode(String ticketCode) {
        this.ticketCode = ticketCode;
    }

    public String getBookingId() {
        return bookingId;
    }

    public void setBookingId(String bookingId) {
        this.bookingId = bookingId;
    }

    public String getShowtimeId() {
        return showtimeId;
    }

    public void setShowtimeId(String showtimeId) {
        this.showtimeId = showtimeId;
    }

    public String getMovieTitle() {
        return movieTitle;
    }

    public void setMovieTitle(String movieTitle) {
        this.movieTitle = movieTitle;
    }

    public String getRoomName() {
        return roomName;
    }

    public void setRoomName(String roomName) {
        this.roomName = roomName;
    }

    public LocalDateTime getShowtimeStart() {
        return showtimeStart;
    }

    public void setShowtimeStart(LocalDateTime showtimeStart) {
        this.showtimeStart = showtimeStart;
    }

    public String getSeatId() {
        return seatId;
    }

    public void setSeatId(String seatId) {
        this.seatId = seatId;
    }

    public SeatType getSeatType() {
        return seatType;
    }

    public void setSeatType(SeatType seatType) {
        this.seatType = seatType;
    }

    public BigDecimal getFinalPrice() {
        return finalPrice;
    }

    public void setFinalPrice(BigDecimal finalPrice) {
        this.finalPrice = finalPrice;
    }

    public String getQrContent() {
        return qrContent;
    }

    public void setQrContent(String qrContent) {
        this.qrContent = qrContent;
    }

    public Instant getIssuedAt() {
        return issuedAt;
    }

    public void setIssuedAt(Instant issuedAt) {
        this.issuedAt = issuedAt;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Ticket ticket)) return false;
        return Objects.equals(ticketCode, ticket.ticketCode);
    }

    @Override
    public int hashCode() {
        return Objects.hash(ticketCode);
    }

    @Override
    public String toString() {
        return "Ticket{ticketCode='" + ticketCode + "', movieTitle='" + movieTitle
                + "', seatId='" + seatId + "', finalPrice=" + finalPrice + "}";
    }
}
