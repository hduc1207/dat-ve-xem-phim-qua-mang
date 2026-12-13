package com.cinema.shared.protocol.dto;

import java.io.Serial;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Yêu cầu tạm giữ một hoặc nhiều ghế trong một suất chiếu (bước 1 của luồng đặt vé).
 */
public class HoldSeatRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private String showtimeId;
    private List<String> seatIds;

    public HoldSeatRequest() {
    }

    public HoldSeatRequest(String showtimeId, List<String> seatIds) {
        this.showtimeId = showtimeId;
        this.seatIds = seatIds != null ? new ArrayList<>(seatIds) : Collections.emptyList();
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
}
