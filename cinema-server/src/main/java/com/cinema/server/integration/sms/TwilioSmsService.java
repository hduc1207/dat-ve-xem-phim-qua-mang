package com.cinema.server.integration.sms;

import com.cinema.server.config.AppConfig;
import com.cinema.shared.model.Ticket;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.dto.BookingResultResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.stream.Collectors;

/** Gửi SMS xác nhận vé qua Twilio REST API bằng java.net.http.HttpClient. */
public class TwilioSmsService implements SmsService {

    private static final Logger log = LoggerFactory.getLogger(TwilioSmsService.class);

    private final AppConfig config;
    private final HttpClient httpClient;

    public TwilioSmsService(AppConfig config) {
        this.config = config;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    public boolean isConfigured() {
        return !config.getTwilioAccountSid().isBlank()
                && !config.getTwilioAuthToken().isBlank()
                && !config.getTwilioFromNumber().isBlank();
    }

    @Override
    public void sendBookingConfirmation(User customer, BookingResultResponse booking) {
        if (customer == null || customer.getPhone() == null || customer.getPhone().isBlank()) {
            return;
        }

        String seats = booking.getTickets().stream()
                .map(Ticket::getSeatId)
                .collect(Collectors.joining(", "));
        String movieTitle = booking.getTickets().isEmpty() ? "Phim" : booking.getTickets().get(0).getMovieTitle();
        String smsBody = String.format(
                "[Cinema] Dat ve thanh cong! Ma don: %s | Phim: %s | Ghe: %s | Tong: %,.0f VND.",
                booking.getBookingId(), movieTitle, seats, booking.getTotalAmount()
        );

        String toPhone = normalizeVietnamPhone(customer.getPhone());
        if (!isConfigured()) {
            log.info("[MockFallback] Sẽ gửi SMS tới {}: {}", toPhone, smsBody);
            return;
        }

        try {
            String sid = config.getTwilioAccountSid();
            String token = config.getTwilioAuthToken();
            String authHeader = "Basic " + Base64.getEncoder()
                    .encodeToString((sid + ":" + token).getBytes(StandardCharsets.UTF_8));

            String formBody = "To=" + urlEncode(toPhone)
                    + "&From=" + urlEncode(config.getTwilioFromNumber())
                    + "&Body=" + urlEncode(smsBody);

            String endpoint = "https://api.twilio.com/2010-04-01/Accounts/" + sid + "/Messages.json";
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", authHeader)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(formBody, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                log.info("Đã gửi SMS tới {} (Đơn {})", toPhone, booking.getBookingId());
            } else {
                log.error("Twilio trả về HTTP {}: {}", response.statusCode(), response.body());
            }
        } catch (Exception e) {
            log.error("Lỗi gửi SMS tới {}: {}", toPhone, e.getMessage());
        }
    }

    private String normalizeVietnamPhone(String rawPhone) {
        String cleaned = rawPhone.trim().replaceAll("[\\s.-]+", "");
        if (cleaned.startsWith("+840")) {
            return "+84" + cleaned.substring(4);
        }
        if (cleaned.startsWith("840")) {
            return "+84" + cleaned.substring(3);
        }
        if (cleaned.startsWith("84") && cleaned.length() >= 11) {
            return "+" + cleaned;
        }
        if (cleaned.startsWith("0")) {
            return "+84" + cleaned.substring(1);
        }
        return cleaned;
    }

    private String urlEncode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
