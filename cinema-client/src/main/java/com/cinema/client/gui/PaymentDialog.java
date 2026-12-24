package com.cinema.client.gui;

import com.cinema.client.controller.BookingController;
import com.cinema.client.controller.ClientEventListener;
import com.cinema.shared.enums.BookingStatus;
import com.cinema.shared.enums.PaymentMethod;
import com.cinema.shared.enums.SeatStatus;
import com.cinema.shared.model.Seat;
import com.cinema.shared.model.Showtime;
import com.cinema.shared.protocol.dto.BookingResultResponse;
import com.cinema.shared.protocol.dto.PaymentInitResponse;
import com.cinema.shared.protocol.dto.SeatUpdateEvent;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Desktop;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.math.BigDecimal;
import java.net.URI;
import java.util.List;

/** Hộp thoại thanh toán qua payOS (chuyển khoản ngân hàng bằng mã VietQR). */
public class PaymentDialog extends JDialog {

    private final MainFrame frame;
    private final BookingController controller;
    private final Showtime showtime;
    private final List<String> seatIds;

    private final JButton createButton = UiUtils.button("Tạo mã QR", UiUtils.SEAT_SELECTED);
    private final JButton openBrowserButton = UiUtils.button("Mở trang thanh toán", UiUtils.SUCCESS);
    private final JButton checkButton = UiUtils.button("Kiểm tra trạng thái", null);
    private final JButton cancelButton = UiUtils.button("Hủy đơn", UiUtils.DANGER);
    private final JLabel bookingInfo = new JLabel(" ");
    private final JLabel qrLabel = new JLabel("", JLabel.CENTER);

    private PaymentInitResponse pending;       // đơn đã tạo (chờ thanh toán)
    private BookingResultResponse result;      // kết quả cuối cùng (đã thanh toán)

    /** Nghe gói push BOOKING_COMPLETED / hết hạn trong lúc hộp thoại đang mở. */
    private final ClientEventListener pushListener = new ClientEventListener() {
        @Override
        public void onBookingCompleted(BookingResultResponse r) {
            SwingUtilities.invokeLater(() -> {
                if (pending != null && pending.getBookingId().equals(r.getBookingId())) {
                    finish(r);
                }
            });
        }

        @Override
        public void onHoldExpired() {
            SwingUtilities.invokeLater(() -> {
                if (pending != null && result == null && controller.isLastExpiredPaymentLink()) {
                    openBrowserButton.setEnabled(false);
                    bookingInfo.setText("<html>Mã đơn: <b>" + pending.getBookingId()
                            + "</b> — <font color='#F2C94C'>Đã hết hạn mã QR thanh toán.</font><br>"
                            + "Nếu bạn vừa chuyển khoản, hãy bấm <b>Kiểm tra trạng thái</b> để đối soát trong thời gian giữ ghế dự phòng.</html>");
                }
            });
        }

        @Override
        public void onSeatsUpdated(SeatUpdateEvent event) {
            SwingUtilities.invokeLater(() -> {
                if (pending == null || result != null || !showtime.getId().equals(event.getShowtimeId())) {
                    return;
                }
                boolean seatReleased = event.getUpdatedSeats().stream()
                        .anyMatch(s -> seatIds.contains(s.getSeatId()) && s.getStatus() == SeatStatus.AVAILABLE);
                if (seatReleased) {
                    openBrowserButton.setEnabled(false);
                    checkButton.setEnabled(false);
                    cancelButton.setEnabled(false);
                    bookingInfo.setText("<html>Mã đơn: <b>" + pending.getBookingId()
                            + "</b> — <font color='#EB5757'>Đã hết thời gian giữ ghế, ghế đã được nhả.</font></html>");
                }
            });
        }
    };

