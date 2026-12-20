package com.cinema.server.gui;

import com.cinema.server.config.DatabaseManager;
import com.cinema.server.monitor.ClientActivityMonitor;
import com.cinema.server.monitor.ClientActivityMonitor.ActivityEvent;
import com.cinema.server.monitor.ClientActivityMonitor.ClientView;
import com.cinema.server.monitor.ClientActivityMonitor.PaymentStage;
import com.cinema.server.network.ClientSessionRegistry;
import com.cinema.server.repository.BookingRepository;
import com.cinema.server.repository.SeatRepository;
import com.cinema.server.service.BookingService;
import com.cinema.shared.model.Seat;
import com.cinema.shared.protocol.dto.BookingResultResponse;
import com.cinema.shared.protocol.dto.ServerStatsSnapshot;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Bảng điều khiển (Dashboard) của Server, cập nhật thời gian thực: - 4 ô thống
 * kê: Client online, vé đã bán, doanh thu, trạng thái CSDL - Bảng các Client
 * đang kết nối - Bảng tình trạng ghế của từng suất chiếu - Nhật ký sự kiện mạng
 * (client vào/ra, mất kết nối, broadcast ghế) Cách cập nhật: một
 * javax.swing.Timer chạy mỗi 2 giây, lấy dữ liệu ở LUỒNG NỀN (SwingWorker, vì
 * có truy vấn SQL), rồi đổ dữ liệu vào bảng trên EDT.
 */
public class ServerDashboardFrame extends JFrame {

    private static final int REFRESH_MS = 2000;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final DateTimeFormatter SHOW_TIME = DateTimeFormatter.ofPattern("HH:mm dd/MM");

    private final DatabaseManager databaseManager;
    private final ClientSessionRegistry sessionRegistry;
    private final SeatRepository seatRepository;
    private final BookingRepository bookingRepository;
    private final BookingService bookingService;

    private final JLabel onlineValue = statValue();
    private final JLabel ticketsValue = statValue();
    private final JLabel revenueValue = statValue();
    private final JLabel dbValue = statValue();

    private static final int CLIENT_REFRESH_MS = 1000;
    private static final int COL_ACTION = 4;
    private static final int COL_REMAINING = 8;
    private static final int COL_PAYMENT = 9;

    private final DefaultTableModel clientModel = readOnlyModel(
            "Client ID", "Người dùng", "Địa chỉ IP", "Kết nối", "Thao tác gần nhất", "Lúc",
            "Đang xem suất", "Ghế đang giữ", "Còn lại", "Thanh toán");
    private final JTable clientTable = table(clientModel);
    private final JButton simulatePayButton = new JButton("Giả lập thanh toán");
    private final JTextArea activityArea = new JTextArea();
    private final JTextArea historyArea = new JTextArea();
    private final JLabel historyTitle = new JLabel("Chọn 1 Client trong bảng để xem lịch sử thao tác");
    private final ClientActivityMonitor monitor;
    private String selectedClientId;
    private boolean refreshingClients;
    private final java.util.Map<String, ClientView> viewsById = new java.util.HashMap<>();
    private final Timer clientTimer;
    private final DefaultTableModel showtimeModel = readOnlyModel(
            "Suất", "Phim", "Phòng", "Giờ chiếu", "Trống", "Đang giữ", "Đã bán", "Lấp đầy");
    private final JTextArea logArea = new JTextArea();
    private final Timer refreshTimer;

    /** Dữ liệu thu thập được trong 1 lần làm mới. */
    private record Snapshot(List<ClientSessionRegistry.ClientSessionInfo> sessions,
            List<SeatRepository.ShowtimeSeatStats> showtimes,
            ServerStatsSnapshot stats, boolean dbHealthy, int online, int detached) {
    }

    public ServerDashboardFrame(String serverInfo,
            DatabaseManager databaseManager,
            ClientSessionRegistry sessionRegistry,
            SeatRepository seatRepository,
            BookingRepository bookingRepository) {
        this(serverInfo, databaseManager, sessionRegistry, seatRepository, bookingRepository, null);
    }

