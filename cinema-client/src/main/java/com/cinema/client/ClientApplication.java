package com.cinema.client;

import com.cinema.client.config.ClientConfig;
import com.cinema.client.controller.BookingController;
import com.cinema.client.controller.ClientEventListener;
import com.cinema.shared.enums.PaymentMethod;
import com.cinema.shared.enums.SeatStatus;
import com.cinema.shared.exception.CinemaException;
import com.cinema.shared.model.Movie;
import com.cinema.shared.model.Seat;
import com.cinema.shared.model.Showtime;
import com.cinema.shared.model.Ticket;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.DiscoveryProtocol;
import com.cinema.shared.protocol.dto.BookingResultResponse;
import com.cinema.shared.protocol.dto.HoldSeatResponse;
import com.cinema.shared.protocol.dto.PaymentInitResponse;
import com.cinema.shared.protocol.dto.SeatUpdateEvent;
import com.cinema.shared.util.ConsoleEncoding;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Ứng dụng Console tương tác của Cinema Client phục vụ demo trực tiếp trước khi
 * dựng GUI Swing:
 * hỗ trợ tự tìm Server trong mạng LAN (UDP), kết nối TLS, đăng ký/đăng nhập
 * (Session Token),
 * xem sơ đồ ghế realtime, giữ/nhả ghế, thanh toán và quan sát Auto-Reconnect.
 */
public class ClientApplication {

    static {
        ConsoleEncoding.ensureUtf8();
    }

    private record ServerTarget(String host, int port, boolean tlsEnabled) {
    }

    public static void main(String[] args) {
        ClientConfig clientConfig = new ClientConfig();
        System.out.println("============================================================");
        System.out.println("      CINEMA BOOKING CLIENT - DEMO CONSOLE TƯƠNG TÁC        ");
        System.out.println("============================================================");

        ServerTarget target = resolveServerTarget(args, clientConfig);
        System.out.printf("[Kết nối] Đang kết nối tới %s:%d (TLS=%s)...%n",
                target.host(), target.port(), target.tlsEnabled() ? "ON" : "OFF");

        AtomicReference<String> pendingBookingId = new AtomicReference<>();

        try (BookingController controller = new BookingController(
                clientConfig.createServerConnection(target.tlsEnabled()));
                Scanner scanner = new Scanner(System.in, StandardCharsets.UTF_8)) {

            controller.addListener(createEventListener(controller, pendingBookingId));
            controller.connect(target.host(), target.port());

            System.out.printf("[Kết nối] Thành công! ClientId = %s | TLS = %s%n",
                    controller.getClientId(),
                    controller.isTlsEnabled() ? "ENABLED" : "DISABLED");

            runInteractiveLoop(controller, clientConfig, scanner, pendingBookingId);
        } catch (CinemaException e) {
            System.err.printf("[Lỗi kết nối] (%s): %s%n", e.getErrorCode(), e.getMessage());
            System.err.printf("Hãy đảm bảo ServerApplication đang chạy trên %s:%d.%n", target.host(), target.port());
            System.exit(1);
        }
    }

    private static ServerTarget resolveServerTarget(String[] args, ClientConfig clientConfig) {
        String host = clientConfig.getServerHost();
        int port = clientConfig.getServerPort();
        boolean useTls = clientConfig.isTlsEnabled();

        if (args.length > 0) {
            host = args[0];
            if (args.length > 1) {
                port = Integer.parseInt(args[1]);
            }
            System.out.println("[Cấu hình] Dùng địa chỉ chỉ định: " + host + ":" + port);
            return new ServerTarget(host, port, useTls);
        }

        if (clientConfig.isDiscoveryEnabled()) {
            System.out.printf("[UDP Discovery] Đang quét LAN tại cổng UDP %d (timeout %dms)...%n",
                    clientConfig.getDiscoveryUdpPort(), clientConfig.getDiscoveryTimeoutMs());
            try {
                List<DiscoveryProtocol.DiscoveredServer> discovered = BookingController.discoverLanServers(
                        clientConfig.getDiscoveryUdpPort(),
                        clientConfig.getDiscoveryTimeoutMs(),
                        clientConfig.isDiscoveryIncludeLoopback());
                if (!discovered.isEmpty()) {
                    System.out.println("[UDP Discovery] Tìm thấy " + discovered.size() + " Server:");
                    for (DiscoveryProtocol.DiscoveredServer item : discovered) {
                        System.out.println("  * " + item);
                    }
                    DiscoveryProtocol.DiscoveredServer chosen = discovered.get(0);
                    return new ServerTarget(chosen.host(), chosen.tcpPort(), chosen.tlsEnabled());
                }
                System.out.println("[UDP Discovery] Không có phản hồi, dùng mặc định " + host + ":" + port);
            } catch (CinemaException e) {
                System.out.println(
                        "[UDP Discovery] Thất bại (" + e.getMessage() + "), dùng mặc định " + host + ":" + port);
            }
        }
        return new ServerTarget(host, port, useTls);
    }

