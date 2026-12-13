package com.cinema.shared.protocol.dto;

import java.io.Serial;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Yêu cầu trả lại các ghế đang tạm giữ (khi khách bỏ chọn hoặc hủy thanh toán).
 */
public class ReleaseSeatRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private String showtimeId;
    private List<String> seatIds;

    public ReleaseSeatRequest() {
    }

    public ReleaseSeatRequest(String showtimeId, List<String> seatIds) {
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
