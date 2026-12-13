package com.cinema.shared.protocol;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Định nghĩa khuôn dạng gói tin UDP tìm Server trong mạng LAN (mục 3.5):
 * <ul>
 *     <li>Request (Client broadcast): {@code CINEMA_DISCOVER_V1|<nonce>}</li>
 *     <li>Response (Server unicast): {@code CINEMA_SERVER_V1|<nonce>|<tcpPort>|<tlsEnabled>|<serverName>}</li>
 * </ul>
 */
public final class DiscoveryProtocol {

    public static final int DEFAULT_DISCOVERY_PORT = 8889;
    public static final int MAX_PACKET_BYTES = 512;
    public static final String REQUEST_PREFIX = "CINEMA_DISCOVER_V1";
    public static final String RESPONSE_PREFIX = "CINEMA_SERVER_V1";

    public record DiscoverRequest(String nonce) {
    }

    public record DiscoveredServer(
            String host,
            int tcpPort,
            boolean tlsEnabled,
            String serverName,
            long rttMillis
    ) {
        @Override
        public String toString() {
            return String.format("%s (%s:%d, TLS=%s, RTT=%dms)",
                    serverName, host, tcpPort, tlsEnabled ? "ON" : "OFF", rttMillis);
        }
    }

    private DiscoveryProtocol() {
    }

    public static byte[] buildDiscoverRequest(String nonce) {
        String safeNonce = sanitizeField(nonce, "NONCE");
        String payload = REQUEST_PREFIX + "|" + safeNonce;
        return payload.getBytes(StandardCharsets.UTF_8);
    }

    public static DiscoverRequest parseDiscoverRequest(byte[] data, int length) {
        if (data == null || length <= 0 || length > MAX_PACKET_BYTES) {
            return null;
        }
        String raw = new String(data, 0, length, StandardCharsets.UTF_8).trim();
        if (raw.equals(REQUEST_PREFIX)) {
            return new DiscoverRequest("");
        }
        if (!raw.startsWith(REQUEST_PREFIX + "|")) {
            return null;
        }
        String nonce = raw.substring((REQUEST_PREFIX + "|").length()).trim();
        if (nonce.isEmpty() || nonce.length() > 64 || containsControlOrPipe(nonce)) {
            return null;
        }
        return new DiscoverRequest(nonce);
    }

    public static byte[] buildOfferResponse(String nonce, int tcpPort, boolean tlsEnabled, String serverName) {
        if (tcpPort < 1 || tcpPort > 65535) {
            throw new IllegalArgumentException("Cổng TCP không hợp lệ: " + tcpPort);
        }
        String safeNonce = sanitizeField(nonce, "");
        String safeName = sanitizeField(serverName, "Cinema Booking Server");
        String payload = RESPONSE_PREFIX + "|" + safeNonce + "|" + tcpPort + "|" + tlsEnabled + "|" + safeName;
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_PACKET_BYTES) {
            throw new IllegalArgumentException("Gói phản hồi UDP vượt quá " + MAX_PACKET_BYTES + " bytes");
        }
        return bytes;
    }

    public static DiscoveredServer parseOfferResponse(byte[] data,
                                                      int length,
                                                      String expectedNonce,
                                                      String sourceHost,
                                                      long rttMillis) {
        if (data == null || length <= 0 || length > MAX_PACKET_BYTES || sourceHost == null || sourceHost.isBlank()) {
            return null;
        }
        String raw = new String(data, 0, length, StandardCharsets.UTF_8).trim();
        String[] parts = raw.split("\\|", 5);
        if (parts.length < 5 || !RESPONSE_PREFIX.equals(parts[0])) {
            return null;
        }
        String nonce = parts[1].trim();
        if (expectedNonce != null && !expectedNonce.isBlank() && !Objects.equals(expectedNonce, nonce)) {
            return null;
        }
        int tcpPort;
        try {
            tcpPort = Integer.parseInt(parts[2].trim());
        } catch (NumberFormatException e) {
            return null;
        }
        if (tcpPort < 1 || tcpPort > 65535) {
            return null;
        }
        boolean tlsEnabled = Boolean.parseBoolean(parts[3].trim());
        String serverName = parts[4].trim();
        if (serverName.isEmpty()) {
            serverName = "Cinema Booking Server";
        }
        return new DiscoveredServer(sourceHost.trim(), tcpPort, tlsEnabled, serverName, Math.max(0L, rttMillis));
    }

    private static String sanitizeField(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String cleaned = value.replace('|', '-').replace('\r', ' ').replace('\n', ' ').trim();
        return cleaned.isEmpty() ? fallback : cleaned;
    }

    private static boolean containsControlOrPipe(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '|' || c < 0x20) {
                return true;
            }
        }
        return false;
    }
}
