package com.cinema.client.controller;

import com.cinema.shared.model.User;
import com.cinema.shared.protocol.dto.BookingResultResponse;
import com.cinema.shared.protocol.dto.SeatUpdateEvent;

/**
 * Giao diện lắng nghe sự kiện từ BookingController để cập nhật GUI Client (Swing/JavaFX).
 */
public interface ClientEventListener {

    default void onConnected(String clientId, int holdDurationSeconds) {}

    default void onDisconnected(String reason) {}

    default void onReconnecting(int attempt, int maxAttempts, long delayMillis) {}

    default void onReconnected(String clientId, User restoredUser) {}

    default void onSessionExpired(String reason) {}

    default void onReconnectFailed(String reason) {}

    default void onSeatsUpdated(SeatUpdateEvent event) {}

    default void onBookingCompleted(BookingResultResponse result) {}

    default void onHoldCountdownTick(long remainingSeconds) {}

    default void onHoldExpired() {}
}
