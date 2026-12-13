package com.cinema.client.gui;

import com.cinema.client.config.ClientConfig;
import com.cinema.client.controller.BookingController;
import com.cinema.client.controller.ClientEventListener;
import com.cinema.client.gui.components.NetworkPanel;
import com.cinema.client.gui.components.Toast;
import com.cinema.shared.exception.CinemaException;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.dto.BookingResultResponse;
import com.cinema.shared.protocol.dto.SeatUpdateEvent;

import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

/**
 * Cửa sổ chính của Client.
 *
 * - Giữ đối tượng {@link BookingController} (lớp xử lý mạng đã có sẵn).
 * - Dùng CardLayout để chuyển giữa 2 màn hình: Đăng nhập  <->  Đặt vé.
 * - Nhận các sự kiện Server đẩy xuống (ClientEventListener). Các sự kiện này đến từ
 *   LUỒNG MẠNG, nên phải chuyển về luồng giao diện bằng SwingUtilities.invokeLater
 *   trước khi đụng vào bất kỳ component Swing nào.
 * - Hàm {@link #call} là cửa ngõ chung để gửi lệnh lên Server: chạy nền + ghi log gói tin.
 */
public class MainFrame extends JFrame implements ClientEventListener {

    private static final String SCREEN_LOGIN = "login";
    private static final String SCREEN_BOOKING = "booking";

    private final ClientConfig config;
    private final CardLayout cards = new CardLayout();
    private final JPanel root = new JPanel(cards);
    private final NetworkPanel networkPanel = new NetworkPanel();
    private final LoginPanel loginPanel;
    private final BookingPanel bookingPanel;

    /** Các đơn đã hiện vé, tránh hiện 2 lần (kết quả trả về + gói push BOOKING_COMPLETED). */
    private final Set<String> shownBookings = new HashSet<>();

    private volatile BookingController controller;
    private volatile int holdDurationSeconds = 300;

