package com.cinema.shared.model;

import com.cinema.shared.enums.SeatStatus;
import com.cinema.shared.enums.SeatType;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * Thực thể ghế ngồi gắn liền với một suất chiếu cụ thể.
 */
public class Seat implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private String seatId; // Ví dụ: "B5"
    private String showtimeId;
    private String rowLabel; // Ví dụ: "B"
    private int rowIndex;
    private int colIndex;
    private SeatType type;
    private BigDecimal price;
    private SeatStatus status;
    private String heldByClientId;
    private Instant holdExpiresAt;

    public Seat() {
    }

    public Seat(String seatId, String showtimeId, String rowLabel, int rowIndex, int colIndex,
                SeatType type, BigDecimal price, SeatStatus status,
                String heldByClientId, Instant holdExpiresAt) {
        this.seatId = seatId;
        this.showtimeId = showtimeId;
        this.rowLabel = rowLabel;
        this.rowIndex = rowIndex;
        this.colIndex = colIndex;
        this.type = type;
        this.price = price;
        this.status = status;
        this.heldByClientId = heldByClientId;
        this.holdExpiresAt = holdExpiresAt;
    }

    /**
     * Copy constructor giúp tạo bản sao an toàn trước khi serialize gửi qua mạng.
     */
    public Seat(Seat other) {
        this(
                other.seatId,
                other.showtimeId,
                other.rowLabel,
                other.rowIndex,
                other.colIndex,
                other.type,
                other.price,
                other.status,
                other.heldByClientId,
                other.holdExpiresAt
        );
    }

    public String getSeatId() {
        return seatId;
    }

    public void setSeatId(String seatId) {
        this.seatId = seatId;
    }

    public String getShowtimeId() {
        return showtimeId;
    }

    public void setShowtimeId(String showtimeId) {
        this.showtimeId = showtimeId;
    }

    public String getRowLabel() {
        return rowLabel;
    }

    public void setRowLabel(String rowLabel) {
        this.rowLabel = rowLabel;
    }

    public int getRowIndex() {
        return rowIndex;
    }

    public void setRowIndex(int rowIndex) {
        this.rowIndex = rowIndex;
    }

    public int getColIndex() {
        return colIndex;
    }

    public void setColIndex(int colIndex) {
        this.colIndex = colIndex;
    }

    public SeatType getType() {
        return type;
    }

    public void setType(SeatType type) {
        this.type = type;
    }

    public BigDecimal getPrice() {
        return price;
    }

    public void setPrice(BigDecimal price) {
        this.price = price;
    }

    public SeatStatus getStatus() {
        return status;
    }

    public void setStatus(SeatStatus status) {
        this.status = status;
    }

    public String getHeldByClientId() {
        return heldByClientId;
    }

    public void setHeldByClientId(String heldByClientId) {
        this.heldByClientId = heldByClientId;
    }

    public Instant getHoldExpiresAt() {
        return holdExpiresAt;
    }

    public void setHoldExpiresAt(Instant holdExpiresAt) {
        this.holdExpiresAt = holdExpiresAt;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Seat seat)) return false;
        return Objects.equals(seatId, seat.seatId) && Objects.equals(showtimeId, seat.showtimeId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(seatId, showtimeId);
    }

    @Override
    public String toString() {
        return "Seat{seatId='" + seatId + "', showtimeId='" + showtimeId
                + "', status=" + status + ", type=" + type + ", price=" + price + "}";
    }
}
