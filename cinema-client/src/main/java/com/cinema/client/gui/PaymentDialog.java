package com.cinema.client.gui;

import com.cinema.client.controller.BookingController;
import com.cinema.client.controller.ClientEventListener;
import com.cinema.shared.enums.BookingStatus;
import com.cinema.shared.enums.PaymentMethod;
import com.cinema.shared.model.Showtime;
import com.cinema.shared.protocol.dto.BookingResultResponse;
import com.cinema.shared.protocol.dto.PaymentInitResponse;

import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.math.BigDecimal;
import java.net.URI;
import java.util.List;

/**
 * Hộp thoại thanh toán.
 *
 * 1. Chọn phương thức (MOCK / VNPay / MoMo) -> "Tạo đơn"  (gửi INIT_PAYMENT, Server tạo đơn PENDING_PAYMENT)
 * 2a. MOCK: bấm "Xác nhận thanh toán" (CONFIRM_PAYMENT) -> nhận vé ngay.
 * 2b. VNPay/MoMo: mở trang thanh toán trên trình duyệt; khi cổng thanh toán báo về Server,
 *     Server sẽ đẩy gói BOOKING_COMPLETED xuống -> hộp thoại tự đóng và hiện vé.
 *     Có thể bấm "Kiểm tra trạng thái" (CHECK_PAYMENT_STATUS) để hỏi chủ động.
 */
public class PaymentDialog extends JDialog {

    private final MainFrame frame;
    private final BookingController controller;
    private final Showtime showtime;
    private final List<String> seatIds;

    private final JComboBox<PaymentMethod> methodBox = new JComboBox<>(PaymentMethod.values());
    private final JButton createButton = UiUtils.button("Tạo đơn", UiUtils.SEAT_SELECTED);
    private final JButton confirmButton = UiUtils.button("Xác nhận thanh toán (giả lập)", UiUtils.SUCCESS);
    private final JButton openBrowserButton = UiUtils.button("Mở trang thanh toán", UiUtils.SUCCESS);
    private final JButton checkButton = UiUtils.button("Kiểm tra trạng thái", null);
    private final JButton cancelButton = UiUtils.button("Hủy đơn", UiUtils.DANGER);
    private final JLabel bookingInfo = new JLabel(" ");
    private final JLabel qrLabel = new JLabel("", JLabel.CENTER);

    private PaymentInitResponse pending;       // đơn đã tạo (chờ thanh toán)
    private BookingResultResponse result;      // kết quả cuối cùng (đã thanh toán)

    /** Nghe gói push BOOKING_COMPLETED trong lúc hộp thoại đang mở (dùng cho VNPay/MoMo). */
    private final ClientEventListener pushListener = new ClientEventListener() {
        @Override
        public void onBookingCompleted(BookingResultResponse r) {
            SwingUtilities.invokeLater(() -> {
                if (pending != null && pending.getBookingId().equals(r.getBookingId())) {
                    finish(r);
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

        methodBox.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean selected, boolean focus) {
                super.getListCellRendererComponent(list, value, index, selected, focus);
                setText(((PaymentMethod) value).getDisplayName());
                return this;
            }
        });

        JPanel summary = new JPanel(new GridLayout(0, 1, 0, 4));
        summary.add(UiUtils.header(showtime.getMovieTitle()));
        summary.add(new JLabel("Phòng: " + showtime.getRoomName() + "   |   Suất: "
                + UiUtils.dateTime(showtime.getStartTime())));
        summary.add(new JLabel("Ghế: " + String.join(", ", seatIds)));
        JLabel totalLabel = new JLabel("Tổng tiền: " + UiUtils.money(total));
        totalLabel.setFont(UiUtils.HEADER_FONT);
        summary.add(totalLabel);

        JPanel methodRow = new JPanel(new FlowLayout(FlowLayout.LEFT));
        methodRow.add(new JLabel("Phương thức:"));
        methodRow.add(methodBox);
        methodRow.add(createButton);
        summary.add(methodRow);
        summary.add(bookingInfo);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        actions.add(cancelButton);
        actions.add(checkButton);
        actions.add(openBrowserButton);
        actions.add(confirmButton);

        JPanel content = UiUtils.padding(new JPanel(new BorderLayout(10, 10)), 16);
        content.add(summary, BorderLayout.NORTH);
        content.add(qrLabel, BorderLayout.CENTER);
        content.add(actions, BorderLayout.SOUTH);
        setContentPane(content);

        createButton.addActionListener(e -> createBooking());
        confirmButton.addActionListener(e -> confirmMock());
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

    /** Kết quả thanh toán (null nếu người dùng đóng/hủy mà chưa trả tiền). */
    public BookingResultResponse getResult() {
        return result;
    }

    /** Bật/tắt nút theo bước: chưa tạo đơn / đã tạo đơn. */
    private void setStep(boolean bookingCreated) {
        methodBox.setEnabled(!bookingCreated);
        createButton.setEnabled(!bookingCreated);
        boolean mock = bookingCreated && pending.getPaymentMethod() == PaymentMethod.MOCK;
        confirmButton.setVisible(mock);
        openBrowserButton.setVisible(bookingCreated && !mock);
        checkButton.setEnabled(bookingCreated);
        cancelButton.setEnabled(bookingCreated);
    }

    private void createBooking() {
        PaymentMethod method = (PaymentMethod) methodBox.getSelectedItem();
        createButton.setEnabled(false);
        frame.call(this, "INIT_PAYMENT",
                () -> controller.initPayment(showtime.getId(), seatIds, null, method),
                res -> {
                    pending = res;
                    bookingInfo.setText("<html>Mã đơn: <b>" + res.getBookingId() + "</b> — Số tiền: <b>"
                            + UiUtils.money(res.getTotalAmount()) + "</b> — Trạng thái: chờ thanh toán</html>");
                    String qrContent = res.getPaymentUrl() != null ? res.getPaymentUrl() : res.getQrData();
                    qrLabel.setIcon(UiUtils.qrIcon(qrContent, 240));
                    qrLabel.setText(qrLabel.getIcon() != null ? "" : "(không có mã QR)");
                    setStep(true);
                },
                err -> {
                    createButton.setEnabled(true);
                    UiUtils.showError(this, err);
                });
    }

    private void confirmMock() {
        confirmButton.setEnabled(false);
        frame.call(this, "CONFIRM_PAYMENT", () -> controller.confirmMockPayment(pending.getBookingId()), this::finish,
                err -> {
                    confirmButton.setEnabled(true);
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

    /**
     * Đóng hộp thoại khi đơn còn chờ thanh toán: hỏi Hủy đơn (nhả ghế) hay Để sau.
     * "Để sau": đơn vẫn giữ nguyên; bấm "Thanh toán" lại thì Server trả về CHÍNH đơn này
     * (không tạo đơn trùng — xem sửa lỗi #1 ở BookingService.initPayment).
     */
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