    private static ClientEventListener createEventListener(BookingController controller,
            AtomicReference<String> pendingBookingId) {
        return new ClientEventListener() {
            @Override
            public void onConnected(String clientId, int holdDurationSeconds) {
                System.out.printf("%n[SỰ KIỆN] Đã nhận WELCOME: clientId=%s, holdTTL=%ds%n",
                        clientId, holdDurationSeconds);
            }

            @Override
            public void onDisconnected(String reason) {
                System.out.println("\n[MẠNG] Mất kết nối: " + reason);
            }

            @Override
            public void onReconnecting(int attempt, int maxAttempts, long delayMillis) {
                System.out.printf("%n[MẠNG] Đang tự kết nối lại lần %d/%d (chờ %dms)...%n",
                        attempt, maxAttempts, delayMillis);
            }

            @Override
            public void onReconnected(String clientId, User restoredUser) {
                String userInfo = restoredUser != null ? restoredUser.getEmail() : "Khách";
                System.out.printf("%n[MẠNG] Đã khôi phục kết nối thành công! clientId=%s | User=%s%n",
                        clientId, userInfo);
            }

            @Override
            public void onSessionExpired(String reason) {
                pendingBookingId.set(null);
                System.out.println("\n[PHIÊN] Phiên làm việc đã hết hạn: " + reason + ". Vui lòng đăng nhập lại.");
            }

            @Override
            public void onReconnectFailed(String reason) {
                System.out.println("\n[MẠNG] Tự kết nối lại thất bại: " + reason);
            }

            @Override
            public void onSeatsUpdated(SeatUpdateEvent event) {
                if (event == null || event.getUpdatedSeats() == null) {
                    return;
                }
                StringBuilder sb = new StringBuilder();
                sb.append("\n[PUSH - SEAT_UPDATED] Suất ").append(event.getShowtimeId()).append(": ");
                for (Seat seat : event.getUpdatedSeats()) {
                    String ownerNote = "";
                    if (seat.getStatus() == SeatStatus.HOLDING) {
                        ownerNote = controller.isMyHeldSeat(seat) ? " [CỦA TÔI]" : " [NGƯỜI KHÁC]";
                    }
                    sb.append(seat.getSeatId()).append("->").append(seat.getStatus()).append(ownerNote).append("; ");
                }
                System.out.println(sb);
            }

            @Override
            public void onBookingCompleted(BookingResultResponse result) {
                pendingBookingId.set(null);
                System.out.println("\n[PUSH - BOOKING_COMPLETED] Đơn " + result.getBookingId()
                        + " đã hoàn tất (" + result.getStatus() + "): " + result.getMessage());
                printTickets(result.getTickets());
            }

            @Override
            public void onHoldCountdownTick(long remainingSeconds) {
                if (remainingSeconds == 60 || remainingSeconds == 30 || remainingSeconds == 10) {
                    System.out.printf("%n[TTL] Ghế đang giữ sẽ hết hạn sau %d giây!%n", remainingSeconds);
                }
            }

            @Override
            public void onHoldExpired() {
                System.out.println("\n[TTL] Đã hết thời gian giữ ghế!");
            }
        };
    }

