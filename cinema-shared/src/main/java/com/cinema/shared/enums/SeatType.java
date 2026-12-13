package com.cinema.shared.enums;

/**
 * Phân loại hạng ghế trong phòng chiếu.
 */
public enum SeatType {
    STANDARD("Ghế thường", 1.0),
    VIP("Ghế VIP", 1.25),
    COUPLE("Ghế đôi", 2.0);

    private final String displayName;
    private final double priceMultiplier;

    SeatType(String displayName, double priceMultiplier) {
        this.displayName = displayName;
        this.priceMultiplier = priceMultiplier;
    }

    public String getDisplayName() {
        return displayName;
    }

    public double getPriceMultiplier() {
        return priceMultiplier;
    }
}