    public PaymentDialog(MainFrame owner, BookingController controller, Showtime showtime,
                         List<String> seatIds, BigDecimal total) {
        super(owner, "Thanh toán", true);
        this.frame = owner;
        this.controller = controller;
        this.showtime = showtime;
        this.seatIds = seatIds;

        JPanel summary = new JPanel(new GridLayout(0, 1, 0, 4));
        summary.add(UiUtils.header(showtime.getMovieTitle()));
        summary.add(new JLabel("Phòng: " + showtime.getRoomName() + "   |   Suất: "
                + UiUtils.dateTime(showtime.getStartTime())));
        summary.add(new JLabel("Ghế: " + String.join(", ", seatIds)));
        JLabel totalLabel = new JLabel("Tổng tiền: " + UiUtils.money(total));
        totalLabel.setFont(UiUtils.HEADER_FONT);
        summary.add(totalLabel);

        JPanel methodRow = new JPanel(new FlowLayout(FlowLayout.LEFT));
        methodRow.add(new JLabel("Phương thức: " + PaymentMethod.PAYOS.getDisplayName()));
        methodRow.add(createButton);
        summary.add(methodRow);
        summary.add(bookingInfo);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        actions.add(cancelButton);
        actions.add(checkButton);
        actions.add(openBrowserButton);

        JPanel content = UiUtils.padding(new JPanel(new BorderLayout(10, 10)), 16);
        content.add(summary, BorderLayout.NORTH);
        content.add(qrLabel, BorderLayout.CENTER);
        content.add(actions, BorderLayout.SOUTH);
        setContentPane(content);

        createButton.addActionListener(e -> createBooking());
        openBrowserButton.addActionListener(e -> openBrowser());
        checkButton.addActionListener(e -> checkStatus());
        cancelButton.addActionListener(e -> cancelBooking());

        setStep(false);
        controller.addListener(pushListener);
        // Bấm X khi đã tạo đơn mà chưa trả tiền -> hỏi người dùng xử lý đơn đang chờ
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosing(java.awt.event.WindowEvent e) {
                onCloseRequested();
            }
        });
        setSize(620, 560);
        setLocationRelativeTo(owner);
    }

    public BookingResultResponse getResult() {
        return result;
    }

    private void setStep(boolean bookingCreated) {
        createButton.setEnabled(!bookingCreated);
        openBrowserButton.setVisible(bookingCreated && pending.getPaymentUrl() != null);
        checkButton.setEnabled(bookingCreated);
        cancelButton.setEnabled(bookingCreated);
    }

    private void createBooking() {
        createButton.setEnabled(false);
        frame.call(this, "INIT_PAYMENT",
                () -> controller.initPayment(showtime.getId(), seatIds, null, PaymentMethod.PAYOS),
                res -> {
                    pending = res;
                    bookingInfo.setText("<html>Mã đơn: <b>" + res.getBookingId() + "</b> — Số tiền: <b>"
                            + UiUtils.money(res.getTotalAmount()) + "</b><br>Quét mã bằng app ngân hàng để chuyển khoản."
                            + " Vé sẽ tự hiện khi hệ thống nhận được tiền.</html>");
                    // qrData là chuỗi VietQR -> app ngân hàng quét được trực tiếp
                    String qrContent = res.getQrData() != null ? res.getQrData() : res.getPaymentUrl();
                    qrLabel.setIcon(UiUtils.qrIcon(qrContent, 240));
                    qrLabel.setText(qrLabel.getIcon() != null ? "" : "(không có mã QR)");
                    setStep(true);
                },
                err -> {
                    createButton.setEnabled(true);
                    UiUtils.showError(this, err);
                });
    }

    private void openBrowser() {
        try {
            Desktop.getDesktop().browse(new URI(pending.getPaymentUrl()));
        } catch (Exception e) {
            UiUtils.showInfo(this, "Không mở được trình duyệt. Hãy quét mã QR hoặc mở link:\n" + pending.getPaymentUrl());
        }
    }

    private void checkStatus() {
        frame.call(this, "CHECK_PAYMENT_STATUS", () -> controller.checkPaymentStatus(pending.getBookingId()), r -> {
            if (r.getStatus() == BookingStatus.PAID) {
                finish(r);
            } else {
                UiUtils.showInfo(this, "Trạng thái đơn: " + r.getStatus()
                        + (r.getMessage() != null ? "\n" + r.getMessage() : ""));
            }
        });
    }

    private void cancelBooking() {
        frame.call(this, "CANCEL_BOOKING", () -> controller.cancelBooking(pending.getBookingId()), ok -> {
            UiUtils.showInfo(this, ok ? "Đã hủy đơn " + pending.getBookingId() : "Không thể hủy đơn này");
            if (ok) {
                dispose();
            }
        });
    }

    /** Đóng hộp thoại khi đơn còn chờ thanh toán: hỏi Hủy đơn (nhả ghế) hay Để sau. */
    private void onCloseRequested() {
        if (pending == null || result != null) {
            dispose();
            return;
        }
        Object[] options = {"Hủy đơn & nhả ghế", "Để sau", "Quay lại"};
        int choice = JOptionPane.showOptionDialog(this,
                "Đơn " + pending.getBookingId() + " đang chờ thanh toán.\nBạn muốn làm gì?",
                "Đóng thanh toán", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE,
                null, options, options[1]);
        if (choice == 0) {
            cancelBooking();
        } else if (choice == 1) {
            dispose();
        }
    }

    private void finish(BookingResultResponse r) {
        this.result = r;
        dispose();
    }

    @Override
    public void dispose() {
        controller.removeListener(pushListener);
        super.dispose();
    }
}
