package com.cinema.shared.enums;

/**
 * Trạng thái của một ghế trong một suất chiếu cụ thể.
 */
public enum SeatStatus {
    /** Ghế còn trống, có thể chọn giữ. */
    AVAILABLE,
    /** Ghế đang được một khách hàng tạm giữ để chờ thanh toán. */
    HOLDING,
    /** Ghế đã thanh toán và xuất vé thành công. */
    BOOKED
}
