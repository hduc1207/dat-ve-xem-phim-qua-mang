package com.cinema.client.gui;

import com.cinema.shared.model.Ticket;
import com.cinema.shared.protocol.dto.BookingResultResponse;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.Window;
import java.util.List;

/**
 * Hộp thoại hiển thị vé điện tử sau khi thanh toán thành công.
 * Mỗi vé là 1 "thẻ" gồm mã QR (soát vé ở rạp) và thông tin suất chiếu/ghế.
 */
public class TicketDialog extends JDialog {

    public TicketDialog(Window owner, BookingResultResponse result) {
        super(owner, "Vé của bạn - Đơn " + result.getBookingId(), ModalityType.APPLICATION_MODAL);

        JLabel header = new JLabel("<html><h2>Đặt vé thành công!</h2>Mã đơn: <b>" + result.getBookingId()
                + "</b> — Trạng thái: <b>" + result.getStatus() + "</b> — Tổng tiền: <b>"
                + UiUtils.money(result.getTotalAmount()) + "</b></html>");

        JPanel list = new JPanel();
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        List<Ticket> tickets = result.getTickets() != null ? result.getTickets() : List.of();
        if (tickets.isEmpty()) {
            list.add(new JLabel("Đơn này chưa có vé (" + result.getMessage() + ")"));
        }
        for (Ticket t : tickets) {
            list.add(ticketCard(t));
        }

        JButton close = new JButton("Đóng");
        close.addActionListener(e -> dispose());
        JPanel south = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        south.add(close);

        JPanel content = UiUtils.padding(new JPanel(new BorderLayout(10, 10)), 16);
        content.add(header, BorderLayout.NORTH);
        content.add(new JScrollPane(list), BorderLayout.CENTER);
        content.add(south, BorderLayout.SOUTH);
        setContentPane(content);

        setSize(620, 600);
        setLocationRelativeTo(owner);
    }

    private static JPanel ticketCard(Ticket t) {
        JPanel info = new JPanel(new GridLayout(0, 1, 0, 2));
        info.add(UiUtils.header(t.getMovieTitle()));
        info.add(new JLabel("Phòng: " + t.getRoomName()));
        info.add(new JLabel("Suất: " + UiUtils.dateTime(t.getShowtimeStart())));
        info.add(new JLabel("Ghế: " + t.getSeatId() + " (" + t.getSeatType().getDisplayName() + ")"));
        info.add(new JLabel("Giá: " + UiUtils.money(t.getFinalPrice())));
        info.add(new JLabel("Mã vé: " + t.getTicketCode()));

        JLabel qr = new JLabel(UiUtils.qrIcon(t.getQrContent(), 150));

        JPanel card = new JPanel(new BorderLayout(14, 0));
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createEmptyBorder(0, 0, 10, 0),
                BorderFactory.createCompoundBorder(
                        BorderFactory.createLineBorder(new Color(0x4A5060)),
                        BorderFactory.createEmptyBorder(10, 10, 10, 10))));
        card.add(qr, BorderLayout.WEST);
        card.add(info, BorderLayout.CENTER);
        return card;
    }
}
