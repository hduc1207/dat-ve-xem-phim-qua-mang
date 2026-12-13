package com.cinema.client.gui;

import com.cinema.client.controller.BookingController;
import com.cinema.client.gui.components.CountdownRing;
import com.cinema.client.gui.components.NetworkPanel;
import com.cinema.client.gui.components.ScreenView;
import com.cinema.client.gui.components.SeatView;
import com.cinema.shared.enums.SeatStatus;
import com.cinema.shared.enums.SeatType;
import com.cinema.shared.exception.CinemaException;
import com.cinema.shared.model.Movie;
import com.cinema.shared.model.Seat;
import com.cinema.shared.model.Showtime;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.dto.BookingResultResponse;
import com.cinema.shared.protocol.dto.HoldSeatResponse;
import com.cinema.shared.protocol.dto.SeatUpdateEvent;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Màn hình 2: Đặt vé.
 *
 *  ┌──────────── Thanh trên: tên người dùng, "Đơn của tôi", "Đăng xuất" ──────────────────────────┐
 *  │ Phim             │                                               │  Đồng hồ giữ ghế (vòng)   │
 *  │ Suất chiếu       │      Màn hình cong + Sơ đồ ghế (realtime)      │  Ghế đã chọn, tổng tiền   │
 *  │ Hoạt động mạng   │                                               │  Giữ / Nhả / Thanh toán   │
 *  └──────────────────┴───────────────────────────────────────────────┴───────────────────────────┘
 *
 * Quy trình đặt vé 2 bước: chọn ghế -> "Giữ ghế" (HOLD_SEATS) -> "Thanh toán" (INIT_PAYMENT...).
 */
public class BookingPanel extends JPanel {

    private static final int PING_INTERVAL_MS = 3000;
    private static final Color VIP_BORDER = new Color(0xBB6BD9);
    private static final Color COUPLE_BORDER = new Color(0xFF6FAF);

    private final MainFrame frame;
    private final NetworkPanel networkPanel;
    private BookingController controller;

    // --- Thanh trên ---
    private final JLabel userLabel = new JLabel();

    // --- Cột trái ---
    private final DefaultListModel<Movie> movieModel = new DefaultListModel<>();
    private final JList<Movie> movieList = new JList<>(movieModel);
    private final DefaultListModel<Showtime> showtimeModel = new DefaultListModel<>();
    private final JList<Showtime> showtimeList = new JList<>(showtimeModel);

    // --- Giữa: sơ đồ ghế ---
    private final JLabel seatTitle = new JLabel("Bấm chọn một suất chiếu bên trái để xem sơ đồ ghế", JLabel.CENTER);
    private final JPanel seatGrid = new JPanel(new GridBagLayout());

    // --- Cột phải ---
    private final CountdownRing countdownRing = new CountdownRing();
    private final JTextArea selectionText = new JTextArea(6, 18);
    private final JLabel totalLabel = new JLabel("Tổng: 0 đ");
    private final JButton holdButton = UiUtils.button("Giữ ghế", UiUtils.SEAT_SELECTED);
    private final JButton releaseButton = UiUtils.button("Nhả ghế", null);
    private final JButton payButton = UiUtils.button("Thanh toán", UiUtils.SUCCESS);

    // --- Dữ liệu ---
    private Movie currentMovie;
    private Showtime currentShowtime;
    private final Map<String, Seat> seats = new LinkedHashMap<>();          // seatId -> trạng thái ghế
    private final Map<String, SeatView> seatViews = new HashMap<>();        // seatId -> ghế vẽ trên sơ đồ
    private final Set<String> selectedSeatIds = new LinkedHashSet<>();      // ghế đang chọn (chưa giữ)

    /** Gửi PING định kỳ để đo độ trễ mạng hiển thị trên khung "Hoạt động mạng". */
    private final Timer pingTimer = new Timer(PING_INTERVAL_MS, e -> measurePing());

