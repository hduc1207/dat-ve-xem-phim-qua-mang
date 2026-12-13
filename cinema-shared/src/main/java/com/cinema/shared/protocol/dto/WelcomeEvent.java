package com.cinema.shared.protocol.dto;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;

/**
 * Gói tin chào mừng Server gửi ngay khi Client kết nối thành công,
 * giúp Client biết chính xác clientId của mình để nhận diện ghế mình đang giữ.
 */
public class WelcomeEvent implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private String clientId;
    private int holdDurationSeconds;
    private Instant serverTime;

    public WelcomeEvent() {
    }

    public WelcomeEvent(String clientId, int holdDurationSeconds) {
        this.clientId = clientId;
        this.holdDurationSeconds = holdDurationSeconds;
        this.serverTime = Instant.now();
    }

    public String getClientId() {
        return clientId;
    }

    public void setClientId(String clientId) {
        this.clientId = clientId;
    }

    public int getHoldDurationSeconds() {
        return holdDurationSeconds;
    }

    public void setHoldDurationSeconds(int holdDurationSeconds) {
        this.holdDurationSeconds = holdDurationSeconds;
    }

    public Instant getServerTime() {
        return serverTime;
    }

    public void setServerTime(Instant serverTime) {
        this.serverTime = serverTime;
    }
}
