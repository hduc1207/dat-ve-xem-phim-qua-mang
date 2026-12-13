package com.cinema.shared.exception;

import com.cinema.shared.enums.ErrorCode;

import java.io.Serial;
import java.util.List;

/**
 * Ném ra khi một hoặc nhiều ghế khách chọn đã bị người khác giữ hoặc đặt mất.
 */
public class TicketSoldOutException extends CinemaException {

    @Serial
    private static final long serialVersionUID = 1L;

    public TicketSoldOutException(String message) {
        super(ErrorCode.TICKET_SOLD_OUT, message);
    }

    public TicketSoldOutException(String message, List<String> conflictSeatIds) {
        super(ErrorCode.TICKET_SOLD_OUT, message, conflictSeatIds);
    }
}
