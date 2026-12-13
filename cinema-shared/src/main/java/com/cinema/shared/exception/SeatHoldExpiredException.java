package com.cinema.shared.exception;

import com.cinema.shared.enums.ErrorCode;

import java.io.Serial;
import java.util.List;

/**
 * Ném ra khi thời gian tạm giữ ghế (TTL) đã hết hoặc ghế không còn thuộc quyền giữ của khách.
 */
public class SeatHoldExpiredException extends CinemaException {

    @Serial
    private static final long serialVersionUID = 1L;

    public SeatHoldExpiredException(String message) {
        super(ErrorCode.SEAT_HOLD_EXPIRED, message);
    }

    public SeatHoldExpiredException(String message, List<String> expiredSeatIds) {
        super(ErrorCode.SEAT_HOLD_EXPIRED, message, expiredSeatIds);
    }
}
