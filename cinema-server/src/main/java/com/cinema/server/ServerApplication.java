package com.cinema.server;

import com.cinema.server.config.AppConfig;
import com.cinema.server.config.DatabaseManager;
import com.cinema.server.integration.mail.EmailService;
import com.cinema.server.integration.payment.PaymentCallbackServer;
import com.cinema.server.integration.payment.PaymentGateway;
import com.cinema.server.integration.payment.PayOsGateway;
import com.cinema.server.integration.sms.SmsService;
import com.cinema.server.integration.sms.TwilioSmsService;
import com.cinema.server.network.ClientSessionRegistry;
import com.cinema.server.network.SocketServer;
import com.cinema.server.network.UdpDiscoveryServer;
import com.cinema.server.repository.BookingRepository;
import com.cinema.server.repository.MovieRepository;
import com.cinema.server.repository.SeatRepository;
import com.cinema.server.repository.ShowtimeRepository;
import com.cinema.server.repository.UserRepository;
import com.cinema.server.service.AuthService;
import com.cinema.server.service.PasswordResetService;
import com.cinema.server.service.BookingService;
import com.cinema.server.service.NotificationDispatcher;
import com.cinema.server.service.PasswordHasher;
import com.cinema.server.service.SeatHoldExpirationTask;
import com.cinema.server.service.TicketManager;
import com.cinema.server.gui.ServerDashboardFrame;
import com.cinema.shared.enums.PaymentMethod;
import com.cinema.shared.util.ConsoleEncoding;
import com.formdev.flatlaf.FlatDarkLaf;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.SwingUtilities;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Điểm khởi chạy chính (Entry Point) của ứng dụng Cinema Server. */
public class ServerApplication {

    static {
        ConsoleEncoding.ensureUtf8();
    }

    private static final Logger log = LoggerFactory.getLogger(ServerApplication.class);

    public static void main(String[] args) {
        boolean headlessArg = args != null && Arrays.stream(args)
                .anyMatch(arg -> "--headless".equalsIgnoreCase(arg));
        boolean enableGui = !headlessArg && !Boolean.getBoolean("cinema.server.headless");
        launch(enableGui);
    }

