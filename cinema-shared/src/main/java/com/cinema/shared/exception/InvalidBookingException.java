package com.cinema.shared.exception;

import com.cinema.shared.enums.ErrorCode;

import java.io.Serial;

/**
 * Ném ra khi dữ liệu đặt vé không hợp lệ hoặc trạng thái đơn hàng không cho phép thao tác.
 */
public class InvalidBookingException extends CinemaException {

    @Serial
    private static final long serialVersionUID = 1L;

    public InvalidBookingException(String message) {
        super(ErrorCode.INVALID_REQUEST, message);
    }

    public InvalidBookingException(ErrorCode errorCode, String message) {
        super(errorCode, message);
    }
}