    public ServerDashboardFrame(String serverInfo,
            DatabaseManager databaseManager,
            ClientSessionRegistry sessionRegistry,
            SeatRepository seatRepository,
            BookingRepository bookingRepository,
            BookingService bookingService) {
        super("Cinema Server - Dashboard");
        this.databaseManager = databaseManager;
        this.sessionRegistry = sessionRegistry;
        this.seatRepository = seatRepository;
        this.bookingRepository = bookingRepository;
        this.bookingService = bookingService;
        this.monitor = sessionRegistry.getActivityMonitor();

        JPanel root = new JPanel(new BorderLayout(10, 10));
        root.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        JPanel headerPanel = buildHeader(serverInfo);
        headerPanel.addMouseListener(clearSelectionMouseAdapter());
        root.addMouseListener(clearSelectionMouseAdapter());
        root.add(headerPanel, BorderLayout.NORTH);
        root.add(buildCenter(), BorderLayout.CENTER);
        setContentPane(root);

        setSize(1280, 800);
        setLocationRelativeTo(null);
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosing(java.awt.event.WindowEvent e) {
                stopServer();
            }
        });

        sessionRegistry.addListener(new SessionLogger());
        refreshTimer = new Timer(REFRESH_MS, e -> refresh());
        refreshTimer.setInitialDelay(0);
        refreshTimer.start();

        monitor.addListener(this::appendActivity);
        monitor.recentEvents(200).forEach(this::appendActivity);
        clientTimer = new Timer(CLIENT_REFRESH_MS, e -> refreshClients());
        clientTimer.setInitialDelay(0);
        clientTimer.start();
    }

    private JPanel buildHeader(String serverInfo) {
        JLabel title = new JLabel("CINEMA SERVER");
        title.setFont(new Font("Segoe UI", Font.BOLD, 22));
        JLabel info = new JLabel(serverInfo);
        info.setForeground(new Color(0x9AA0A6));

        JButton stop = new JButton("Dừng Server");
        stop.setBackground(new Color(0xEB5757));
        stop.setForeground(Color.WHITE);
        stop.addActionListener(e -> stopServer());

        JPanel titleRow = new JPanel(new BorderLayout());
        JPanel left = new JPanel(new GridLayout(2, 1));
        left.add(title);
        left.add(info);
        titleRow.add(left, BorderLayout.WEST);
        titleRow.add(stop, BorderLayout.EAST);

        JPanel stats = new JPanel(new GridLayout(1, 4, 10, 0));
        stats.add(statCard("Client online", onlineValue));
        stats.add(statCard("Vé đã bán", ticketsValue));
        stats.add(statCard("Doanh thu", revenueValue));
        stats.add(statCard("CSDL SQL Server", dbValue));

        JPanel header = new JPanel(new BorderLayout(0, 12));
        header.add(titleRow, BorderLayout.NORTH);
        header.add(stats, BorderLayout.CENTER);
        return header;
    }

    private JSplitPane buildCenter() {
        clientTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        clientTable.setFillsViewportHeight(true);
        clientTable.setDefaultRenderer(Object.class, new ClientCellRenderer());
        clientTable.getSelectionModel().addListSelectionListener(e -> {
            if (refreshingClients || e.getValueIsAdjusting()) {
                return;
            }
            int row = clientTable.getSelectedRow();
            if (row >= 0) {
                selectedClientId = (String) clientModel.getValueAt(clientTable.convertRowIndexToModel(row), 0);
                showHistory();
                updateSimulatePayButton();
            } else {
                clearClientSelection();
            }
        });
        clientTable.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (clientTable.rowAtPoint(e.getPoint()) < 0) {
                    clearClientSelection();
                }
            }
        });
        clientTable.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "clearClientSelection");
        clientTable.getActionMap().put("clearClientSelection", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                clearClientSelection();
            }
        });
        int[] widths = { 110, 170, 110, 90, 300, 70, 70, 140, 70, 230 };
        for (int i = 0; i < widths.length; i++) {
            clientTable.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }
        clientTable.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);

        simulatePayButton.setBackground(new Color(0x27AE60));
        simulatePayButton.setForeground(Color.WHITE);
        simulatePayButton.setEnabled(false);
        simulatePayButton.setToolTipText("Chọn 1 Client có đơn đang chờ thanh toán để chốt vé demo ngay");
        simulatePayButton.addActionListener(e -> simulateSelectedClientPayment());

        JPanel clientHeader = new JPanel(new BorderLayout());
        JLabel clientTitle = new JLabel(
                "Client đang kết nối (bấm 1 dòng để xem lịch sử thao tác / giả lập thanh toán)");
        clientTitle.setFont(new Font("Segoe UI", Font.BOLD, 15));
        clientHeader.add(clientTitle, BorderLayout.WEST);
        clientHeader.add(simulatePayButton, BorderLayout.EAST);
        clientHeader.addMouseListener(clearSelectionMouseAdapter());

        JScrollPane clientScroll = new JScrollPane(clientTable);
        clientScroll.getViewport().addMouseListener(clearSelectionMouseAdapter());

        JPanel clientPanel = new JPanel(new BorderLayout(0, 6));
        clientPanel.add(clientHeader, BorderLayout.NORTH);
        clientPanel.add(clientScroll, BorderLayout.CENTER);
        clientPanel.addMouseListener(clearSelectionMouseAdapter());

        JTable showtimeTable = table(showtimeModel);
        showtimeTable.setFillsViewportHeight(true);
        showtimeTable.setFocusable(false);
        showtimeTable.setRowSelectionAllowed(false);
        showtimeTable.addMouseListener(clearSelectionMouseAdapter());
        JScrollPane showtimeScroll = new JScrollPane(showtimeTable);
        showtimeScroll.getViewport().addMouseListener(clearSelectionMouseAdapter());
        JPanel showtimePanel = titled("Tình trạng ghế theo suất chiếu", showtimeScroll);
        showtimePanel.addMouseListener(clearSelectionMouseAdapter());

        JSplitPane tables = new JSplitPane(JSplitPane.VERTICAL_SPLIT, clientPanel, showtimePanel);
        tables.setResizeWeight(0.6);

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Hoạt động của Client", logPanel(activityArea));
        JPanel historyPanel = new JPanel(new BorderLayout(0, 6));
        historyTitle.setFont(new Font("Segoe UI", Font.BOLD, 13));
        historyPanel.add(historyTitle, BorderLayout.NORTH);
        historyPanel.add(new JScrollPane(monospaced(historyArea)), BorderLayout.CENTER);
        tabs.addTab("Lịch sử Client đang chọn", historyPanel);
        tabs.addTab("Nhật ký hệ thống", logPanel(logArea));
        tabs.setPreferredSize(new Dimension(0, 240));

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, tables, tabs);
        split.setResizeWeight(0.7);
        return split;
    }

    private JPanel logPanel(JTextArea area) {
        JButton clear = new JButton("Xóa log");
        clear.addActionListener(e -> area.setText(""));
        JPanel panel = new JPanel(new BorderLayout(0, 4));
        panel.add(new JScrollPane(monospaced(area)), BorderLayout.CENTER);
        JPanel clearRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        clearRow.add(clear);
        panel.add(clearRow, BorderLayout.SOUTH);
        return panel;
    }

    private static JTextArea monospaced(JTextArea area) {
        area.setEditable(false);
        area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        return area;
    }

    private void refreshClients() {
        List<ClientSessionRegistry.ClientSessionInfo> sessions = sessionRegistry.getActiveSessionsSnapshot();
        Instant now = Instant.now();
        refreshingClients = true;
        try {
            viewsById.clear();
            clientModel.setRowCount(0);
            int reselect = -1;
            for (ClientSessionRegistry.ClientSessionInfo c : sessions) {
                ClientView v = monitor.view(c.clientId());
                viewsById.put(c.clientId(), v);
                String user = c.userEmail() != null ? c.userEmail()
                        : (v.user() != null ? v.user() : "(chưa đăng nhập)");
                String connection = c.detached() ? "Mất kết nối tạm"
                        : "Online"
                                + (v.connectedAt() != null ? " " + shortDuration(Duration.between(v.connectedAt(), now))
                                        : "");
                clientModel.addRow(new Object[] {
                        c.clientId(), user, c.remoteAddress(), connection,
                        v.lastAction() != null ? v.lastAction() : "",
                        v.lastActionAt() != null ? TIME.format(v.lastActionAt().atZone(ZoneId.systemDefault())) : "",
                        c.viewingShowtimeId() != null ? c.viewingShowtimeId() : "",
                        describeHolds(v), remaining(v, now), describePayment(v)
                });
                if (c.clientId().equals(selectedClientId)) {
                    reselect = clientModel.getRowCount() - 1;
                }
            }
            if (reselect >= 0) {
                int viewRow = clientTable.convertRowIndexToView(reselect);
                if (viewRow >= 0) {
                    clientTable.getSelectionModel().setSelectionInterval(viewRow, viewRow);
                }
            } else if (selectedClientId != null) {
                clearClientSelection();
            }
        } finally {
            refreshingClients = false;
        }
        if (selectedClientId != null) {
            showHistory();
        }
        updateSimulatePayButton();
    }

    private MouseAdapter clearSelectionMouseAdapter() {
        return new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                clearClientSelection();
            }
        };
    }

    private void clearClientSelection() {
        selectedClientId = null;
        clientTable.clearSelection();
        clientTable.getSelectionModel().setAnchorSelectionIndex(-1);
        clientTable.getSelectionModel().setLeadSelectionIndex(-1);
        clientTable.getColumnModel().getSelectionModel().clearSelection();
        clientTable.getColumnModel().getSelectionModel().setAnchorSelectionIndex(-1);
        clientTable.getColumnModel().getSelectionModel().setLeadSelectionIndex(-1);
        if (clientTable.isFocusOwner() && getRootPane() != null) {
            getRootPane().requestFocusInWindow();
        }
        clientTable.repaint();
        historyTitle.setText("Chọn 1 Client trong bảng để xem lịch sử thao tác");
        historyArea.setText("");
        updateSimulatePayButton();
    }

    private void updateSimulatePayButton() {
        ClientView view = selectedClientId != null ? viewsById.get(selectedClientId) : null;
        boolean canSimulate = bookingService != null
                && view != null
                && view.payment() != null
                && view.payment().stage() == PaymentStage.PENDING;
        simulatePayButton.setEnabled(canSimulate);
    }

    private void simulateSelectedClientPayment() {
        if (bookingService == null || selectedClientId == null) {
            return;
        }
        ClientView view = viewsById.get(selectedClientId);
        if (view == null || view.payment() == null || view.payment().stage() != PaymentStage.PENDING) {
            JOptionPane.showMessageDialog(this,
                    "Vui lòng chọn 1 Client đang có đơn ở trạng thái Chờ thanh toán.",
                    "Chưa thể giả lập", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        ClientActivityMonitor.PaymentInfo payment = view.payment();
        String amountText = payment.amount() != null
                ? NumberFormat.getNumberInstance(Locale.of("vi", "VN")).format(payment.amount()) + " đ"
                : "";
        int confirm = JOptionPane.showConfirmDialog(this,
                "Giả lập thanh toán thành công cho đơn " + payment.bookingId()
                        + (amountText.isBlank() ? "" : " (" + amountText + ")")
                        + " của " + selectedClientId + "?",
                "Xác nhận giả lập thanh toán",
                JOptionPane.YES_NO_OPTION);
        if (confirm != JOptionPane.YES_OPTION) {
            return;
        }

        simulatePayButton.setEnabled(false);
        String bookingId = payment.bookingId();
        String targetClient = selectedClientId;
        new SwingWorker<BookingResultResponse, Void>() {
            @Override
            protected BookingResultResponse doInBackground() throws Exception {
                return bookingService.simulatePaymentSuccess(bookingId);
            }

            @Override
            protected void done() {
                try {
                    BookingResultResponse res = get();
                    log("Đã giả lập thanh toán thành công đơn " + res.getBookingId()
                            + " cho " + targetClient + " (" + res.getTickets().size() + " vé).");
                    refreshClients();
                    refresh();
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    JOptionPane.showMessageDialog(ServerDashboardFrame.this,
                            "Không thể giả lập thanh toán: " + cause.getMessage(),
                            "Lỗi giả lập thanh toán", JOptionPane.ERROR_MESSAGE);
                    updateSimulatePayButton();
                }
            }
        }.execute();
    }

    private static String describeHolds(ClientView v) {
        if (v.holds().isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (ClientActivityMonitor.HeldSeats h : v.holds()) {
            if (!sb.isEmpty()) {
                sb.append("; ");
            }
            sb.append(String.join(", ", h.seatIds())).append(" (").append(h.showtimeId()).append(')');
        }
        return sb.toString();
    }

    private static String remaining(ClientView v, Instant now) {
        Instant expiry = v.earliestHoldExpiry();
        if (expiry == null) {
            return "";
        }
        long seconds = Math.max(0, Duration.between(now, expiry).getSeconds());
        return String.format("%02d:%02d", seconds / 60, seconds % 60);
    }

    private static String describePayment(ClientView v) {
        if (v.payment() == null) {
            return "";
        }
        ClientActivityMonitor.PaymentInfo p = v.payment();
        String amount = p.amount() != null
                ? " " + NumberFormat.getNumberInstance(Locale.of("vi", "VN")).format(p.amount()) + " đ"
                : "";
        return p.stage().label() + " - " + p.bookingId() + amount;
    }

    private static String shortDuration(Duration d) {
        long s = d.getSeconds();
        return s < 60 ? s + "s" : s < 3600 ? (s / 60) + " phút" : (s / 3600) + " giờ";
    }

    private void showHistory() {
        ClientView v = viewsById.get(selectedClientId);
        String who = v != null && v.user() != null ? " (" + v.user() + ")" : "";
        historyTitle.setText("Lịch sử thao tác của " + selectedClientId + who);
        StringBuilder sb = new StringBuilder();
        for (ActivityEvent e : monitor.history(selectedClientId, 100)) {
            sb.append(formatEvent(e, false)).append('\n');
        }
        if (!sb.toString().equals(historyArea.getText())) {
            historyArea.setText(sb.toString());
            historyArea.setCaretPosition(historyArea.getDocument().getLength());
        }
    }

    private void appendActivity(ActivityEvent e) {
        String line = formatEvent(e, true) + "\n";
        SwingUtilities.invokeLater(() -> {
            activityArea.append(line);
            activityArea.setCaretPosition(activityArea.getDocument().getLength());
        });
    }

    private static String formatEvent(ActivityEvent e, boolean withClient) {
        String time = "[" + TIME.format(e.at().atZone(ZoneId.systemDefault())) + "] ";
        String tag = switch (e.kind()) {
            case CONNECTION -> "[MẠNG]     ";
            case ACTION -> "[THAO TÁC]  ";
            case SEAT -> "[GHẾ]      ";
            case PAYMENT -> "[THANH TOÁN]";
            case ERROR -> "[LỖI]      ";
        };
        String who = withClient ? e.clientId() + (e.user() != null ? " (" + e.user() + ")" : "") + ": " : "";
        return time + tag + " " + who + e.text();
    }

    private class ClientCellRenderer extends DefaultTableCellRenderer {
        @Override
        public java.awt.Component getTableCellRendererComponent(JTable table, Object value, boolean selected,
                boolean focus, int row, int column) {
            java.awt.Component c = super.getTableCellRendererComponent(table, value, selected, false, row, column);
            if (selected) {
                return c;
            }
            c.setForeground(table.getForeground());
            String clientId = (String) clientModel.getValueAt(table.convertRowIndexToModel(row), 0);
            ClientView v = viewsById.get(clientId);
            if (v == null) {
                return c;
            }
            int modelCol = table.convertColumnIndexToModel(column);
            if (modelCol == COL_ACTION && v.lastActionFailed()) {
                c.setForeground(new Color(0xEB5757));
            } else if (modelCol == COL_REMAINING && v.earliestHoldExpiry() != null) {
                long left = Duration.between(Instant.now(), v.earliestHoldExpiry()).getSeconds();
                c.setForeground(left < 60 ? new Color(0xEB5757) : new Color(0xF2C94C));
            } else if (modelCol == COL_PAYMENT && v.payment() != null) {
                c.setForeground(paymentColor(v.payment().stage()));
            }
            return c;
        }
    }

    private static Color paymentColor(PaymentStage stage) {
        return switch (stage) {
            case PAID -> new Color(0x27AE60);
            case PENDING -> new Color(0xF2C94C);
            case CANCELLED, EXPIRED -> new Color(0x9AA0A6);
            case FAILED, PAID_EXPIRED -> new Color(0xEB5757);
        };
    }

    private void refresh() {
        new SwingWorker<Snapshot, Void>() {
            @Override
            protected Snapshot doInBackground() {
                int online = sessionRegistry.getOnlineCount();
                boolean dbOk = databaseManager.isHealthy();
                ServerStatsSnapshot stats = new ServerStatsSnapshot(online, 0, BigDecimal.ZERO);
                List<SeatRepository.ShowtimeSeatStats> showtimes = List.of();
                if (dbOk) {
                    try {
                        stats = bookingRepository.getServerStats(online);
                        showtimes = seatRepository.getShowtimeSeatStats();
                    } catch (Exception e) {
                        dbOk = false;
                    }
                }
                return new Snapshot(sessionRegistry.getActiveSessionsSnapshot(), showtimes, stats,
                        dbOk, online, sessionRegistry.getDetachedSessionCount());
            }

            @Override
            protected void done() {
                try {
                    show(get());
                } catch (Exception e) {
                    log("Lỗi làm mới dashboard: " + e.getMessage());
                }
            }
        }.execute();
    }

    private void show(Snapshot s) {
        onlineValue.setText(s.online() + (s.detached() > 0 ? "  (+" + s.detached() + " chờ kết nối lại)" : ""));
        ticketsValue.setText(String.valueOf(s.stats().getTotalTicketsSold()));
        revenueValue.setText(NumberFormat.getNumberInstance(Locale.of("vi", "VN"))
                .format(s.stats().getTotalRevenue()) + " đ");
        dbValue.setText(s.dbHealthy() ? "● Hoạt động" : "● Mất kết nối");
        dbValue.setForeground(s.dbHealthy() ? new Color(0x27AE60) : new Color(0xEB5757));

        showtimeModel.setRowCount(0);
        for (SeatRepository.ShowtimeSeatStats st : s.showtimes()) {
            showtimeModel.addRow(new Object[] {
                    st.showtimeId(), st.movieTitle(), st.roomName(),
                    st.startTime() != null ? SHOW_TIME.format(st.startTime()) : "",
                    st.availableCount(), st.holdingCount(), st.bookedCount(),
                    st.occupancyPercent() + "%"
            });
        }
    }

    /** Ghi 1 dòng log; an toàn khi gọi từ bất kỳ luồng nào. */
    public void log(String message) {
        String line = "[" + LocalTime.now().format(TIME) + "] " + message + "\n";
        SwingUtilities.invokeLater(() -> {
            logArea.append(line);
            logArea.setCaretPosition(logArea.getDocument().getLength());
        });
    }

    /**
     * Lắng nghe sự kiện phiên từ ClientSessionRegistry (được gọi trên luồng mạng).
     */
    private class SessionLogger implements ClientSessionRegistry.SessionListener {
        @Override
        public void onClientConnected(String clientId, String remoteAddress) {
            log("Client kết nối: " + clientId + " từ " + remoteAddress);
        }

        @Override
        public void onClientDisconnected(String clientId) {
            log("Client ngắt kết nối: " + clientId);
        }

        @Override
        public void onSessionDetached(String clientId, long gracePeriodMillis) {
            log("Client " + clientId + " mất kết nối tạm, giữ phiên " + gracePeriodMillis / 1000 + "s");
        }

        @Override
        public void onSessionResumed(String clientId, String remoteAddress) {
            log("Client " + clientId + " đã kết nối lại từ " + remoteAddress);
        }

        @Override
        public void onSeatsBroadcasted(String showtimeId, List<Seat> updatedSeats) {
            String seats = updatedSeats.stream()
                    .map(seat -> seat.getSeatId() + "=" + seat.getStatus())
                    .collect(Collectors.joining(", "));
            log("Broadcast SEAT_UPDATED suất " + showtimeId + ": " + seats);
        }
    }

    private void stopServer() {
        int answer = JOptionPane.showConfirmDialog(this,
                "Dừng Server? Toàn bộ Client sẽ bị ngắt kết nối.", "Xác nhận", JOptionPane.YES_NO_OPTION);
        if (answer == JOptionPane.YES_OPTION) {
            refreshTimer.stop();
            clientTimer.stop();
            System.exit(0); // shutdown hook trong ServerApplication sẽ đóng socket, DB...
        }
    }

    private static JLabel statValue() {
        JLabel l = new JLabel("-");
        l.setFont(new Font("Segoe UI", Font.BOLD, 22));
        return l;
    }

    private static JPanel statCard(String title, JLabel value) {
        JPanel card = new JPanel(new BorderLayout(0, 4));
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(0x4A5060)),
                BorderFactory.createEmptyBorder(10, 14, 10, 14)));
        JLabel t = new JLabel(title);
        t.setForeground(new Color(0x9AA0A6));
        card.add(t, BorderLayout.NORTH);
        card.add(value, BorderLayout.CENTER);
        return card;
    }

    private static DefaultTableModel readOnlyModel(String... columns) {
        return new DefaultTableModel(columns, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
    }

    private static JTable table(DefaultTableModel model) {
        JTable t = new JTable(model);
        t.setRowHeight(26);
        t.setAutoCreateRowSorter(true);
        return t;
    }

    private static JPanel titled(String title, java.awt.Component content) {
        JPanel p = new JPanel(new BorderLayout(0, 6));
        JLabel l = new JLabel(title);
        l.setFont(new Font("Segoe UI", Font.BOLD, 15));
        p.add(l, BorderLayout.NORTH);
        p.add(content, BorderLayout.CENTER);
        return p;
    }
}
