package com.cinema.server.service;

import com.cinema.server.integration.mail.EmailService;
import com.cinema.server.integration.sms.SmsService;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.dto.BookingResultResponse;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Điều phối bất đồng bộ việc gửi Email QR và SMS sau khi chốt vé thành công,
 * đảm bảo không bao giờ giữ khóa synchronized hoặc làm treo luồng Socket.
 */
public class NotificationDispatcher implements AutoCloseable {

    private final EmailService emailService;
    private final SmsService smsService;
    private final ExecutorService executor;

    public NotificationDispatcher(EmailService emailService, SmsService smsService) {
        this.emailService = emailService;
        this.smsService = smsService;
        AtomicInteger counter = new AtomicInteger(1);
        this.executor = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "notification-worker-" + counter.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
    }

    public void dispatchBookingConfirmation(User customer, BookingResultResponse booking) {
        if (customer == null || booking == null) {
            return;
        }
        if (emailService != null) {
            executor.submit(() -> emailService.sendBookingTickets(customer, booking));
        }
        if (smsService != null) {
            executor.submit(() -> smsService.sendBookingConfirmation(customer, booking));
        }
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
