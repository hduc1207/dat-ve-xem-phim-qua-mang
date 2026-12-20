package com.cinema.shared.enums;

/** Phương thức thanh toán được hỗ trợ. */
public enum PaymentMethod {
    /** Chuyển khoản ngân hàng qua mã VietQR của payOS (https://payos.vn). */
    PAYOS("Chuyển khoản VietQR (payOS)");

    private final String displayName;

    PaymentMethod(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }

    public static PaymentMethod fromDatabase(String value) {
        if (value == null) {
            return null;
        }
        for (PaymentMethod m : values()) {
            if (m.name().equalsIgnoreCase(value.trim())) {
                return m;
            }
        }
        return null;
    }
}
