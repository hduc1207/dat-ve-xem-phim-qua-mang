package com.cinema.client.gui.components;

import javax.swing.JComponent;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/**
 * Đồng hồ đếm ngược thời gian giữ ghế dạng vòng tròn.
 * Vòng màu vàng ngắn dần theo thời gian còn lại; dưới 60 giây thì chuyển sang đỏ.
 */
public class CountdownRing extends JComponent {

    private static final Color TRACK = new Color(0x4A5060);
    private static final Color NORMAL = new Color(0xF2C94C);
    private static final Color URGENT = new Color(0xEB5757);

    private long totalSeconds = 300;
    private long remainingSeconds = -1;   // -1 = không giữ ghế nào

    public CountdownRing() {
        setPreferredSize(new Dimension(130, 130));
    }

    public void setTotalSeconds(long total) {
        if (total > 0) {
            this.totalSeconds = total;
        }
    }

    public void setRemaining(long seconds) {
        if (seconds > totalSeconds) {
            totalSeconds = seconds;
        }
        this.remainingSeconds = seconds;
        repaint();
    }

    public void reset() {
        this.remainingSeconds = -1;
        repaint();
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        int size = Math.min(getWidth(), getHeight()) - 16;
        int x = (getWidth() - size) / 2;
        int y = (getHeight() - size) / 2;

        g2.setStroke(new BasicStroke(10f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g2.setColor(TRACK);
        g2.drawOval(x, y, size, size);

        String time;
        String caption;
        Color color = remainingSeconds >= 0 && remainingSeconds < 60 ? URGENT : NORMAL;
        if (remainingSeconds >= 0) {
            int angle = (int) Math.round(360.0 * remainingSeconds / totalSeconds);
            g2.setColor(color);
            g2.drawArc(x, y, size, size, 90, -angle);   // bắt đầu từ đỉnh, chạy theo chiều kim đồng hồ
            time = String.format("%02d:%02d", remainingSeconds / 60, remainingSeconds % 60);
            caption = "giữ ghế";
        } else {
            time = "--:--";
            caption = "chưa giữ ghế";
            color = new Color(0x9AA0A6);
        }

        g2.setColor(color);
        g2.setFont(new Font("Segoe UI", Font.BOLD, 24));
        FontMetrics fm = g2.getFontMetrics();
        g2.drawString(time, (getWidth() - fm.stringWidth(time)) / 2, getHeight() / 2 + 6);

        g2.setColor(new Color(0x9AA0A6));
        g2.setFont(new Font("Segoe UI", Font.PLAIN, 11));
        fm = g2.getFontMetrics();
        g2.drawString(caption, (getWidth() - fm.stringWidth(caption)) / 2, getHeight() / 2 + 24);
        g2.dispose();
    }
}
