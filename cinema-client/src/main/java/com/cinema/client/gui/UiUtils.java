package com.cinema.client.gui;

import com.cinema.shared.exception.CinemaException;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.qrcode.QRCodeWriter;

import javax.swing.BorderFactory;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.SwingWorker;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

/**
 * Các hàm tiện ích dùng chung cho toàn bộ GUI Client.
 *
 * Quan trọng nhất là {@link #runAsync}: mọi lệnh gửi lên Server đều chạy ở luồng nền
 * (SwingWorker) để cửa sổ không bị "đơ", sau đó kết quả được trả về luồng giao diện (EDT).
 */
public final class UiUtils {

    // ---- Bảng màu (dùng chung cho sơ đồ ghế, nhãn trạng thái...) ----
    public static final Color SEAT_AVAILABLE = new Color(0x3A4150);
    public static final Color SEAT_SELECTED = new Color(0x2F80ED);
    public static final Color SEAT_MINE = new Color(0xF2C94C);
    public static final Color SEAT_OTHER_HOLD = new Color(0xF2994A);
    public static final Color SEAT_BOOKED = new Color(0x8B2E3C);
    public static final Color SUCCESS = new Color(0x27AE60);
    public static final Color DANGER = new Color(0xEB5757);
    public static final Color MUTED = new Color(0x9AA0A6);

    public static final Font TITLE_FONT = new Font("Segoe UI", Font.BOLD, 20);
    public static final Font HEADER_FONT = new Font("Segoe UI", Font.BOLD, 15);

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy");

    private UiUtils() {
    }

    /**
     * Chạy {@code task} ở luồng nền, rồi gọi {@code onSuccess} trên EDT.
     * Nếu lỗi, hiện hộp thoại báo lỗi (hoặc gọi {@code onError} nếu có).
     */
    public static <T> void runAsync(Component parent, Callable<T> task, Consumer<T> onSuccess) {
        runAsync(parent, task, onSuccess, null);
    }

    public static <T> void runAsync(Component parent, Callable<T> task, Consumer<T> onSuccess,
                                    Consumer<Exception> onError) {
        new SwingWorker<T, Void>() {
            @Override
            protected T doInBackground() throws Exception {
                return task.call();
            }

            @Override
            protected void done() {
                try {
                    T result = get();
                    if (onSuccess != null) {
                        onSuccess.accept(result);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    Exception cause = e.getCause() instanceof Exception ex ? ex : e;
                    if (onError != null) {
                        onError.accept(cause);
                    } else {
                        showError(parent, cause);
                    }
                }
            }
        }.execute();
    }

    public static void showError(Component parent, Exception e) {
        JOptionPane.showMessageDialog(parent, errorText(e), "Lỗi", JOptionPane.ERROR_MESSAGE);
    }

    public static void showInfo(Component parent, String message) {
        JOptionPane.showMessageDialog(parent, message, "Thông báo", JOptionPane.INFORMATION_MESSAGE);
    }

    /** Lấy câu thông báo dễ đọc từ lỗi (CinemaException có mã lỗi riêng của hệ thống). */
    public static String errorText(Exception e) {
        if (e instanceof CinemaException ce) {
            return ce.getMessage() + "  [" + ce.getErrorCode() + "]";
        }
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }

    public static String money(BigDecimal amount) {
        BigDecimal value = amount != null ? amount : BigDecimal.ZERO;
        return NumberFormat.getNumberInstance(Locale.of("vi", "VN")).format(value) + " đ";
    }

    public static String dateTime(LocalDateTime time) {
        return time != null ? DATE_TIME.format(time) : "";
    }

    public static JButton button(String text, Color background) {
        JButton b = new JButton(text);
        if (background != null) {
            b.setBackground(background);
            b.setForeground(Color.WHITE);
        }
        b.setFocusPainted(false);
        return b;
    }

    public static JLabel header(String text) {
        JLabel l = new JLabel(text);
        l.setFont(HEADER_FONT);
        return l;
    }

    public static <C extends JComponent> C padding(C component, int size) {
        component.setBorder(BorderFactory.createEmptyBorder(size, size, size, size));
        return component;
    }

    /** Tạo ảnh mã QR (thư viện ZXing) từ chuỗi nội dung. Trả về null nếu nội dung rỗng. */
    public static ImageIcon qrIcon(String content, int size) {
        if (content == null || content.isBlank()) {
            return null;
        }
        try {
            var matrix = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size);
            return new ImageIcon(MatrixToImageWriter.toBufferedImage(matrix));
        } catch (WriterException e) {
            return null;
        }
    }
}
