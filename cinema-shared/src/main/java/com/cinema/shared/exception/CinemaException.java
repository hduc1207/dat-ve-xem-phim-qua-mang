package com.cinema.shared.exception;

import com.cinema.shared.enums.ErrorCode;

import java.io.Serial;
import java.util.Collections;
import java.util.List;

/**
 * Ngoại lệ gốc cho toàn bộ hệ thống đặt vé, gắn kèm ErrorCode chuẩn hóa.
 */
public class CinemaException extends Exception {

    @Serial
    private static final long serialVersionUID = 1L;

    private final ErrorCode errorCode;
    private final List<String> affectedSeatIds;

    public CinemaException(ErrorCode errorCode, String message) {
        this(errorCode, message, Collections.emptyList(), null);
    }

    public CinemaException(ErrorCode errorCode, String message, List<String> affectedSeatIds) {
        this(errorCode, message, affectedSeatIds, null);
    }

    public CinemaException(ErrorCode errorCode, String message, Throwable cause) {
        this(errorCode, message, Collections.emptyList(), cause);
    }

    public CinemaException(ErrorCode errorCode, String message, List<String> affectedSeatIds, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode != null ? errorCode : ErrorCode.UNKNOWN_ERROR;
        this.affectedSeatIds = affectedSeatIds != null
                ? List.copyOf(affectedSeatIds)
                : Collections.emptyList();
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }

    public List<String> getAffectedSeatIds() {
        return affectedSeatIds;
    }
}
