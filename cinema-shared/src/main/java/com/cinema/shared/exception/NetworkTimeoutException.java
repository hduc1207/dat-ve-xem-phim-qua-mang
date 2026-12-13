package com.cinema.shared.exception;

import com.cinema.shared.enums.ErrorCode;

import java.io.Serial;

/**
 * Ném ra khi yêu cầu gửi qua Socket quá thời gian chờ hoặc kết nối mạng bị gián đoạn.
 */
public class NetworkTimeoutException extends CinemaException {

    @Serial
    private static final long serialVersionUID = 1L;

    public NetworkTimeoutException(String message) {
        super(ErrorCode.NETWORK_TIMEOUT, message);
    }

    public NetworkTimeoutException(String message, Throwable cause) {
        super(ErrorCode.NETWORK_TIMEOUT, message, cause);
    }
}
