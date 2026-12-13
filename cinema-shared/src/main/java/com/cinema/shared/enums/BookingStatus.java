package com.cinema.shared.enums;

/**
 * Trạng thái vòng đời của một đơn đặt vé.
 */
public enum BookingStatus {
    PENDING_PAYMENT,
    PAID,
    PAID_EXPIRED,
    CANCELLED,
    EXPIRED,
    FAILED
}
