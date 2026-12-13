package com.cinema.server;

/**
 * Điểm khởi chạy giao diện quản trị Cinema Server Dashboard thời gian thực (Swing + FlatLaf).
 */
public final class ServerGuiApplication {

    private ServerGuiApplication() {
    }

    public static void main(String[] args) {
        ServerApplication.launch(true);
    }
}
