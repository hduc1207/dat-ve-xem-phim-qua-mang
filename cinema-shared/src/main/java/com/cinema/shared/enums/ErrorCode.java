package com.cinema.shared.enums;

/**
 * Mã lỗi chuẩn hóa dùng chung giữa Server và Client.
 */
public enum ErrorCode {
    UNKNOWN_ERROR,
    INVALID_REQUEST,
    UNAUTHORIZED,
    SESSION_EXPIRED,
    AUTH_FAILED,
    EMAIL_ALREADY_EXISTS,
    RESOURCE_NOT_FOUND,
    TICKET_SOLD_OUT,
    SEAT_ALREADY_HELD,
    SEAT_HOLD_EXPIRED,
    BOOKING_INVALID_STATE,
    PAYMENT_FAILED,
    NETWORK_TIMEOUT,
    SERVER_ERROR
}
