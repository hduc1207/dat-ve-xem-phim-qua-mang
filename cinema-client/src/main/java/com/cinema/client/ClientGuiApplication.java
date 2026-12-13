package com.cinema.client;

import com.cinema.client.config.ClientConfig;
import com.cinema.client.gui.MainFrame;
import com.cinema.shared.util.ConsoleEncoding;
import com.formdev.flatlaf.FlatDarkLaf;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;

/**
 * Điểm khởi chạy giao diện đồ họa (Swing + FlatLaf) của Cinema Client.
 */
public class ClientGuiApplication {

    static {
        ConsoleEncoding.ensureUtf8();
    }

    public static void main(String[] args) {
        // Mọi thao tác tạo/sửa giao diện Swing phải chạy trên Event Dispatch Thread (EDT)
        SwingUtilities.invokeLater(() -> {
            FlatDarkLaf.setup();
            UIManager.put("Button.arc", 10);
            UIManager.put("Component.arc", 10);
            UIManager.put("TextComponent.arc", 10);
            new MainFrame(new ClientConfig()).setVisible(true);
        });
    }
}
