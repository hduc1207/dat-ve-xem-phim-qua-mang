package com.cinema.shared.protocol.dto;

import com.cinema.shared.model.Seat;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Sự kiện Server chủ động broadcast xuống các Client khi trạng thái ghế thay đổi.
 */
public class SeatUpdateEvent implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private String showtimeId;
    private List<Seat> updatedSeats;
    private Instant occurredAt;

    public SeatUpdateEvent() {
    }

    public SeatUpdateEvent(String showtimeId, List<Seat> updatedSeats) {
        this.showtimeId = showtimeId;
        this.updatedSeats = updatedSeats != null ? new ArrayList<>(updatedSeats) : Collections.emptyList();
        this.occurredAt = Instant.now();
    }

    public String getShowtimeId() {
        return showtimeId;
    }

    public void setShowtimeId(String showtimeId) {
        this.showtimeId = showtimeId;
    }

    public List<Seat> getUpdatedSeats() {
        return updatedSeats;
    }

    public void setUpdatedSeats(List<Seat> updatedSeats) {
        this.updatedSeats = updatedSeats != null ? new ArrayList<>(updatedSeats) : Collections.emptyList();
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public void setOccurredAt(Instant occurredAt) {
        this.occurredAt = occurredAt;
    }
}
