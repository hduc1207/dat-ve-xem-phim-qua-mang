package com.cinema.shared.enums;

/**
 * Phương thức thanh toán được hỗ trợ.
 */
public enum PaymentMethod {
    VNPAY("VNPay Sandbox"),
    MOMO("Ví MoMo Sandbox"),
    MOCK("Thanh toán giả lập (Demo)");

    private final String displayName;

    PaymentMethod(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
