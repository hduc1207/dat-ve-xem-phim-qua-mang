package com.cinema.server.gui;

import com.cinema.server.config.DatabaseManager;
import com.cinema.server.network.ClientSessionRegistry;
import com.cinema.server.repository.BookingRepository;
import com.cinema.server.repository.SeatRepository;
import com.cinema.shared.model.Seat;
import com.cinema.shared.protocol.dto.ServerStatsSnapshot;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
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
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Bảng điều khiển (Dashboard) của Server, cập nhật thời gian thực:
 *  - 4 ô thống kê: Client online, vé đã bán, doanh thu, trạng thái CSDL
 *  - Bảng các Client đang kết nối
 *  - Bảng tình trạng ghế của từng suất chiếu
 *  - Nhật ký sự kiện mạng (client vào/ra, mất kết nối, broadcast ghế)
 *
 * Cách cập nhật: một javax.swing.Timer chạy mỗi 2 giây, lấy dữ liệu ở LUỒNG NỀN (SwingWorker,
 * vì có truy vấn SQL), rồi đổ dữ liệu vào bảng trên EDT.
 */
public class ServerDashboardFrame extends JFrame {

    private static final int REFRESH_MS = 2000;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final DateTimeFormatter SHOW_TIME = DateTimeFormatter.ofPattern("HH:mm dd/MM");

    private final DatabaseManager databaseManager;
    private final ClientSessionRegistry sessionRegistry;
    private final SeatRepository seatRepository;
    private final BookingRepository bookingRepository;

    private final JLabel onlineValue = statValue();
    private final JLabel ticketsValue = statValue();
    private final JLabel revenueValue = statValue();
    private final JLabel dbValue = statValue();

    private final DefaultTableModel clientModel = readOnlyModel(
            "Client ID", "Địa chỉ IP", "Người dùng", "Đang xem suất", "Trạng thái");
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
        super("Cinema Server - Dashboard");
        this.databaseManager = databaseManager;
        this.sessionRegistry = sessionRegistry;
        this.seatRepository = seatRepository;
        this.bookingRepository = bookingRepository;

        JPanel root = new JPanel(new BorderLayout(10, 10));
        root.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        root.add(buildHeader(serverInfo), BorderLayout.NORTH);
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
    }

    // ============================ Dựng giao diện ============================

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
        JSplitPane tables = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                titled("Client đang kết nối", new JScrollPane(table(clientModel))),
                titled("Tình trạng ghế theo suất chiếu", new JScrollPane(table(showtimeModel))));
        tables.setResizeWeight(0.45);

        logArea.setEditable(false);
        logArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        JButton clear = new JButton("Xóa log");
        clear.addActionListener(e -> logArea.setText(""));
        JPanel logPanel = titled("Nhật ký sự kiện", new JScrollPane(logArea));
        JPanel clearRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        clearRow.add(clear);
        logPanel.add(clearRow, BorderLayout.SOUTH);
        logPanel.setPreferredSize(new Dimension(0, 220));

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, tables, logPanel);
        split.setResizeWeight(0.65);
        return split;
    }

    // ============================ Làm mới dữ liệu ============================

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

        clientModel.setRowCount(0);
        for (ClientSessionRegistry.ClientSessionInfo c : s.sessions()) {
            clientModel.addRow(new Object[]{
                    c.clientId(), c.remoteAddress(),
                    c.userEmail() != null ? c.userEmail() : "(khách)",
                    c.viewingShowtimeId() != null ? c.viewingShowtimeId() : "",
                    c.detached() ? "Mất kết nối tạm" : "Online"
            });
        }

        showtimeModel.setRowCount(0);
        for (SeatRepository.ShowtimeSeatStats st : s.showtimes()) {
            showtimeModel.addRow(new Object[]{
                    st.showtimeId(), st.movieTitle(), st.roomName(),
                    st.startTime() != null ? SHOW_TIME.format(st.startTime()) : "",
                    st.availableCount(), st.holdingCount(), st.bookedCount(),
                    st.occupancyPercent() + "%"
            });
        }
    }

    // ============================ Nhật ký ============================

    /** Ghi 1 dòng log; an toàn khi gọi từ bất kỳ luồng nào. */
    public void log(String message) {
        String line = "[" + LocalTime.now().format(TIME) + "] " + message + "\n";
        SwingUtilities.invokeLater(() -> {
            logArea.append(line);
            logArea.setCaretPosition(logArea.getDocument().getLength());
        });
    }

    /** Lắng nghe sự kiện phiên từ ClientSessionRegistry (được gọi trên luồng mạng). */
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
            System.exit(0); // shutdown hook trong ServerApplication sẽ đóng socket, DB...
        }
    }

    // ============================ Hàm phụ ============================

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