    private static void runInteractiveLoop(BookingController controller,
            ClientConfig clientConfig,
            Scanner scanner,
            AtomicReference<String> pendingBookingId) {
        while (true) {
            printMenu(controller, pendingBookingId.get());
            String choice = readLine(scanner, "Chọn chức năng (0-10): ");
            if (choice == null || "0".equals(choice)) {
                System.out.println("Đang ngắt kết nối (DISCONNECT) và thoát...");
                break;
            }

            try {
                switch (choice) {
                    case "1" -> handleRegister(controller, scanner);
                    case "2" -> handleLogin(controller, scanner);
                    case "3" -> handleLogout(controller, pendingBookingId);
                    case "4" -> handleBrowseMoviesAndShowtimes(controller, scanner);
                    case "5" -> handleViewSeats(controller, scanner);
                    case "6" -> handleHoldSeats(controller, scanner);
                    case "7" -> handleReleaseSeats(controller, scanner);
                    case "8" -> handlePayment(controller, scanner, pendingBookingId);
                    case "9" -> handleBookingManagement(controller, scanner, pendingBookingId);
                    case "10" -> handleNetworkDiagnostics(controller, clientConfig);
                    default -> System.out.println("Lựa chọn không hợp lệ. Vui lòng nhập số từ 0 đến 10.");
                }
            } catch (CinemaException e) {
                System.out.printf("[LỖI %s] %s%n", e.getErrorCode(), e.getMessage());
                if (e.getAffectedSeatIds() != null && !e.getAffectedSeatIds().isEmpty()) {
                    System.out.println("  Ghế liên quan: " + String.join(", ", e.getAffectedSeatIds()));
                }
            } catch (Exception e) {
                System.out.println("[LỖI] " + e.getMessage());
            }
        }
    }

    private static void printMenu(BookingController controller, String bookingId) {
        User user = controller.getCurrentUser();
        String userLabel = user != null ? user.getFullName() + " <" + user.getEmail() + ">" : "Chưa đăng nhập";
        String tokenLabel = controller.getSessionToken() != null ? "CÓ" : "KHÔNG";
        String showtimeLabel = controller.getCurrentShowtimeId() != null ? controller.getCurrentShowtimeId()
                : "Chưa chọn";
        String bookingLabel = bookingId != null ? bookingId : "Không";

        System.out.println("\n------------------------------------------------------------");
        System.out.printf("Kết nối: %s | TLS: %s | ClientId: %s | Token: %s%n",
                controller.isConnected() ? "ONLINE" : "OFFLINE/RECONNECTING",
                controller.isTlsEnabled() ? "ON" : "OFF",
                controller.getClientId(),
                tokenLabel);
        System.out.printf("Tài khoản: %s | Suất: %s | Đơn chờ: %s%n", userLabel, showtimeLabel, bookingLabel);
        System.out.println("------------------------------------------------------------");
        System.out.println("  1. Đăng ký tài khoản (REGISTER)");
        System.out.println("  2. Đăng nhập (LOGIN - nhận Session Token)");
        System.out.println("  3. Đăng xuất (LOGOUT)");
        System.out.println("  4. Xem danh sách Phim & chọn Suất chiếu");
        System.out.println("  5. Xem sơ đồ ghế suất chiếu hiện tại");
        System.out.println("  6. Giữ ghế (HOLD_SEATS)");
        System.out.println("  7. Nhả ghế đang giữ (RELEASE_SEATS)");
        System.out.println("  8. Khởi tạo & Xác nhận thanh toán (INIT/CONFIRM_PAYMENT)");
        System.out.println("  9. Kiểm tra trạng thái / Hủy đơn đặt vé");
        System.out.println(" 10. Kiểm tra mạng (PING + Quét lại UDP LAN)");
        System.out.println("  0. Thoát (DISCONNECT)");
    }

    private static void handleRegister(BookingController controller, Scanner scanner) throws CinemaException {
        String fullName = readRequired(scanner, "Họ tên: ");
        String email = readRequired(scanner, "Email: ");
        String phone = readRequired(scanner, "Số điện thoại: ");
        String password = readRequired(scanner, "Mật khẩu (>= 6 ký tự): ");

        User registered = controller.register(fullName, email, phone, password);
        System.out.println("Đăng ký & đăng nhập thành công! Xin chào " + registered.getFullName()
                + " (Session Token đã được lưu).");
    }

