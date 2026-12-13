package com.cinema.client.gui.components;

import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JWindow;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;

/**
 * Thông báo nhỏ hiện ở góc dưới bên phải cửa sổ, tự mờ dần và biến mất sau vài giây
 * (không chặn người dùng như JOptionPane). Nhiều thông báo sẽ xếp chồng lên nhau.
 * Chỉ được gọi trên luồng giao diện (EDT).
 */
public final class Toast {

    private static final int SHOW_MS = 3500;
    private static final int MARGIN = 16;
    private static final List<JWindow> ACTIVE = new ArrayList<>();

    private Toast() {
    }

    public static void show(Window owner, String message, Color accent) {
        if (owner == null || !owner.isShowing()) {
            return;
        }
        JLabel text = new JLabel("<html><div style='width:260px'>" + message + "</div></html>");
        text.setForeground(Color.WHITE);
        text.setFont(new Font("Segoe UI", Font.PLAIN, 13));

        JPanel accentBar = new JPanel();
        accentBar.setBackground(accent);
        accentBar.setPreferredSize(new Dimension(5, 0));

        JPanel content = new JPanel(new BorderLayout(10, 0));
        content.setBackground(new Color(0x2B2F36));
        content.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(0x555B66)),
                BorderFactory.createEmptyBorder(10, 0, 10, 14)));
        content.add(accentBar, BorderLayout.WEST);
        content.add(text, BorderLayout.CENTER);

        JWindow window = new JWindow(owner);
        window.setFocusableWindowState(false);   // không cướp focus của người dùng
        window.setContentPane(content);
        window.pack();
        ACTIVE.add(window);
        relayout(owner);
        window.setVisible(true);

        Timer hide = new Timer(SHOW_MS, e -> fadeOut(owner, window));
        hide.setRepeats(false);
        hide.start();
    }

    private static void fadeOut(Window owner, JWindow window) {
        Timer fade = new Timer(40, null);
        fade.addActionListener(e -> {
            float opacity;
            try {
                opacity = window.getOpacity() - 0.1f;
                if (opacity > 0f) {
                    window.setOpacity(opacity);
                    return;
                }
            } catch (UnsupportedOperationException | IllegalArgumentException ignored) {
                // máy không hỗ trợ trong suốt -> đóng luôn
            }
            fade.stop();
            window.dispose();
            ACTIVE.remove(window);
            relayout(owner);
        });
        fade.start();
    }

    /** Xếp các thông báo từ dưới lên ở góc phải cửa sổ. */
    private static void relayout(Window owner) {
        int bottom = owner.getY() + owner.getHeight() - MARGIN - 30;
        int right = owner.getX() + owner.getWidth() - MARGIN;
        for (int i = ACTIVE.size() - 1; i >= 0; i--) {
            JWindow w = ACTIVE.get(i);
            bottom -= w.getHeight();
            w.setLocation(right - w.getWidth(), bottom);
            bottom -= 8;
        }
    }
}