    public BookingPanel(MainFrame frame, NetworkPanel networkPanel) {
        this.frame = frame;
        this.networkPanel = networkPanel;
        setLayout(new BorderLayout(10, 10));
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        add(buildTopBar(), BorderLayout.NORTH);
        add(buildLeftColumn(), BorderLayout.WEST);
        add(buildSeatArea(), BorderLayout.CENTER);
        add(buildRightColumn(), BorderLayout.EAST);
    }

    // =========================================================================
    //                              DỰNG GIAO DIỆN
    // =========================================================================

    private JComponent buildTopBar() {
        JPanel bar = new JPanel(new BorderLayout());
        userLabel.setFont(UiUtils.TITLE_FONT);
        bar.add(userLabel, BorderLayout.WEST);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        JButton myBookings = UiUtils.button("Đơn của tôi", null);
        JButton logout = UiUtils.button("Đăng xuất", UiUtils.DANGER);
        myBookings.addActionListener(e -> new MyBookingsDialog(frame, controller).setVisible(true));
        logout.addActionListener(e -> logout());
        right.add(myBookings);
        right.add(logout);
        bar.add(right, BorderLayout.EAST);
        return bar;
    }

    private JComponent buildLeftColumn() {
        movieList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        movieList.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean selected, boolean focus) {
                super.getListCellRendererComponent(list, value, index, selected, focus);
                Movie m = (Movie) value;
                setText("<html><b>" + m.getTitle() + "</b><br><small>" + m.getGenre() + " · "
                        + m.getDurationMinutes() + " phút · " + m.getAgeRating() + "</small></html>");
                setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
                return this;
            }
        });
        movieList.addListSelectionListener(e -> {
            Movie m = movieList.getSelectedValue();
            if (e.getValueIsAdjusting() || m == null || m == currentMovie) {
                return;
            }
            leaveCurrentShowtime(() -> {
                currentMovie = m;
                loadShowtimes(m);
            }, () -> movieList.setSelectedValue(currentMovie, true));
        });

        showtimeList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        showtimeList.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean selected, boolean focus) {
                super.getListCellRendererComponent(list, value, index, selected, focus);
                Showtime s = (Showtime) value;
                setText(UiUtils.dateTime(s.getStartTime()) + "  ·  " + s.getRoomName()
                        + "  ·  " + UiUtils.money(s.getBasePrice()));
                setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
                return this;
            }
        });
        showtimeList.addListSelectionListener(e -> {
            Showtime s = showtimeList.getSelectedValue();
            if (e.getValueIsAdjusting() || s == null || s == currentShowtime) {
                return;
            }
            leaveCurrentShowtime(() -> openShowtime(s),
                    () -> showtimeList.setSelectedValue(currentShowtime, true));
        });

        JPanel col = new JPanel(new GridLayout(3, 1, 0, 10));
        col.setPreferredSize(new Dimension(310, 0));
        col.add(titled("Phim đang chiếu", new JScrollPane(movieList)));
        col.add(titled("Suất chiếu", new JScrollPane(showtimeList)));
        col.add(titled("Hoạt động mạng", networkPanel));
        return col;
    }

    private JComponent buildSeatArea() {
        seatTitle.setFont(UiUtils.HEADER_FONT);

        JPanel top = new JPanel(new BorderLayout(0, 6));
        top.add(seatTitle, BorderLayout.NORTH);
        top.add(new ScreenView(), BorderLayout.SOUTH);

        JPanel gridWrapper = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 10)); // giữ sơ đồ ở giữa
        gridWrapper.add(seatGrid);
        JScrollPane scroll = new JScrollPane(gridWrapper);
        scroll.setBorder(BorderFactory.createEmptyBorder());

        JPanel area = new JPanel(new BorderLayout(0, 6));
        area.add(top, BorderLayout.NORTH);
        area.add(scroll, BorderLayout.CENTER);
        area.add(buildLegend(), BorderLayout.SOUTH);
        return area;
    }

    private JComponent buildLegend() {
        JPanel legend = new JPanel(new FlowLayout(FlowLayout.CENTER, 14, 4));
        legend.add(legendItem(UiUtils.SEAT_AVAILABLE, null, "Trống"));
        legend.add(legendItem(UiUtils.SEAT_SELECTED, null, "Đang chọn"));
        legend.add(legendItem(UiUtils.SEAT_MINE, null, "Tôi đang giữ"));
        legend.add(legendItem(UiUtils.SEAT_OTHER_HOLD, null, "Người khác giữ"));
        legend.add(legendItem(UiUtils.SEAT_BOOKED, null, "Đã bán"));
        legend.add(legendItem(UiUtils.SEAT_AVAILABLE, VIP_BORDER, "VIP"));
        legend.add(legendItem(UiUtils.SEAT_AVAILABLE, COUPLE_BORDER, "Ghế đôi"));
        return legend;
    }

    private JComponent buildRightColumn() {
        selectionText.setEditable(false);
        selectionText.setLineWrap(true);
        totalLabel.setFont(UiUtils.TITLE_FONT);

        holdButton.addActionListener(e -> holdSelectedSeats());
        releaseButton.addActionListener(e -> releaseMySeats());
        payButton.addActionListener(e -> openPayment());

        JPanel buttons = new JPanel(new GridLayout(3, 1, 0, 8));
        buttons.add(holdButton);
        buttons.add(releaseButton);
        buttons.add(payButton);
        for (JButton b : new JButton[]{holdButton, releaseButton, payButton}) {
            b.setPreferredSize(new Dimension(0, 38));
        }

        JPanel info = new JPanel(new BorderLayout(0, 8));
        info.add(new JScrollPane(selectionText), BorderLayout.CENTER);
        info.add(totalLabel, BorderLayout.SOUTH);

        JPanel col = new JPanel(new BorderLayout(0, 12));
        col.setPreferredSize(new Dimension(270, 0));
        col.add(countdownRing, BorderLayout.NORTH);
        col.add(titled("Ghế của bạn", info), BorderLayout.CENTER);
        col.add(buttons, BorderLayout.SOUTH);
        return col;
    }

    // =========================================================================
    //                        BẮT ĐẦU / KẾT THÚC PHIÊN
    // =========================================================================

    /** Gọi khi vừa đăng nhập xong. */
    public void start(BookingController controller, User user) {
        this.controller = controller;
        userLabel.setText("Xin chào, " + user.getFullName());
        countdownRing.setTotalSeconds(frame.getHoldDurationSeconds());
        countdownRing.reset();
        clearSeatMap();
        loadMovies();
        pingTimer.start();
        measurePing();
    }

    /** Gọi khi quay về màn hình đăng nhập. */
    public void stop() {
        pingTimer.stop();
        currentMovie = null;
        currentShowtime = null;
        movieModel.clear();
        showtimeModel.clear();
        clearSeatMap();
    }

    private void logout() {
        frame.call(this, "LOGOUT", () -> {
            controller.logout();
            return true;
        }, ok -> frame.showLoginScreen(null), err -> frame.showLoginScreen(null));
    }

    /** Đo độ trễ: gửi PING và tính thời gian tới khi nhận PONG (không ghi vào danh sách cho đỡ rối). */
    private void measurePing() {
        BookingController c = controller;
        if (c == null || !c.isConnected()) {
            return;
        }
        UiUtils.runAsync(this, () -> {
            long t0 = System.nanoTime();
            c.ping();
            return (System.nanoTime() - t0) / 1_000_000;
        }, networkPanel::setPing, err -> networkPanel.setPingFailed());
    }

    // =========================================================================
    //                    TẢI PHIM / SUẤT CHIẾU / SƠ ĐỒ GHẾ
    // =========================================================================

    private void loadMovies() {
        frame.call(this, "GET_MOVIES", controller::getMovies, movies -> {
            movieModel.clear();
            movies.forEach(movieModel::addElement);
            if (!movieModel.isEmpty()) {
                movieList.setSelectedIndex(0); // tự chọn phim đầu tiên -> tải suất chiếu
            }
        });
    }

    private void loadShowtimes(Movie movie) {
        frame.call(this, "GET_SHOWTIMES", () -> controller.getShowtimes(movie.getId()), list -> {
            showtimeModel.clear();
            list.forEach(showtimeModel::addElement);
            if (!showtimeModel.isEmpty()) {
                showtimeList.setSelectedIndex(0); // tự chọn suất đầu tiên -> hiện sơ đồ ghế
            } else {
                currentShowtime = null;
                clearSeatMap();
                seatTitle.setText("Phim này chưa có suất chiếu");
            }
        });
    }

    /**
     * Sửa lỗi #5: trước khi rời suất chiếu đang xem (đổi phim / đổi suất), nếu còn ghế đang giữ
     * thì hỏi người dùng. Đồng ý -> nhả ghế rồi mới chuyển; không đồng ý -> giữ nguyên lựa chọn cũ.
     * Nhờ vậy không còn trường hợp ghế bị giữ ở suất A mà người dùng không thể thanh toán/nhả được.
     */
    private void leaveCurrentShowtime(Runnable proceed, Runnable stay) {
        List<String> mine = currentShowtime != null && controller != null ? myHeldSeatIds() : List.of();
        if (mine.isEmpty()) {
            proceed.run();
            return;
        }
        int choice = JOptionPane.showConfirmDialog(this,
                "Bạn đang giữ ghế " + String.join(", ", mine) + " ở suất chiếu hiện tại.\n"
                        + "Chuyển sang suất khác sẽ NHẢ các ghế này. Tiếp tục?",
                "Đổi suất chiếu", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        if (choice != JOptionPane.YES_OPTION) {
            stay.run();
            return;
        }
        String oldShowtimeId = currentShowtime.getId();
        frame.call(this, "RELEASE_SEATS", () -> controller.releaseSeats(oldShowtimeId, mine), ok -> {
            countdownRing.reset();
            proceed.run();
        }, err -> {
            UiUtils.showError(this, err);
            stay.run();
        });
    }

    private void openShowtime(Showtime showtime) {
        currentShowtime = showtime;
        selectedSeatIds.clear();
        reloadSeats();
    }

    /** Tải lại toàn bộ ghế của suất đang xem từ Server (GET_SEATS). */
    public void reloadSeats() {
        if (currentShowtime == null || controller == null) {
            return;
        }
        String showtimeId = currentShowtime.getId();
        frame.call(this, "GET_SEATS", () -> controller.getSeats(showtimeId), list -> {
            if (currentShowtime == null || !currentShowtime.getId().equals(showtimeId)) {
                return; // người dùng đã chọn suất khác trong lúc chờ
            }
            seats.clear();
            list.forEach(s -> seats.put(s.getSeatId(), s));
            selectedSeatIds.removeIf(id -> !isAvailable(seats.get(id)));
            buildSeatGrid();
        });
    }

    /** Vẽ lại lưới ghế: mỗi ghế đặt theo (hàng, cột), có lối đi ở giữa phòng. */
    private void buildSeatGrid() {
        seatGrid.removeAll();
        seatViews.clear();
        seatTitle.setText(currentShowtime.getMovieTitle() + "  —  " + currentShowtime.getRoomName()
                + "  —  " + UiUtils.dateTime(currentShowtime.getStartTime()));

        List<Seat> sorted = new ArrayList<>(seats.values());
        sorted.sort(Comparator.comparingInt(Seat::getRowIndex).thenComparingInt(Seat::getColIndex));
        int maxCol = sorted.stream().mapToInt(Seat::getColIndex).max().orElse(0);
        int aisleCol = (maxCol + 1) / 2;   // cột bắt đầu nửa phải -> chừa lối đi

        GridBagConstraints c = new GridBagConstraints();
        Set<Integer> labelledRows = new HashSet<>();
        for (Seat seat : sorted) {
            c.gridy = seat.getRowIndex();
            if (labelledRows.add(seat.getRowIndex())) { // nhãn tên hàng ở 2 bên
                c.gridx = 0;
                c.insets = new Insets(3, 3, 3, 10);
                seatGrid.add(rowLabel(seat.getRowLabel()), c);
                c.gridx = maxCol + 2;
                c.insets = new Insets(3, 10, 3, 3);
                seatGrid.add(rowLabel(seat.getRowLabel()), c);
            }
            c.gridx = seat.getColIndex() + 1;
            c.insets = new Insets(3, seat.getColIndex() == aisleCol ? 28 : 3, 3, 3);
            String seatId = seat.getSeatId();
            SeatView view = new SeatView(seatId, seat.getType() == SeatType.COUPLE, () -> onSeatClicked(seatId));
            seatViews.put(seatId, view);
            seatGrid.add(view, c);
            paintSeat(seat);
        }
        seatGrid.revalidate();
        seatGrid.repaint();
        updateSelectionInfo();
    }

    private void clearSeatMap() {
        seats.clear();
        seatViews.clear();
        selectedSeatIds.clear();
        seatGrid.removeAll();
        seatGrid.revalidate();
        seatGrid.repaint();
        seatTitle.setText("Bấm chọn một suất chiếu bên trái để xem sơ đồ ghế");
        countdownRing.reset();
        updateSelectionInfo();
    }

    /** Tô màu 1 ghế theo trạng thái hiện tại. */
    private void paintSeat(Seat seat) {
        SeatView view = seatViews.get(seat.getSeatId());
        if (view == null) {
            return;
        }
        Color color;
        String state;
        if (selectedSeatIds.contains(seat.getSeatId())) {
            color = UiUtils.SEAT_SELECTED;
            state = "Đang chọn";
        } else if (seat.getStatus() == SeatStatus.BOOKED) {
            color = UiUtils.SEAT_BOOKED;
            state = "Đã bán";
        } else if (controller.isMyHeldSeat(seat)) {
            color = UiUtils.SEAT_MINE;
            state = "Bạn đang giữ";
        } else if (isAvailable(seat)) {
            color = UiUtils.SEAT_AVAILABLE;
            state = "Trống";
        } else {
            color = UiUtils.SEAT_OTHER_HOLD;
            state = "Người khác đang giữ";
        }
        Color border = seat.getType() == SeatType.VIP ? VIP_BORDER
                : seat.getType() == SeatType.COUPLE ? COUPLE_BORDER : null;
        view.setColors(color, color == UiUtils.SEAT_MINE ? Color.BLACK : Color.WHITE, border);
        view.setToolTipText(seat.getSeatId() + " · " + seat.getType().getDisplayName()
                + " · " + UiUtils.money(seat.getPrice()) + " · " + state);
    }

    /** Ghế còn trống (kể cả ghế "đang giữ" nhưng đã quá hạn — so theo GIỜ SERVER, sửa lỗi #6). */
    private boolean isAvailable(Seat seat) {
        if (seat == null) {
            return false;
        }
        if (seat.getStatus() == SeatStatus.AVAILABLE) {
            return true;
        }
        return seat.getStatus() == SeatStatus.HOLDING && seat.getHoldExpiresAt() != null
                && seat.getHoldExpiresAt().isBefore(controller.serverNow());
    }

    private void onSeatClicked(String seatId) {
        Seat seat = seats.get(seatId);
        if (seat == null) {
            return;
        }
        if (selectedSeatIds.contains(seatId)) {
            selectedSeatIds.remove(seatId);
        } else if (isAvailable(seat)) {
            selectedSeatIds.add(seatId);
        } else {
            return; // ghế đã bán / người khác giữ / mình đang giữ: không làm gì
        }
        paintSeat(seat);
        updateSelectionInfo();
    }

    // =========================================================================
    //                     SỰ KIỆN REALTIME TỪ SERVER (đã ở EDT)
    // =========================================================================

    /**
     * Server đẩy SEAT_UPDATED: chỉ cập nhật những ghế thay đổi, cho ghế đó nháy sáng,
     * và hiện thông báo nếu thay đổi do NGƯỜI KHÁC gây ra.
     */
    public void applySeatUpdate(SeatUpdateEvent event) {
        if (currentShowtime == null || !currentShowtime.getId().equals(event.getShowtimeId())) {
            return;
        }
        List<String> takenByOthers = new ArrayList<>();
        List<String> freedSeats = new ArrayList<>();
        List<String> lostSelection = new ArrayList<>();
        for (Seat updated : event.getUpdatedSeats()) {
            String id = updated.getSeatId();
            Seat before = seats.put(id, updated);
            boolean wasMine = before != null && controller.isMyHeldSeat(before);
            boolean mine = controller.isMyHeldSeat(updated);
            // Gói push của CHÍNH lệnh giữ ghế của mình có thể đến trước phản hồi HOLD_SEATS:
            // ghế đang chọn chuyển sang "mình giữ" là bình thường, chỉ báo "bị lấy mất" khi người khác giữ/mua.
            if (!isAvailable(updated) && selectedSeatIds.remove(id) && !mine) {
                lostSelection.add(id);
            }
            if (!mine && !wasMine) {   // thay đổi do người khác gây ra
                if (isAvailable(updated)) {
                    freedSeats.add(id);
                } else {
                    takenByOthers.add(id);
                }
                SeatView view = seatViews.get(id);
                if (view != null) {
                    view.flash();
                }
            }
            paintSeat(updated);
        }
        updateSelectionInfo();

        if (!lostSelection.isEmpty()) {
            frame.toast("Ghế <b>" + String.join(", ", lostSelection)
                    + "</b> bạn đang chọn vừa bị người khác lấy mất!", UiUtils.DANGER);
        } else if (!takenByOthers.isEmpty()) {
            frame.toast("Ghế <b>" + String.join(", ", takenByOthers) + "</b> vừa được người khác giữ/mua",
                    UiUtils.SEAT_OTHER_HOLD);
        }
        if (!freedSeats.isEmpty()) {
            frame.toast("Ghế <b>" + String.join(", ", freedSeats) + "</b> vừa trống trở lại", UiUtils.SUCCESS);
        }
    }

    public void showCountdown(long remainingSeconds) {
        countdownRing.setRemaining(remainingSeconds);
    }

    public void onHoldExpired() {
        countdownRing.reset();
        frame.toast("Hết thời gian giữ ghế! Ghế đã được trả lại cho người khác.", UiUtils.DANGER);
        reloadSeats();
    }

    // =========================================================================
    //                           GIỮ GHẾ / NHẢ GHẾ / THANH TOÁN
    // =========================================================================

    private List<String> myHeldSeatIds() {
        List<String> ids = new ArrayList<>();
        for (Seat s : seats.values()) {
            if (controller.isMyHeldSeat(s)) {
                ids.add(s.getSeatId());
            }
        }
        return ids;
    }

    private void holdSelectedSeats() {
        if (currentShowtime == null || selectedSeatIds.isEmpty()) {
            frame.toast("Hãy bấm chọn ít nhất 1 ghế trống trên sơ đồ.", UiUtils.SEAT_OTHER_HOLD);
            return;
        }
        String showtimeId = currentShowtime.getId();
        List<String> ids = new ArrayList<>(selectedSeatIds);
        holdButton.setEnabled(false);
        frame.call(this, "HOLD_SEATS", () -> controller.holdSeats(showtimeId, ids),
                (HoldSeatResponse res) -> {
                    holdButton.setEnabled(true);
                    selectedSeatIds.clear();
                    for (Seat s : res.getHeldSeats()) {
                        seats.put(s.getSeatId(), s);
                        paintSeat(s);
                    }
                    updateSelectionInfo();
                    frame.toast("Đã giữ ghế <b>" + String.join(", ", ids) + "</b>. Hãy thanh toán trước khi hết giờ!",
                            UiUtils.SEAT_MINE);
                },
                err -> {
                    holdButton.setEnabled(true);
                    UiUtils.showError(this, err);
                    if (err instanceof CinemaException) {
                        reloadSeats(); // có ghế vừa bị người khác lấy -> tải lại sơ đồ
                    }
                });
    }

    private void releaseMySeats() {
        List<String> mine = myHeldSeatIds();
        if (mine.isEmpty()) {
            selectedSeatIds.clear();
            seats.values().forEach(this::paintSeat);
            updateSelectionInfo();
            return;
        }
        String showtimeId = currentShowtime.getId();
        frame.call(this, "RELEASE_SEATS", () -> controller.releaseSeats(showtimeId, mine), ok -> {
            countdownRing.reset();
            frame.toast("Đã nhả ghế " + String.join(", ", mine), UiUtils.MUTED);
            reloadSeats();
        });
    }

    private void openPayment() {
        List<String> mine = myHeldSeatIds();
        if (mine.isEmpty()) {
            frame.toast("Bạn cần bấm <b>Giữ ghế</b> trước khi thanh toán.", UiUtils.SEAT_OTHER_HOLD);
            return;
        }
        BigDecimal total = mine.stream().map(id -> seats.get(id).getPrice())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        PaymentDialog dialog = new PaymentDialog(frame, controller, currentShowtime, mine, total);
        dialog.setVisible(true); // hộp thoại modal: chờ đến khi đóng
        BookingResultResponse result = dialog.getResult();
        if (result != null) {
            countdownRing.reset();
            frame.showTickets(result);
        } else {
            reloadSeats();
        }
    }

    /** Cập nhật khung "Ghế của bạn" và tổng tiền. */
    private void updateSelectionInfo() {
        StringBuilder sb = new StringBuilder();
        BigDecimal total = BigDecimal.ZERO;

        List<String> mine = controller != null ? myHeldSeatIds() : List.of();
        if (!mine.isEmpty()) {
            sb.append("ĐANG GIỮ:\n");
            for (String id : mine) {
                Seat s = seats.get(id);
                sb.append("  ").append(id).append(" - ").append(s.getType().getDisplayName())
                        .append(" - ").append(UiUtils.money(s.getPrice())).append('\n');
                total = total.add(s.getPrice());
            }
        }
        if (!selectedSeatIds.isEmpty()) {
            sb.append("ĐANG CHỌN (chưa giữ):\n");
            for (String id : selectedSeatIds) {
                Seat s = seats.get(id);
                sb.append("  ").append(id).append(" - ").append(UiUtils.money(s.getPrice())).append('\n');
                total = total.add(s.getPrice());
            }
        }
        if (sb.length() == 0) {
            sb.append("Bấm vào ghế trống trên sơ đồ để chọn.");
        }
        selectionText.setText(sb.toString());
        totalLabel.setText("Tổng: " + UiUtils.money(total));
        if (mine.isEmpty() && controller != null && controller.getHoldExpiresAt() == null) {
            countdownRing.reset();
        }
    }

    // =========================================================================

    private static JLabel rowLabel(String text) {
        JLabel l = new JLabel(text, JLabel.CENTER);
        l.setFont(UiUtils.HEADER_FONT);
        l.setForeground(UiUtils.MUTED);
        return l;
    }

    private static JComponent titled(String title, JComponent content) {
        JPanel p = new JPanel(new BorderLayout(0, 6));
        p.add(UiUtils.header(title), BorderLayout.NORTH);
        p.add(content, BorderLayout.CENTER);
        return p;
    }

    private static JComponent legendItem(Color color, Color border, String text) {
        JLabel box = new JLabel("    ");
        box.setOpaque(true);
        box.setBackground(color);
        if (border != null) {
            box.setBorder(BorderFactory.createLineBorder(border, 2));
        }
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        p.add(box);
        p.add(new JLabel(text));
        return p;
    }
}