    private static void handleLogin(BookingController controller, Scanner scanner) throws CinemaException {
        String email = readRequired(scanner, "Email: ");
        String password = readRequired(scanner, "Mật khẩu: ");

        User loggedIn = controller.login(email, password);
        System.out.println("Đăng nhập thành công! Xin chào " + loggedIn.getFullName()
                + " (Role=" + loggedIn.getRole() + ", Session Token đã sẵn sàng).");
    }

    private static void handleLogout(BookingController controller, AtomicReference<String> pendingBookingId)
            throws CinemaException {
        controller.logout();
        pendingBookingId.set(null);
        System.out.println("Đã đăng xuất và hủy Session Token.");
    }

    private static void handleBrowseMoviesAndShowtimes(BookingController controller, Scanner scanner)
            throws CinemaException {
        List<Movie> movies = controller.getMovies();
        if (movies.isEmpty()) {
            System.out.println("Hiện chưa có phim nào trong CSDL.");
            return;
        }
        System.out.println("\n=== DANH SÁCH PHIM ===");
        for (int i = 0; i < movies.size(); i++) {
            Movie m = movies.get(i);
            System.out.printf("  %d. [%s] %s - Thể loại: %s%n", i + 1, m.getId(), m, m.getGenre());
        }

        String movieInput = readLine(scanner, "Nhập số thứ tự hoặc mã phim (Enter để quay lại): ");
        if (movieInput == null || movieInput.isBlank()) {
            return;
        }
        String movieId = resolveMovieId(movieInput, movies);
        List<Showtime> showtimes = controller.getShowtimes(movieId);
        if (showtimes.isEmpty()) {
            System.out.println("Phim " + movieId + " chưa có suất chiếu nào.");
            return;
        }

        System.out.println("\n=== SUẤT CHIẾU CỦA PHIM " + movieId + " ===");
        for (int i = 0; i < showtimes.size(); i++) {
            Showtime st = showtimes.get(i);
            System.out.printf("  %d. [%s] %s%n", i + 1, st.getId(), st);
        }

        String showInput = readLine(scanner, "Nhập số thứ tự hoặc mã suất để xem sơ đồ ghế (Enter để bỏ qua): ");
        if (showInput != null && !showInput.isBlank()) {
            String showtimeId = resolveShowtimeId(showInput, showtimes);
            List<Seat> seats = controller.getSeats(showtimeId);
            renderSeatMap(showtimeId, seats, controller);
        }
    }

    private static void handleViewSeats(BookingController controller, Scanner scanner) throws CinemaException {
        String showtimeId = resolveOrPromptShowtimeId(controller, scanner);
        if (showtimeId == null) {
            return;
        }
        List<Seat> seats = controller.getSeats(showtimeId);
        renderSeatMap(showtimeId, seats, controller);
    }

    private static void handleHoldSeats(BookingController controller, Scanner scanner) throws CinemaException {
        String showtimeId = resolveOrPromptShowtimeId(controller, scanner);
        if (showtimeId == null) {
            return;
        }
        List<String> seatIds = readSeatList(scanner, "Nhập mã ghế muốn giữ (ví dụ A1,A2): ");
        if (seatIds.isEmpty()) {
            System.out.println("Chưa nhập mã ghế nào.");
            return;
        }
        HoldSeatResponse holdRes = controller.holdSeats(showtimeId, seatIds);
        System.out.printf("Đã giữ thành công %d ghế (%s) | Tổng tiền dự kiến: %s VND | Hết hạn lúc: %s%n",
                holdRes.getHeldSeats().size(),
                String.join(", ", seatIds),
                holdRes.getTotalAmount(),
                holdRes.getHoldExpiresAt());
    }

    private static void handleReleaseSeats(BookingController controller, Scanner scanner) throws CinemaException {
        String showtimeId = resolveOrPromptShowtimeId(controller, scanner);
        if (showtimeId == null) {
            return;
        }
        List<String> seatIds = readSeatList(scanner, "Nhập mã ghế muốn nhả (ví dụ A1,A2): ");
        if (seatIds.isEmpty()) {
            System.out.println("Chưa nhập mã ghế nào.");
            return;
        }
        boolean ok = controller.releaseSeats(showtimeId, seatIds);
        System.out.println(ok ? "Đã nhả ghế thành công." : "Không có ghế nào thuộc quyền giữ của bạn được nhả.");
    }

