package com.cinema.shared.enums;

/** Định nghĩa các loại thông điệp giao tiếp giữa Client và Server qua TCP Socket. */
public enum MessageType {
    // Xác thực người dùng & khôi phục phiên
    REGISTER,
    LOGIN,
    LOGOUT,
    RESUME_SESSION,
    FORGOT_PASSWORD,
    RESET_PASSWORD,

    // Tra cứu thông tin
    GET_MOVIES,
    GET_SHOWTIMES,
    GET_SEATS,

    // Nghiệp vụ giữ ghế & đặt vé 2 bước
    HOLD_SEATS,
    RELEASE_SEATS,
    INIT_PAYMENT,
    CHECK_PAYMENT_STATUS,
    CANCEL_BOOKING,
    GET_MY_BOOKINGS,

    // Gói tin Server chủ động đẩy xuống Client (Server Push)
    WELCOME,
    SEAT_UPDATED,
    BOOKING_COMPLETED,

    // Gói tin hệ thống
    PING,
    PONG,
    DISCONNECT
}