    public MainFrame(ClientConfig config) {
        super("Đặt vé xem phim qua mạng - Client");
        this.config = config;

        loginPanel = new LoginPanel(this, config);
        bookingPanel = new BookingPanel(this, networkPanel);
        root.add(loginPanel, SCREEN_LOGIN);
        root.add(bookingPanel, SCREEN_BOOKING);
        setContentPane(root);

        setSize(1360, 820);
        setMinimumSize(new Dimension(1180, 720));
        setLocationRelativeTo(null);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent e) {
                closeConnection();
                System.exit(0);
            }
        });
    }

    public BookingController getController() {
        return controller;
    }

    public int getHoldDurationSeconds() {
        return holdDurationSeconds;
    }

    // ===================== Gửi lệnh lên Server (có ghi log) =====================

    /**
     * Gửi 1 lệnh lên Server ở luồng nền và ghi lại vào khung "Hoạt động mạng":
     * "→ TYPE" lúc gửi, "← TYPE OK (x ms)" khi có phản hồi.
     */
    public <T> void call(Component parent, String type, Callable<T> task,
                         Consumer<T> onSuccess, Consumer<Exception> onError) {
        long start = System.currentTimeMillis();
        networkPanel.logSent(type);
        UiUtils.runAsync(parent, task,
                result -> {
                    networkPanel.logResponse(type, System.currentTimeMillis() - start, true);
                    if (onSuccess != null) {
                        onSuccess.accept(result);
                    }
                },
                err -> {
                    networkPanel.logResponse(type, System.currentTimeMillis() - start, false);
                    if (onError != null) {
                        onError.accept(err);
                    } else {
                        UiUtils.showError(parent, err);
                    }
                });
    }

    public <T> void call(Component parent, String type, Callable<T> task, Consumer<T> onSuccess) {
        call(parent, type, task, onSuccess, null);
    }

    /** Hiện thông báo nhỏ ở góc cửa sổ. */
    public void toast(String message, Color accent) {
        Toast.show(this, message, accent);
    }

    // ===================== Kết nối =====================

    /**
     * Mở kết nối TCP (TLS) tới Server. Hàm này CHẠY Ở LUỒNG NỀN (được gọi trong runAsync).
     */
    public BookingController connect(String host, int port, boolean useTls) throws CinemaException {
        closeConnection();
        BookingController newController = new BookingController(config.createServerConnection(useTls));
        newController.addListener(this);
        try {
            newController.connect(host, port);
        } catch (CinemaException e) {
            newController.close();
            throw e;
        }
        controller = newController;
        String info = host + ":" + port + (useTls ? " (TLS)" : "");
        SwingUtilities.invokeLater(() -> networkPanel.setStatus("Đã kết nối " + info, UiUtils.SUCCESS));
        return newController;
    }

    private void closeConnection() {
        BookingController old = controller;
        controller = null;
        if (old != null) {
            old.removeListener(this);
            old.close();
        }
    }

    /** Đăng nhập/đăng ký thành công -> chuyển sang màn hình đặt vé. */
    public void showBookingScreen(User user) {
        bookingPanel.start(controller, user);
        cards.show(root, SCREEN_BOOKING);
        toast("Xin chào <b>" + user.getFullName() + "</b>! Chọn suất chiếu để bắt đầu đặt vé.", UiUtils.SUCCESS);
    }

    /** Quay lại màn hình đăng nhập (đăng xuất, hết phiên, mất kết nối hẳn...). */
    public void showLoginScreen(String message) {
        bookingPanel.stop();
        BookingController c = controller;
        loginPanel.reset(c != null && c.isConnected(), message);
        cards.show(root, SCREEN_LOGIN);
    }

    /** Hiện hộp thoại vé (chỉ 1 lần cho mỗi đơn). */
    public void showTickets(BookingResultResponse result) {
        if (result == null || !shownBookings.add(result.getBookingId())) {
            return;
        }
        toast("Thanh toán thành công đơn <b>" + result.getBookingId() + "</b>", UiUtils.SUCCESS);
        new TicketDialog(this, result).setVisible(true);
        bookingPanel.reloadSeats();
    }

    // ================== Sự kiện từ Server (chạy trên luồng mạng) ==================

    @Override
    public void onConnected(String clientId, int holdDurationSeconds) {
        this.holdDurationSeconds = holdDurationSeconds;
        SwingUtilities.invokeLater(() -> networkPanel.logPush("WELCOME clientId=" + clientId));
    }

    @Override
    public void onSeatsUpdated(SeatUpdateEvent event) {
        SwingUtilities.invokeLater(() -> {
            networkPanel.logPush("SEAT_UPDATED " + event.getShowtimeId()
                    + " (" + event.getUpdatedSeats().size() + " ghế)");
            bookingPanel.applySeatUpdate(event);
        });
    }

    @Override
    public void onBookingCompleted(BookingResultResponse result) {
        SwingUtilities.invokeLater(() -> {
            networkPanel.logPush("BOOKING_COMPLETED " + result.getBookingId());
            showTickets(result);
        });
    }

    @Override
    public void onHoldCountdownTick(long remainingSeconds) {
        SwingUtilities.invokeLater(() -> bookingPanel.showCountdown(remainingSeconds));
    }

    @Override
    public void onHoldExpired() {
        SwingUtilities.invokeLater(bookingPanel::onHoldExpired);
    }

    @Override
    public void onDisconnected(String reason) {
        SwingUtilities.invokeLater(() -> {
            networkPanel.setStatus("Mất kết nối", UiUtils.DANGER);
            loginPanel.setStatus("Mất kết nối: " + reason, UiUtils.DANGER);
            toast("Mất kết nối Server: " + reason, UiUtils.DANGER);
        });
    }

    @Override
    public void onReconnecting(int attempt, int maxAttempts, long delayMillis) {
        SwingUtilities.invokeLater(() -> networkPanel.setStatus(
                "Đang kết nối lại " + attempt + "/" + maxAttempts + " (chờ " + delayMillis / 1000 + "s)",
                UiUtils.SEAT_OTHER_HOLD));
    }

    @Override
    public void onReconnected(String clientId, User restoredUser) {
        SwingUtilities.invokeLater(() -> {
            if (restoredUser != null) {
                networkPanel.setStatus("Đã kết nối lại", UiUtils.SUCCESS);
                networkPanel.logPush("RESUME_SESSION thành công");
                toast("Đã khôi phục kết nối, phiên đăng nhập vẫn giữ nguyên.", UiUtils.SUCCESS);
                bookingPanel.reloadSeats();
            } else {
                showLoginScreen("Đã kết nối lại nhưng phiên đăng nhập đã mất. Vui lòng đăng nhập lại.");
            }
        });
    }

    @Override
    public void onSessionExpired(String reason) {
        SwingUtilities.invokeLater(() -> showLoginScreen("Phiên hết hạn: " + reason));
    }

    @Override
    public void onReconnectFailed(String reason) {
        SwingUtilities.invokeLater(() -> {
            networkPanel.setStatus("Mất kết nối", UiUtils.DANGER);
            showLoginScreen("Không thể kết nối lại Server: " + reason);
        });
    }
}
