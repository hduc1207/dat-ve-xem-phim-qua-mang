package com.cinema.client.gui;

import com.cinema.client.controller.BookingController;
import com.cinema.shared.enums.BookingStatus;
import com.cinema.shared.protocol.dto.BookingSummary;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/** Hộp thoại "Đơn của tôi": liệt kê các đơn đã đặt (lệnh mới GET_MY_BOOKINGS), cho phép xem vé (CHECK_PAYMENT_STATUS) và hủy đơn đang chờ thanh toán (CANCEL_BOOKING). */
public class MyBookingsDialog extends JDialog {

    private static final String[] COLUMNS = {
            "Mã đơn", "Phim", "Phòng", "Suất chiếu", "Ghế", "Tổng tiền", "Thanh toán", "Trạng thái", "Ngày đặt"
    };
    private static final DateTimeFormatter CREATED_FMT =
            DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy").withZone(ZoneId.systemDefault());

    private final MainFrame frame;
    private final BookingController controller;
    private final DefaultTableModel tableModel = new DefaultTableModel(COLUMNS, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false; // bảng chỉ để xem
        }
    };
    private final JTable table = new JTable(tableModel);
    private List<BookingSummary> bookings = new ArrayList<>();

    public MyBookingsDialog(MainFrame owner, BookingController controller) {
        super(owner, "Đơn của tôi", true);
        this.frame = owner;
        this.controller = controller;

        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowHeight(28);

        JButton refresh = new JButton("Làm mới");
        JButton viewTickets = UiUtils.button("Xem vé", UiUtils.SEAT_SELECTED);
        JButton cancel = UiUtils.button("Hủy đơn", UiUtils.DANGER);
        JButton close = new JButton("Đóng");
        refresh.addActionListener(e -> load());
        viewTickets.addActionListener(e -> viewTickets());
        cancel.addActionListener(e -> cancelSelected());
        close.addActionListener(e -> dispose());

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(refresh);
        buttons.add(cancel);
        buttons.add(viewTickets);
        buttons.add(close);

        JPanel content = UiUtils.padding(new JPanel(new BorderLayout(0, 10)), 12);
        content.add(UiUtils.header("Lịch sử đặt vé"), BorderLayout.NORTH);
        content.add(new JScrollPane(table), BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        setContentPane(content);

        setSize(1050, 480);
        setLocationRelativeTo(owner);
        load();
    }

    private void load() {
        frame.call(this, "GET_MY_BOOKINGS", controller::getMyBookings, list -> {
            bookings = list;
            tableModel.setRowCount(0);
            for (BookingSummary b : list) {
                tableModel.addRow(new Object[]{
                        b.getBookingId(),
                        b.getMovieTitle(),
                        b.getRoomName(),
                        UiUtils.dateTime(b.getShowtimeStart()),
                        b.getSeatIds(),
                        UiUtils.money(b.getTotalAmount()),
                        b.getPaymentMethod() != null ? b.getPaymentMethod().getDisplayName() : "Phương thức cũ",
                        statusText(b.getStatus()),
                        b.getCreatedAt() != null ? CREATED_FMT.format(b.getCreatedAt()) : ""
                });
            }
        });
    }

    private BookingSummary selected() {
        int row = table.getSelectedRow();
        if (row < 0) {
            UiUtils.showInfo(this, "Hãy chọn 1 đơn trong bảng.");
            return null;
        }
        return bookings.get(table.convertRowIndexToModel(row));
    }

    private void viewTickets() {
        BookingSummary b = selected();
        if (b == null) {
            return;
        }
        frame.call(this, "CHECK_PAYMENT_STATUS", () -> controller.checkPaymentStatus(b.getBookingId()),
                result -> new TicketDialog(this, result).setVisible(true));
    }

    private void cancelSelected() {
        BookingSummary b = selected();
        if (b == null) {
            return;
        }
        if (b.getStatus() != BookingStatus.PENDING_PAYMENT) {
            UiUtils.showInfo(this, "Chỉ hủy được đơn đang chờ thanh toán.");
            return;
        }
        int answer = JOptionPane.showConfirmDialog(this, "Hủy đơn " + b.getBookingId() + "?",
                "Xác nhận", JOptionPane.YES_NO_OPTION);
        if (answer != JOptionPane.YES_OPTION) {
            return;
        }
        frame.call(this, "CANCEL_BOOKING", () -> controller.cancelBooking(b.getBookingId()), ok -> {
            UiUtils.showInfo(this, ok ? "Đã hủy đơn." : "Không thể hủy đơn này.");
            load();
        });
    }

    private static String statusText(BookingStatus status) {
        return switch (status) {
            case PENDING_PAYMENT -> "Chờ thanh toán";
            case PAID -> "Đã thanh toán";
            case PAID_EXPIRED -> "Trả tiền sau khi hết hạn";
            case CANCELLED -> "Đã hủy";
            case EXPIRED -> "Hết hạn";
            case FAILED -> "Thất bại";
        };
    }
}
