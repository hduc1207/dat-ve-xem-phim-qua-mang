package com.cinema.server.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Tác vụ chạy định kỳ ở nền để thu hồi các ghế HOLDING đã quá thời gian giữ chỗ.
 */
public class SeatHoldExpirationTask implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(SeatHoldExpirationTask.class);

    private final TicketManager ticketManager;
    private final long intervalMillis;
    private final ScheduledExecutorService scheduler;

    public SeatHoldExpirationTask(TicketManager ticketManager, int intervalSeconds) {
        this(ticketManager, Math.max(1, intervalSeconds) * 1000L);
    }

    public SeatHoldExpirationTask(TicketManager ticketManager, long intervalMillis) {
        this.ticketManager = ticketManager;
        this.intervalMillis = Math.max(100L, intervalMillis);
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "seat-hold-expiration-task");
            t.setDaemon(true);
            return t;
        });
    }

    public void start() {
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                int released = ticketManager.releaseExpiredHolds();
                if (released > 0) {
                    log.info("Đã giải phóng {} ghế hết hạn giữ.", released);
                }
            } catch (Exception e) {
                log.error("Lỗi không mong muốn khi quét ghế hết hạn", e);
            }
        }, intervalMillis, intervalMillis, TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}
