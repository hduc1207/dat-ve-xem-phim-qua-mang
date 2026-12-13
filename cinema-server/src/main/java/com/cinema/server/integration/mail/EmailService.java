package com.cinema.server.integration.mail;

import com.cinema.server.config.AppConfig;
import com.cinema.shared.model.Ticket;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.dto.BookingResultResponse;
import jakarta.mail.Authenticator;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.PasswordAuthentication;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.util.ByteArrayDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.UnsupportedEncodingException;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Properties;

/**
 * Gửi email hóa đơn và vé điện tử kèm ảnh mã QR nhúng inline qua SMTP (Jakarta Mail / Angus).
 */
public class EmailService {

    private static final Logger log = LoggerFactory.getLogger(EmailService.class);
    private static final DateTimeFormatter SHOWTIME_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private final AppConfig config;

    public EmailService(AppConfig config) {
        this.config = config;
    }

    public boolean isConfigured() {
        return !config.getSmtpUsername().isBlank() && !config.getSmtpAppPassword().isBlank();
    }

    public void sendBookingTickets(User customer, BookingResultResponse booking) {
        if (customer == null || customer.getEmail() == null || customer.getEmail().isBlank()) {
            return;
        }
        if (!isConfigured()) {
            log.info("Bỏ qua gửi email tới {} (chưa cấu hình SMTP_USERNAME / SMTP_APP_PASSWORD trong .env)",
                    customer.getEmail());
            return;
        }

        Properties props = new Properties();
        props.put("mail.smtp.host", config.getSmtpHost());
        props.put("mail.smtp.port", String.valueOf(config.getSmtpPort()));
        props.put("mail.smtp.auth", String.valueOf(config.isSmtpAuth()));
        props.put("mail.smtp.starttls.enable", String.valueOf(config.isSmtpStartTls()));

        Session session = Session.getInstance(props, new Authenticator() {
            @Override
            protected PasswordAuthentication getPasswordAuthentication() {
                return new PasswordAuthentication(config.getSmtpUsername(), config.getSmtpAppPassword());
            }
        });

        try {
            MimeMessage message = new MimeMessage(session);
            message.setFrom(new InternetAddress(config.getSmtpUsername(), config.getSmtpFromName(), "UTF-8"));
            message.setRecipients(Message.RecipientType.TO, InternetAddress.parse(customer.getEmail()));
            message.setSubject("[Cinema Ticket] Vé điện tử đơn #" + booking.getBookingId(), "UTF-8");

            MimeMultipart relatedMultipart = new MimeMultipart("related");

            MimeBodyPart htmlPart = new MimeBodyPart();
            htmlPart.setContent(buildHtmlBody(customer, booking), "text/html; charset=UTF-8");
            relatedMultipart.addBodyPart(htmlPart);

            List<Ticket> tickets = booking.getTickets();
            for (int i = 0; i < tickets.size(); i++) {
                Ticket ticket = tickets.get(i);
                byte[] qrPng = QrCodeGenerator.generatePng(ticket.getQrContent(), 220, 220);
                MimeBodyPart qrPart = new MimeBodyPart();
                qrPart.setDataHandler(new jakarta.activation.DataHandler(new ByteArrayDataSource(qrPng, "image/png")));
                qrPart.setHeader("Content-ID", "<ticket-qr-" + i + ">");
                qrPart.setDisposition(MimeBodyPart.INLINE);
                qrPart.setFileName(ticket.getTicketCode() + ".png");
                relatedMultipart.addBodyPart(qrPart);
            }

            message.setContent(relatedMultipart);
            Transport.send(message);
            log.info("Đã gửi vé điện tử QR tới {} (Đơn {})", customer.getEmail(), booking.getBookingId());
        } catch (MessagingException | UnsupportedEncodingException e) {
            log.error("Gửi email thất bại tới {}: {}", customer.getEmail(), e.getMessage());
        }
    }

    private String buildHtmlBody(User customer, BookingResultResponse booking) {
        StringBuilder rows = new StringBuilder();
        List<Ticket> tickets = booking.getTickets();
        for (int i = 0; i < tickets.size(); i++) {
            Ticket t = tickets.get(i);
            String showtimeStr = t.getShowtimeStart() != null ? SHOWTIME_FMT.format(t.getShowtimeStart()) : "";
            rows.append("""
                    <tr>
                        <td style="padding:10px;border:1px solid #ddd;">
                            <b>%s</b><br/>
                            Phim: %s<br/>
                            Phòng: %s | Suất: %s<br/>
                            Ghế: <b>%s</b> (%s) | Giá: %,.0f VND
                        </td>
                        <td style="padding:10px;border:1px solid #ddd;text-align:center;">
                            <img src="cid:ticket-qr-%d" width="140" height="140" alt="QR Vé"/>
                        </td>
                    </tr>
                    """.formatted(
                    t.getTicketCode(),
                    escapeHtml(t.getMovieTitle()),
                    escapeHtml(t.getRoomName()),
                    showtimeStr,
                    escapeHtml(t.getSeatId()),
                    t.getSeatType() != null ? t.getSeatType().getDisplayName() : "",
                    t.getFinalPrice(),
                    i
            ));
        }

        return """
                <!DOCTYPE html>
                <html lang="vi">
                <body style="font-family:Arial,sans-serif;color:#222;">
                    <h2>Xác nhận đặt vé xem phim thành công!</h2>
                    <p>Xin chào <b>%s</b>,</p>
                    <p>Mã đơn hàng: <b>%s</b> | Tổng thanh toán: <b>%,.0f VND</b></p>
                    <table style="border-collapse:collapse;width:100%%;max-width:650px;">
                        %s
                    </table>
                    <p style="color:#555;font-size:13px;">Vui lòng xuất trình mã QR tại quầy kiểm soát vé trước giờ chiếu.</p>
                </body>
                </html>
                """.formatted(
                escapeHtml(customer.getFullName()),
                escapeHtml(booking.getBookingId()),
                booking.getTotalAmount(),
                rows.toString()
        );
    }

    private String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
