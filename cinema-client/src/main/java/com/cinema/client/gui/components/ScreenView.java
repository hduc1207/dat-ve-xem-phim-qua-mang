package com.cinema.client.gui.components;

import javax.swing.JComponent;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.QuadCurve2D;

/** Màn hình chiếu cong, có quầng sáng hắt xuống phía khán giả. */
public class ScreenView extends JComponent {

    public ScreenView() {
        setPreferredSize(new Dimension(0, 56));
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int w = getWidth();
        int left = (int) (w * 0.12);
        int right = (int) (w * 0.88);

        // Quầng sáng: dải chuyển màu từ xanh nhạt -> trong suốt
        g2.setPaint(new GradientPaint(0, 14, new Color(120, 170, 255, 90), 0, 50, new Color(120, 170, 255, 0)));
        g2.fillRect(left, 14, right - left, 36);

        // Đường cong màn hình
        QuadCurve2D curve = new QuadCurve2D.Float(left, 18, w / 2f, 2, right, 18);
        g2.setStroke(new BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g2.setColor(new Color(0xD6E4FF));
        g2.draw(curve);

        g2.setFont(new Font("Segoe UI", Font.BOLD, 12));
        g2.setColor(new Color(0xAFC4EE));
        String text = "MÀN HÌNH";
        FontMetrics fm = g2.getFontMetrics();
        g2.drawString(text, (w - fm.stringWidth(text)) / 2, 40);
        g2.dispose();
    }
}
