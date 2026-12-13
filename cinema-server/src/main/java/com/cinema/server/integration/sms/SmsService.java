package com.cinema.server.integration.sms;

import com.cinema.shared.model.User;
import com.cinema.shared.protocol.dto.BookingResultResponse;

/**
 * Giao diện gửi tin nhắn SMS xác nhận lịch trình đặt vé.
 */
public interface SmsService {

    boolean isConfigured();

    void sendBookingConfirmation(User customer, BookingResultResponse booking);
}
