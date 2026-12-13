package com.cinema.shared.protocol.dto;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * Ảnh chụp thống kê hệ thống theo thời gian thực phục vụ Server Dashboard.
 */
public class ServerStatsSnapshot implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private int onlineClients;
    private long totalTicketsSold;
    private BigDecimal totalRevenue;
    private Instant capturedAt;

    public ServerStatsSnapshot() {
    }

    public ServerStatsSnapshot(int onlineClients, long totalTicketsSold, BigDecimal totalRevenue) {
        this.onlineClients = onlineClients;
        this.totalTicketsSold = totalTicketsSold;
        this.totalRevenue = totalRevenue;
        this.capturedAt = Instant.now();
    }

    public int getOnlineClients() {
        return onlineClients;
    }

    public void setOnlineClients(int onlineClients) {
        this.onlineClients = onlineClients;
    }

    public long getTotalTicketsSold() {
        return totalTicketsSold;
    }

    public void setTotalTicketsSold(long totalTicketsSold) {
        this.totalTicketsSold = totalTicketsSold;
    }

    public BigDecimal getTotalRevenue() {
        return totalRevenue;
    }

    public void setTotalRevenue(BigDecimal totalRevenue) {
        this.totalRevenue = totalRevenue;
    }

    public Instant getCapturedAt() {
        return capturedAt;
    }

    public void setCapturedAt(Instant capturedAt) {
        this.capturedAt = capturedAt;
    }
}
