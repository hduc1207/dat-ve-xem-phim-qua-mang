package com.cinema.server;

import com.cinema.server.config.AppConfig;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppConfigTest {

    @Test
    void shouldLoadDefaultApplicationProperties() {
        AppConfig config = new AppConfig();

        assertEquals(8888, config.getServerPort());
        assertEquals(300, config.getSeatHoldDurationSeconds());
        assertEquals(300, config.getPaymentLinkTtlSeconds());
        assertEquals(30, config.getSessionReconnectGraceSeconds());
        assertTrue(config.isTlsEnabled());
        assertTrue(config.isDiscoveryEnabled());
        assertEquals(8889, config.getDiscoveryUdpPort());
        assertEquals("CinemaBookingDB", config.getDbName());
        assertTrue(config.getDbJdbcUrl().contains("databaseName=CinemaBookingDB"));
    }
}