    public static void launch(boolean enableGui) {
        log.info("====================================================");
        log.info("  CINEMA TICKET BOOKING SERVER - STARTING UP...     ");
        log.info("====================================================");

        AppConfig config = new AppConfig();
        DatabaseManager databaseManager;
        try {
            databaseManager = new DatabaseManager(config);
        } catch (Exception e) {
            log.error("Không thể khởi tạo kết nối SQL Server ({}). Chi tiết: {}",
                    config.getDbJdbcUrl(), e.getMessage());
            log.error("Hãy chắc chắn bạn đã chạy cinema_booking_full.sql trên đúng SQL Server instance ở {}:{}.",
                    config.getDbHost(), config.getDbPort());
            System.exit(1);
            return;
        }

        if (!databaseManager.isHealthy()) {
            log.error("Không thể kết nối tới SQL Server ({}).", config.getDbJdbcUrl());
            databaseManager.close();
            System.exit(1);
            return;
        }
        log.info("Kết nối SQL Server thành công: {}", config.getDbName());

        // Tầng Repository
        MovieRepository movieRepository = new MovieRepository(databaseManager);
        ShowtimeRepository showtimeRepository = new ShowtimeRepository(databaseManager);
        SeatRepository seatRepository = new SeatRepository(databaseManager);
        UserRepository userRepository = new UserRepository(databaseManager);
        BookingRepository bookingRepository = new BookingRepository(databaseManager, seatRepository);

        // Tầng Integration (Payment, Email, SMS)
        Map<PaymentMethod, PaymentGateway> paymentGateways = new EnumMap<>(PaymentMethod.class);
        PayOsGateway payOs = new PayOsGateway(config);
        paymentGateways.put(PaymentMethod.PAYOS, payOs);
        if (!payOs.isConfigured()) {
            log.warn("Chưa cấu hình payOS (PAYOS_CLIENT_ID / PAYOS_API_KEY / PAYOS_CHECKSUM_KEY trong .env)"
                    + " -> khách sẽ không thanh toán được.");
        }

        EmailService emailService = new EmailService(config);
        SmsService smsService = new TwilioSmsService(config);
        NotificationDispatcher notificationDispatcher = new NotificationDispatcher(emailService, smsService);

        // Tầng Network & Service lõi
        ClientSessionRegistry sessionRegistry = new ClientSessionRegistry();
        sessionRegistry.addListener(new ClientSessionRegistry.SessionListener() {
            @Override
            public void onClientConnected(String clientId, String remoteAddress) {
                log.info("Client kết nối: {} ({}) | Đang online: {}",
                        clientId, remoteAddress, sessionRegistry.getOnlineCount());
            }

            @Override
            public void onClientDisconnected(String clientId) {
                log.info("Client ngắt kết nối: {} | Đang online: {}",
                        clientId, sessionRegistry.getOnlineCount());
            }

            @Override
            public void onSessionDetached(String clientId, long gracePeriodMillis) {
                log.info("Client {} mất kết nối tạm thời, giữ phiên {}ms chờ tự kết nối lại.",
                        clientId, gracePeriodMillis);
            }

            @Override
            public void onSessionResumed(String clientId, String remoteAddress) {
                log.info("Client {} đã khôi phục phiên từ {} | Đang online: {}",
                        clientId, remoteAddress, sessionRegistry.getOnlineCount());
            }
        });
        PasswordHasher passwordHasher = new PasswordHasher();
        AuthService authService = new AuthService(userRepository, passwordHasher);
        authService.setPasswordResetService(new PasswordResetService(userRepository, passwordHasher, emailService));
        if (!emailService.isConfigured()) {
            log.warn("Chưa cấu hình SMTP_USERNAME / SMTP_APP_PASSWORD -> chức năng quên mật khẩu sẽ báo lỗi cho khách.");
        }
        TicketManager ticketManager = new TicketManager(
                movieRepository,
                showtimeRepository,
                seatRepository,
                sessionRegistry,
                config.getSeatHoldDurationSeconds(),
                config.getMaxSeatsPerHold());
        BookingService bookingService = new BookingService(
                bookingRepository,
                ticketManager,
                sessionRegistry,
                paymentGateways,
                notificationDispatcher,
                config.getPaymentLinkTtlSeconds(),
                config.getPaymentConfirmMarginSeconds());
        ticketManager.setLifecycleListener(bookingService);
        bookingService.restorePendingBookings();

        PaymentCallbackServer callbackServer = new PaymentCallbackServer(
                config.getPaymentCallbackPort(),
                paymentGateways,
                bookingService::handlePaymentCallback);
        // Tự hỏi payOS trạng thái các đơn đang chờ -> biết khách đã chuyển khoản mà không cần webhook
        ScheduledExecutorService paymentPoller = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "payos-status-poller");
            t.setDaemon(true);
            return t;
        });
        SeatHoldExpirationTask expirationTask = new SeatHoldExpirationTask(
                ticketManager,
                config.getSeatCleanupIntervalSeconds());
        SocketServer socketServer = new SocketServer(
                config.getServerHost(),
                config.getServerPort(),
                ticketManager,
                sessionRegistry,
                bookingService,
                authService,
                config.isRequireAuthForBooking(),
                config.getServerThreadPoolSize(),
                config.getClientReadTimeoutSeconds() * 1000,
                config.getSessionReconnectGraceSeconds() * 1000L,
                config.getTlsServerConfig());
        UdpDiscoveryServer discoveryServer = config.isDiscoveryEnabled()
                ? new UdpDiscoveryServer(
                        config.getServerHost(),
                        config.getDiscoveryUdpPort(),
                        config.getServerPort(),
                        config.isTlsEnabled(),
                        config.getDiscoveryServerName())
                : null;

        final AtomicReference<ServerDashboardFrame> dashboardRef = new AtomicReference<>();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            log.info("Đang dừng Cinema Server...");
            ServerDashboardFrame frame = dashboardRef.getAndSet(null);
            if (frame != null) {
                SwingUtilities.invokeLater(frame::dispose);
            }
            if (discoveryServer != null) {
                discoveryServer.close();
            }
            socketServer.close();
            sessionRegistry.close();
            callbackServer.close();
            paymentPoller.shutdownNow();
            expirationTask.close();
            notificationDispatcher.close();
            databaseManager.close();
            log.info("Đã giải phóng toàn bộ tài nguyên.");
        }, "server-shutdown-hook"));

        try {
            expirationTask.start();
            callbackServer.start();
            int pollSeconds = config.getPayOsPollIntervalSeconds();
            paymentPoller.scheduleWithFixedDelay(bookingService::pollPendingPayments,
                    pollSeconds, pollSeconds, TimeUnit.SECONDS);
            socketServer.start();
            if (discoveryServer != null) {
                discoveryServer.start();
            }
            log.info("Hệ thống sẵn sàng phục vụ (Hold TTL = {}s, TLS = {}, Reconnect Grace = {}s, UDP Discovery = {}).",
                    config.getSeatHoldDurationSeconds(),
                    config.isTlsEnabled() ? "ON" : "OFF",
                    config.getSessionReconnectGraceSeconds(),
                    discoveryServer != null ? "UDP:" + discoveryServer.getActualPort() : "OFF");

            if (enableGui && !GraphicsEnvironment.isHeadless()) {
                String serverInfo = String.format(
                        "TCP:%d (TLS %s)  |  UDP Discovery:%s  |  HTTP callback:%d  |  Giữ ghế %ds",
                        config.getServerPort(),
                        config.isTlsEnabled() ? "BẬT" : "TẮT",
                        discoveryServer != null ? String.valueOf(discoveryServer.getActualPort()) : "TẮT",
                        config.getPaymentCallbackPort(),
                        config.getSeatHoldDurationSeconds());
                SwingUtilities.invokeLater(() -> {
                    FlatDarkLaf.setup();
                    ServerDashboardFrame frame = new ServerDashboardFrame(
                            serverInfo, databaseManager, sessionRegistry, seatRepository, bookingRepository,
                            bookingService);
                    dashboardRef.set(frame);
                    frame.log("Server đã sẵn sàng phục vụ.");
                    frame.setVisible(true);
                });
            }
        } catch (IOException e) {
            log.error("Lỗi khởi động dịch vụ mạng: {}", e.getMessage());
            if (discoveryServer != null) {
                discoveryServer.close();
            }
            socketServer.close();
            sessionRegistry.close();
            callbackServer.close();
            expirationTask.close();
            notificationDispatcher.close();
            databaseManager.close();
            System.exit(1);
        }
    }
}