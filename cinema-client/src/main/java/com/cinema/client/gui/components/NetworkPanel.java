package com.cinema.client.gui.components;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.GridLayout;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/**
 * Khung "Hoạt động mạng": cho thấy trực quan Client đang trao đổi gì với Server.
 *  - Trạng thái kết nối + độ trễ PING (ms) cập nhật liên tục.
 *  - Danh sách gói tin mới nhất:  →  gửi request,  ←  nhận response (kèm thời gian phản hồi),
 *    « PUSH  gói Server chủ động đẩy xuống (Server Push).
 * Mọi hàm chỉ được gọi trên EDT.
 */
public class NetworkPanel extends JPanel {

    private static final int MAX_ITEMS = 80;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    private static final Color SENT = new Color(0x6FA8FF);
    private static final Color OK = new Color(0x6FCF97);
    private static final Color FAIL = new Color(0xEB5757);
    private static final Color PUSH = new Color(0xF2C94C);

    private record Entry(String text, Color color) {
    }

    private final JLabel statusLabel = new JLabel("● Chưa kết nối");
    private final JLabel pingLabel = new JLabel("Ping: -");
    private final DefaultListModel<Entry> model = new DefaultListModel<>();

    public NetworkPanel() {
        setLayout(new BorderLayout(0, 6));

        Font mono = new Font(Font.MONOSPACED, Font.PLAIN, 11);
        JList<Entry> list = new JList<>(model);
        list.setFont(mono);
        list.setFocusable(false);
        list.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> l, Object value, int index,
                                                          boolean selected, boolean focus) {
                super.getListCellRendererComponent(l, value, index, false, false);
                Entry e = (Entry) value;
                setText(e.text());
                setForeground(e.color());
                setBorder(BorderFactory.createEmptyBorder(1, 6, 1, 6));
                return this;
            }
        });

        statusLabel.setFont(new Font("Segoe UI", Font.BOLD, 12));
        JPanel top = new JPanel(new GridLayout(2, 1));
        top.add(statusLabel);
        top.add(pingLabel);

        add(top, BorderLayout.NORTH);
        add(new JScrollPane(list), BorderLayout.CENTER);
    }

    public void setStatus(String text, Color color) {
        statusLabel.setText("● " + text);
        statusLabel.setForeground(color);
    }

    public void setPing(long millis) {
        pingLabel.setText("Ping: " + millis + " ms");
        pingLabel.setForeground(millis < 50 ? OK : millis < 200 ? PUSH : FAIL);
    }

    public void setPingFailed() {
        pingLabel.setText("Ping: thất bại");
        pingLabel.setForeground(FAIL);
    }

    public void logSent(String type) {
        add("→ " + type, SENT);
    }

    public void logResponse(String type, long millis, boolean success) {
        add("← " + type + (success ? " OK" : " LỖI") + " (" + millis + " ms)", success ? OK : FAIL);
    }

    public void logPush(String text) {
        add("« PUSH " + text, PUSH);
    }

    private void add(String text, Color color) {
        model.add(0, new Entry(LocalTime.now().format(TIME) + " " + text, color));   // mới nhất ở trên
        while (model.size() > MAX_ITEMS) {
            model.remove(model.size() - 1);
        }
    }
}
