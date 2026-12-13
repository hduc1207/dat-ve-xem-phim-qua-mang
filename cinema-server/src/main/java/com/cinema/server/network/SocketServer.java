package com.cinema.server.network;

import com.cinema.server.service.AuthService;
import com.cinema.server.service.TicketManager;
import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.enums.MessageType;
import com.cinema.shared.protocol.Message;
import com.cinema.shared.protocol.TlsContextFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

/**
 * Máy chủ TCP/TLS Socket sử dụng Virtual Threads (Java 24), giới hạn kết nối tối đa qua Semaphore
 * (TB-02, mục 2.6), hỗ trợ mã hóa TLS (mục 2.2) và giữ phiên chờ kết nối lại (mục 2.3).
 */
public class SocketServer implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(SocketServer.class);
    private static final int DEFAULT_TEST_MAX_CONNECTIONS = 300;
    private static final int DEFAULT_READ_TIMEOUT_MS = 60_000;

    private final String host;
    private final int port;
    private final TicketManager ticketManager;
    private final ClientSessionRegistry sessionRegistry;
    private final ClientHandler.BookingCommandDelegate bookingDelegate;
    private final AuthService authService;
    private final boolean requireAuthForBooking;
    private final int maxConnections;
    private final int clientReadTimeoutMillis;
    private final long reconnectGraceMillis;
    private final TlsContextFactory.TlsServerConfig tlsConfig;
    private final Semaphore connectionPermits;
    private final ExecutorService clientExecutor;

    private ServerSocket serverSocket;
    private Thread acceptThread;
    private volatile boolean running = false;

    public SocketServer(int port,
                        TicketManager ticketManager,
                        ClientSessionRegistry sessionRegistry,
                        ClientHandler.BookingCommandDelegate bookingDelegate) {
        this("0.0.0.0", port, ticketManager, sessionRegistry, bookingDelegate, null);
    }

    public SocketServer(String host,
                        int port,
                        TicketManager ticketManager,
                        ClientSessionRegistry sessionRegistry,
                        ClientHandler.BookingCommandDelegate bookingDelegate) {
        this(host, port, ticketManager, sessionRegistry, bookingDelegate, null);
    }

    public SocketServer(String host,
                        int port,
                        TicketManager ticketManager,
                        ClientSessionRegistry sessionRegistry,
                        ClientHandler.BookingCommandDelegate bookingDelegate,
                        AuthService authService) {
        this(host, port, ticketManager, sessionRegistry, bookingDelegate, authService, false);
    }

    public SocketServer(String host,
                        int port,
                        TicketManager ticketManager,
                        ClientSessionRegistry sessionRegistry,
                        ClientHandler.BookingCommandDelegate bookingDelegate,
                        AuthService authService,
                        boolean requireAuthForBooking) {
        this(host, port, ticketManager, sessionRegistry, bookingDelegate, authService,
                requireAuthForBooking, DEFAULT_TEST_MAX_CONNECTIONS, DEFAULT_READ_TIMEOUT_MS);
    }

    public SocketServer(String host,
                        int port,
                        TicketManager ticketManager,
                        ClientSessionRegistry sessionRegistry,
                        ClientHandler.BookingCommandDelegate bookingDelegate,
                        AuthService authService,
                        boolean requireAuthForBooking,
                        int maxConnections,
                        int clientReadTimeoutMillis) {
        this(host, port, ticketManager, sessionRegistry, bookingDelegate, authService,
                requireAuthForBooking, maxConnections, clientReadTimeoutMillis,
                ClientHandler.DEFAULT_RECONNECT_GRACE_MILLIS,
                TlsContextFactory.TlsServerConfig.disabled());
    }

    public SocketServer(String host,
                        int port,
                        TicketManager ticketManager,
                        ClientSessionRegistry sessionRegistry,
                        ClientHandler.BookingCommandDelegate bookingDelegate,
                        AuthService authService,
                        boolean requireAuthForBooking,
                        int maxConnections,
                        int clientReadTimeoutMillis,
                        long reconnectGraceMillis,
                        TlsContextFactory.TlsServerConfig tlsConfig) {
        this.host = host;
        this.port = port;
        this.ticketManager = ticketManager;
        this.sessionRegistry = sessionRegistry;
        this.bookingDelegate = bookingDelegate;
        this.authService = authService;
        this.requireAuthForBooking = requireAuthForBooking;
        this.maxConnections = Math.max(1, maxConnections);
        this.clientReadTimeoutMillis = Math.max(0, clientReadTimeoutMillis);
        this.reconnectGraceMillis = Math.max(0L, reconnectGraceMillis);
        this.tlsConfig = tlsConfig != null ? tlsConfig : TlsContextFactory.TlsServerConfig.disabled();
        this.connectionPermits = new Semaphore(this.maxConnections);

        this.clientExecutor = Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("client-handler-", 1).factory()
        );
    }

    /**
     * Mở ServerSocket (hoặc SSLServerSocket nếu bật TLS) và khởi chạy luồng accept() ở nền.
     * Sau khi hàm này trả về, getActualPort() luôn sẵn sàng nhận kết nối.
     */
    public synchronized void start() throws IOException {
        if (running) {
            return;
        }
        InetAddress bindAddress = InetAddress.getByName(host);
        if (tlsConfig.enabled()) {
            SSLContext sslContext = TlsContextFactory.createServerSslContext(tlsConfig);
            SSLServerSocket sslServerSocket = (SSLServerSocket) sslContext.getServerSocketFactory()
                    .createServerSocket(port, 200, bindAddress);
            TlsContextFactory.configureServerSocket(sslServerSocket);
            this.serverSocket = sslServerSocket;
        } else {
            this.serverSocket = new ServerSocket(port, 200, bindAddress);
        }
        this.running = true;

        this.acceptThread = new Thread(this::acceptLoop, "cinema-socket-acceptor");
        this.acceptThread.start();
        log.info("Đang lắng nghe {} tại {}:{} (maxConnections={}, readTimeout={}ms, reconnectGrace={}ms)",
                tlsConfig.enabled() ? "TLS/TCP" : "TCP (không mã hóa)",
                host, getActualPort(), maxConnections, clientReadTimeoutMillis, reconnectGraceMillis);
    }

    public boolean isTlsEnabled() {
        return tlsConfig.enabled();
    }

    private void acceptLoop() {
        while (running && serverSocket != null && !serverSocket.isClosed()) {
            try {
                Socket clientSocket = serverSocket.accept();
                if (!connectionPermits.tryAcquire()) {
                    rejectOverloadedConnection(clientSocket);
                    continue;
                }
                clientSocket.setTcpNoDelay(true);
                if (clientReadTimeoutMillis > 0) {
                    clientSocket.setSoTimeout(clientReadTimeoutMillis);
                }

                ClientHandler handler = new ClientHandler(
                        clientSocket, ticketManager, sessionRegistry, bookingDelegate,
                        authService, requireAuthForBooking, reconnectGraceMillis);
                clientExecutor.submit(() -> {
                    try {
                        handler.run();
                    } finally {
                        connectionPermits.release();
                    }
                });
            } catch (SocketException e) {
                if (running) {
                    log.error("SocketException trong acceptLoop: {}", e.getMessage());
                }
                break;
            } catch (IOException e) {
                if (running) {
                    log.error("Lỗi accept kết nối mới: {}", e.getMessage());
                }
            }
        }
    }

    private void rejectOverloadedConnection(Socket clientSocket) {
        log.warn("Từ chối kết nối do đạt giới hạn tối đa {} Client.", maxConnections);
        try (Socket socket = clientSocket;
             ObjectOutputStream oos = new ObjectOutputStream(socket.getOutputStream())) {
            oos.flush();
            oos.writeObject(Message.error(null, MessageType.WELCOME, ErrorCode.SERVER_ERROR,
                    "Máy chủ đang quá tải kết nối, vui lòng thử lại sau"));
            oos.flush();
        } catch (IOException ignored) {
        }
    }

    public int getActualPort() {
        return serverSocket != null ? serverSocket.getLocalPort() : port;
    }

    public boolean isRunning() {
        return running;
    }

    @Override
    public synchronized void close() {
        running = false;
        if (sessionRegistry != null) {
            sessionRegistry.clearDetachedSessions();
        }
        if (serverSocket != null && !serverSocket.isClosed()) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }
        clientExecutor.shutdownNow();
        if (acceptThread != null) {
            acceptThread.interrupt();
        }
    }
}
