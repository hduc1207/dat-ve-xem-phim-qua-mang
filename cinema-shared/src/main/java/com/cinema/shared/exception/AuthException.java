package com.cinema.shared.exception;

import com.cinema.shared.enums.ErrorCode;

import java.io.Serial;

/**
 * Ném ra khi đăng nhập thất bại, email đã tồn tại hoặc chưa xác thực phiên làm việc.
 */
public class AuthException extends CinemaException {

    @Serial
    private static final long serialVersionUID = 1L;

    public AuthException(ErrorCode errorCode, String message) {
        super(errorCode, message);
    }
}
