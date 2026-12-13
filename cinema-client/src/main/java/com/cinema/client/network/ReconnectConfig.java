package com.cinema.client.network;

/**
 * Cấu hình chiến lược tự động kết nối lại với độ trễ tăng dần theo cấp số nhân
 * (Exponential Backoff: 1s, 2s, 4s, ... - mục 2.3).
 */
public record ReconnectConfig(
        boolean enabled,
        int maxAttempts,
        long initialDelayMillis,
        double backoffMultiplier,
        long maxDelayMillis
) {
    public ReconnectConfig {
        maxAttempts = Math.max(1, maxAttempts);
        initialDelayMillis = Math.max(10L, initialDelayMillis);
        backoffMultiplier = Math.max(1.0, backoffMultiplier);
        maxDelayMillis = Math.max(initialDelayMillis, maxDelayMillis);
    }

    public static ReconnectConfig disabled() {
        return new ReconnectConfig(false, 1, 1_000L, 2.0, 1_000L);
    }

    public static ReconnectConfig defaultExponential() {
        return new ReconnectConfig(true, 5, 1_000L, 2.0, 16_000L);
    }

    public static ReconnectConfig of(long initialDelayMillis, long maxDelayMillis, int maxAttempts) {
        return new ReconnectConfig(true, maxAttempts, initialDelayMillis, 2.0, maxDelayMillis);
    }
}
