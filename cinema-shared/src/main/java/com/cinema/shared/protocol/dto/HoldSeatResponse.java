package com.cinema.shared.protocol.dto;

import com.cinema.shared.model.Seat;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Phản hồi từ Server khi giữ ghế thành công, kèm thời hạn hết giữ và tổng tiền dự kiến.
 */
public class HoldSeatResponse implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private String showtimeId;
    private List<Seat> heldSeats;
    private Instant holdExpiresAt;
    private BigDecimal totalAmount;

    public HoldSeatResponse() {
    }

    public HoldSeatResponse(String showtimeId, List<Seat> heldSeats,
                            Instant holdExpiresAt, BigDecimal totalAmount) {
        this.showtimeId = showtimeId;
        this.heldSeats = heldSeats != null ? new ArrayList<>(heldSeats) : Collections.emptyList();
        this.holdExpiresAt = holdExpiresAt;
        this.totalAmount = totalAmount;
    }

    public String getShowtimeId() {
        return showtimeId;
    }

    public void setShowtimeId(String showtimeId) {
        this.showtimeId = showtimeId;
    }

    public List<Seat> getHeldSeats() {
        return heldSeats;
    }

    public void setHeldSeats(List<Seat> heldSeats) {
        this.heldSeats = heldSeats != null ? new ArrayList<>(heldSeats) : Collections.emptyList();
    }

    public Instant getHoldExpiresAt() {
        return holdExpiresAt;
    }

    public void setHoldExpiresAt(Instant holdExpiresAt) {
        this.holdExpiresAt = holdExpiresAt;
    }

    public BigDecimal getTotalAmount() {
        return totalAmount;
    }

    public void setTotalAmount(BigDecimal totalAmount) {
        this.totalAmount = totalAmount;
    }
}