    private static void handlePayment(BookingController controller,
            Scanner scanner,
            AtomicReference<String> pendingBookingId) throws CinemaException {
        String showtimeId = resolveOrPromptShowtimeId(controller, scanner);
        if (showtimeId == null) {
            return;
        }
        List<String> seatIds = readSeatList(scanner, "Nhập các mã ghế đang giữ cần thanh toán (ví dụ A1,A2): ");
        if (seatIds.isEmpty()) {
            System.out.println("Chưa nhập mã ghế nào.");
            return;
        }

        System.out.println("Phương thức thanh toán: 1. MOCK (chốt ngay) | 2. VNPAY | 3. MOMO");
        String methodChoice = readLine(scanner, "Chọn (mặc định 1): ");
        PaymentMethod method = switch (methodChoice == null ? "1" : methodChoice) {
            case "2" -> PaymentMethod.VNPAY;
            case "3" -> PaymentMethod.MOMO;
            default -> PaymentMethod.MOCK;
        };

        User customer = controller.getCurrentUser();
        if (customer == null) {
            String fullName = readRequired(scanner, "Họ tên khách hàng: ");
            String email = readRequired(scanner, "Email nhận vé QR: ");
            String phone = readRequired(scanner, "Số điện thoại: ");
            customer = new User(null, fullName, email, phone);
        }

        PaymentInitResponse initRes = controller.initPayment(showtimeId, seatIds, customer, method);
        pendingBookingId.set(initRes.getBookingId());

        System.out.println("\n=== ĐÃ TẠO ĐƠN CHỜ THANH TOÁN ===");
        System.out.println("  Booking ID : " + initRes.getBookingId());
        System.out.println("  Số tiền    : " + initRes.getTotalAmount() + " VND");
        System.out.println("  Phương thức: " + initRes.getPaymentMethod());
        if (initRes.getPaymentUrl() != null) {
            System.out.println("  URL cổng TT: " + initRes.getPaymentUrl());
        }
        System.out.println("  QR Data    : " + initRes.getQrData());

        if (method == PaymentMethod.MOCK) {
            String confirm = readLine(scanner, "Xác nhận thanh toán MOCK ngay? (y/n, mặc định y): ");
            if (confirm == null || confirm.isBlank() || confirm.equalsIgnoreCase("y")) {
                BookingResultResponse result = controller.confirmMockPayment(initRes.getBookingId());
                pendingBookingId.set(null);
                System.out.println("Thanh toán thành công: " + result.getMessage());
                printTickets(result.getTickets());
            }
        }
    }

    private static void handleBookingManagement(BookingController controller,
            Scanner scanner,
            AtomicReference<String> pendingBookingId) throws CinemaException {
        String current = pendingBookingId.get();
        String bookingId = readLine(scanner, current != null
                ? "Nhập Booking ID (Enter để dùng " + current + "): "
                : "Nhập Booking ID: ");
        if ((bookingId == null || bookingId.isBlank()) && current != null) {
            bookingId = current;
        }
        if (bookingId == null || bookingId.isBlank()) {
            System.out.println("Chưa có Booking ID.");
            return;
        }

        String action = readLine(scanner, "Chọn thao tác: 1. Kiểm tra trạng thái | 2. Hủy đơn: ");
        if ("2".equals(action)) {
            boolean cancelled = controller.cancelBooking(bookingId);
            if (cancelled && bookingId.equals(pendingBookingId.get())) {
                pendingBookingId.set(null);
            }
            System.out.println(cancelled ? "Đã hủy đơn " + bookingId : "Không thể hủy đơn " + bookingId);
        } else {
            BookingResultResponse status = controller.checkPaymentStatus(bookingId);
            System.out.printf("Đơn %s | Trạng thái: %s | Tổng: %s | %s%n",
                    status.getBookingId(), status.getStatus(), status.getTotalAmount(), status.getMessage());
            printTickets(status.getTickets());
        }
    }

