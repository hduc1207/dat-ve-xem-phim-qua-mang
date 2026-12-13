package com.cinema.client.gui.components;

import javax.swing.JComponent;
import javax.swing.Timer;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/**
 * Một chiếc ghế trên sơ đồ, TỰ VẼ bằng Graphics2D (không dùng JButton mặc định):
 *  - Hình ghế có tựa lưng + đệm ngồi, ghế đôi có 2 đệm.
 *  - Phóng to nhẹ khi rê chuột.
 *  - {@link #flash()}: nháy viền sáng vài lần -> dùng khi Server đẩy SEAT_UPDATED,
 *    giúp người xem thấy rõ ghế vừa bị người khác thay đổi theo thời gian thực.
 */
public class SeatView extends JComponent {

    private static final int W = 50;
    private static final int H = 42;
    private static final Color FLASH_COLOR = new Color(0xFFFFFF);

    private final String label;
    private final boolean couple;
    private Color fill = Color.GRAY;
    private Color typeBorder;     // viền tím (VIP) / hồng (ghế đôi), null = ghế thường
    private Color textColor = Color.WHITE;

    private boolean hover;
    private boolean flashOn;
    private Timer flashTimer;

    public SeatView(String label, boolean couple, Runnable onClick) {
        this.label = label;
        this.couple = couple;
        setPreferredSize(new Dimension(W, H));
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        setFont(new Font("Segoe UI", Font.BOLD, 11));
        addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                hover = true;
                repaint();
            }

            @Override
            public void mouseExited(MouseEvent e) {
                hover = false;
                repaint();
            }

            @Override
            public void mouseClicked(MouseEvent e) {
                onClick.run();
            }
        });
    }

    public void setColors(Color fill, Color textColor, Color typeBorder) {
        this.fill = fill;
        this.textColor = textColor;
        this.typeBorder = typeBorder;
        repaint();
    }

    /** Nháy viền sáng 4 lần (khoảng 1,2 giây). */
    public void flash() {
        if (flashTimer != null) {
            flashTimer.stop();
        }
        final int[] ticks = {0};
        flashTimer = new Timer(150, e -> {
            flashOn = !flashOn;
            repaint();
            if (++ticks[0] >= 8) {
                flashOn = false;
                ((Timer) e.getSource()).stop();
                repaint();
            }
        });
        flashTimer.start();
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        int pad = hover ? 1 : 3;                 // rê chuột -> ghế "to" lên
        int x = pad;
        int y = pad;
        int w = getWidth() - pad * 2;
        int h = getHeight() - pad * 2;

        // Tựa lưng (phần trên, màu tối hơn)
        g2.setColor(fill.darker());
        g2.fillRoundRect(x, y, w, (int) (h * 0.6), 12, 12);

        // Đệm ngồi (phần dưới)
        int seatY = y + (int) (h * 0.3);
        int seatH = h - (int) (h * 0.3);
        g2.setColor(fill);
        if (couple) {
            int half = w / 2;
            g2.fillRoundRect(x, seatY, half - 1, seatH, 10, 10);
            g2.fillRoundRect(x + half + 1, seatY, w - half - 1, seatH, 10, 10);
        } else {
            g2.fillRoundRect(x, seatY, w, seatH, 10, 10);
        }

        // Viền theo loại ghế
        if (typeBorder != null) {
            g2.setColor(typeBorder);
            g2.setStroke(new BasicStroke(2f));
            g2.drawRoundRect(x, y, w - 1, h - 1, 12, 12);
        }

        // Viền nháy khi có cập nhật realtime
        if (flashOn) {
            g2.setColor(FLASH_COLOR);
            g2.setStroke(new BasicStroke(3f));
            g2.drawRoundRect(x, y, w - 1, h - 1, 12, 12);
        }

        // Tên ghế ở giữa đệm ngồi
        g2.setColor(textColor);
        g2.setFont(getFont());
        FontMetrics fm = g2.getFontMetrics();
        int tx = x + (w - fm.stringWidth(label)) / 2;
        int ty = seatY + (seatH + fm.getAscent() - fm.getDescent()) / 2;
        g2.drawString(label, tx, ty);
        g2.dispose();
    }
}