    private static void handleNetworkDiagnostics(BookingController controller, ClientConfig clientConfig)
            throws CinemaException {
        long t0 = System.currentTimeMillis();
        boolean pong = controller.ping();
        long rtt = System.currentTimeMillis() - t0;
        System.out.printf("[PING] Kết quả: %s (RTT=%dms)%n", pong ? "PONG" : "FAIL", rtt);

        List<DiscoveryProtocol.DiscoveredServer> servers = BookingController.discoverLanServers(
                clientConfig.getDiscoveryUdpPort(),
                clientConfig.getDiscoveryTimeoutMs(),
                clientConfig.isDiscoveryIncludeLoopback());
        System.out.println("[UDP Discovery] Số Server tìm thấy trong LAN: " + servers.size());
        for (DiscoveryProtocol.DiscoveredServer server : servers) {
            System.out.println("  * " + server);
        }
    }

    private static void renderSeatMap(String showtimeId, List<Seat> seats, BookingController controller) {
        System.out.println("\n=== SƠ ĐỒ GHẾ SUẤT " + showtimeId + " ===");
        System.out.println("Chú thích: [.] Trống | [*] Tôi đang giữ | [!] Người khác giữ | [X] Đã bán");

        Map<String, List<Seat>> byRow = new LinkedHashMap<>();
        seats.stream()
                .sorted(Comparator.comparingInt(Seat::getRowIndex).thenComparingInt(Seat::getColIndex))
                .forEach(s -> byRow.computeIfAbsent(s.getRowLabel(), k -> new ArrayList<>()).add(s));

        for (Map.Entry<String, List<Seat>> entry : byRow.entrySet()) {
            StringBuilder rowLine = new StringBuilder();
            rowLine.append(String.format("Hàng %-2s: ", entry.getKey()));
            for (Seat s : entry.getValue()) {
                char mark = switch (s.getStatus()) {
                    case AVAILABLE -> '.';
                    case HOLDING -> controller.isMyHeldSeat(s) ? '*' : '!';
                    case BOOKED -> 'X';
                };
                rowLine.append(String.format("[%-3s %c] ", s.getSeatId(), mark));
            }
            System.out.println(rowLine);
        }
    }

    private static void printTickets(List<Ticket> tickets) {
        if (tickets == null || tickets.isEmpty()) {
            return;
        }
        System.out.println("=== DANH SÁCH VÉ ĐIỆN TỬ ===");
        for (Ticket tk : tickets) {
            System.out.printf("  - Mã vé: %s | Ghế: %s (%s) | Giá: %s VND | QR: %s%n",
                    tk.getTicketCode(), tk.getSeatId(), tk.getSeatType(), tk.getFinalPrice(), tk.getQrContent());
        }
    }

    private static String resolveOrPromptShowtimeId(BookingController controller, Scanner scanner) {
        String current = controller.getCurrentShowtimeId();
        if (current != null && !current.isBlank()) {
            return current;
        }
        String input = readLine(scanner, "Chưa chọn suất chiếu. Nhập mã suất (ví dụ ST-01): ");
        return (input == null || input.isBlank()) ? null : input.trim();
    }

    private static String resolveMovieId(String input, List<Movie> movies) {
        try {
            int idx = Integer.parseInt(input.trim()) - 1;
            if (idx >= 0 && idx < movies.size()) {
                return movies.get(idx).getId();
            }
        } catch (NumberFormatException ignored) {
        }
        return input.trim();
    }

    private static String resolveShowtimeId(String input, List<Showtime> showtimes) {
        try {
            int idx = Integer.parseInt(input.trim()) - 1;
            if (idx >= 0 && idx < showtimes.size()) {
                return showtimes.get(idx).getId();
            }
        } catch (NumberFormatException ignored) {
        }
        return input.trim();
    }

    private static List<String> readSeatList(Scanner scanner, String prompt) {
        String raw = readLine(scanner, prompt);
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return Arrays.stream(raw.split("[,\\s]+"))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(String::toUpperCase)
                .toList();
    }

    private static String readRequired(Scanner scanner, String prompt) {
        while (true) {
            String value = readLine(scanner, prompt);
            if (value == null) {
                throw new IllegalStateException("Đã kết thúc luồng nhập chuẩn");
            }
            if (!value.isBlank()) {
                return value.trim();
            }
            System.out.println("Giá trị không được để trống, vui lòng nhập lại.");
        }
    }

    private static String readLine(Scanner scanner, String prompt) {
        System.out.print(prompt);
        System.out.flush();
        if (!scanner.hasNextLine()) {
            return null;
        }
        return scanner.nextLine().trim();
    }
}
