package com.cinema.client.network;

import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.enums.MessageType;
import com.cinema.shared.exception.AuthException;
import com.cinema.shared.exception.CinemaException;
import com.cinema.shared.exception.InvalidBookingException;
import com.cinema.shared.exception.NetworkTimeoutException;
import com.cinema.shared.exception.SeatHoldExpiredException;
import com.cinema.shared.exception.TicketSoldOutException;
import com.cinema.shared.protocol.Message;
import com.cinema.shared.protocol.SerializationFilter;
import com.cinema.shared.protocol.TlsContextFactory;
import com.cinema.shared.protocol.dto.AuthResponse;
import com.cinema.shared.protocol.dto.BookingResultResponse;
import com.cinema.shared.protocol.dto.ResumeSessionRequest;
import com.cinema.shared.protocol.dto.ResumeSessionResponse;
import com.cinema.shared.protocol.dto.SeatUpdateEvent;
import com.cinema.shared.protocol.dto.WelcomeEvent;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Quản lý kết nối TCP/TLS Socket từ Client lên Cinema Server.
 * Hỗ trợ:
 * - Mã hóa đường truyền TLS qua {@link SSLSocket} (mục 2.2)
 * - Heartbeat PING/PONG phát hiện kết nối half-open (mục 2.4)
 * - Tự động kết nối lại theo cấp số nhân và khôi phục phiên qua Session Token (mục 2.3)
 */
public class ServerConnection implements AutoCloseable {

    public interface PushHandler {
        default void onSeatsUpdated(SeatUpdateEvent event) {
        }

        default void onBookingCompleted(BookingResultResponse result) {
        }

        default void onDisconnected(String reason) {
        }

        default void onReconnecting(int attempt, int maxAttempts, long delayMillis) {
        }

        default void onReconnected(ResumeSessionResponse resumedSession) {
        }

        default void onSessionExpired(String reason) {
        }

        default void onReconnectFailed(String reason) {
        }
    }

    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final long DEFAULT_REQUEST_TIMEOUT_MS = 10_000;
    private static final long DEFAULT_HEARTBEAT_INTERVAL_MS = 20_000;
    private static final long DEFAULT_HEARTBEAT_TIMEOUT_MS = 5_000;
    private static final int DEFAULT_MAX_PING_FAILURES = 2;

    private final long heartbeatIntervalMillis;
    private final long heartbeatTimeoutMillis;
    private final int maxConsecutivePingFailures;
    private final TlsContextFactory.TlsClientConfig tlsConfig;
    private final ReconnectConfig reconnectConfig;

    private final RequestCallbackRegistry callbackRegistry = new RequestCallbackRegistry();
    private final Object sendLock = new Object();
    private final AtomicInteger consecutivePingFailures = new AtomicInteger(0);
    private final AtomicBoolean disconnectNotified = new AtomicBoolean(false);
    private final AtomicBoolean reconnecting = new AtomicBoolean(false);

    private Socket socket;
    private ObjectOutputStream oos;
    private ObjectInputStream ois;
    private ServerListenerThread listenerThread;
    private ScheduledExecutorService heartbeatExecutor;
    private Thread reconnectThread;
    private volatile PushHandler pushHandler;

    private volatile String lastHost;
    private volatile int lastPort;
    private volatile String clientId;
    private volatile String sessionToken;
    private volatile String viewingShowtimeId;
    private volatile int holdDurationSeconds = 300;
    private volatile boolean connected = false;
    private volatile boolean manualClosing = false;
    private volatile AtomicBoolean currentSessionEstablished = new AtomicBoolean(false);
    private volatile CompletableFuture<WelcomeEvent> currentWelcomeFuture;

    public ServerConnection() {
        this(DEFAULT_HEARTBEAT_INTERVAL_MS, DEFAULT_HEARTBEAT_TIMEOUT_MS, DEFAULT_MAX_PING_FAILURES,
                TlsContextFactory.TlsClientConfig.disabled(), ReconnectConfig.disabled());
    }

    public ServerConnection(long heartbeatIntervalMillis,
                            long heartbeatTimeoutMillis,
                            int maxConsecutivePingFailures) {
        this(heartbeatIntervalMillis, heartbeatTimeoutMillis, maxConsecutivePingFailures,
                TlsContextFactory.TlsClientConfig.disabled(), ReconnectConfig.disabled());
    }

    public ServerConnection(TlsContextFactory.TlsClientConfig tlsConfig,
                            ReconnectConfig reconnectConfig) {
        this(DEFAULT_HEARTBEAT_INTERVAL_MS, DEFAULT_HEARTBEAT_TIMEOUT_MS, DEFAULT_MAX_PING_FAILURES,
                tlsConfig, reconnectConfig);
    }

    public ServerConnection(long heartbeatIntervalMillis,
                            long heartbeatTimeoutMillis,
                            int maxConsecutivePingFailures,
                            TlsContextFactory.TlsClientConfig tlsConfig,
                            ReconnectConfig reconnectConfig) {
        this.heartbeatIntervalMillis = Math.max(50L, heartbeatIntervalMillis);
        this.heartbeatTimeoutMillis = Math.max(50L, heartbeatTimeoutMillis);
        this.maxConsecutivePingFailures = Math.max(1, maxConsecutivePingFailures);
        this.tlsConfig = tlsConfig != null ? tlsConfig : TlsContextFactory.TlsClientConfig.disabled();
        this.reconnectConfig = reconnectConfig != null ? reconnectConfig : ReconnectConfig.disabled();
    }

    public void setPushHandler(PushHandler pushHandler) {
        this.pushHandler = pushHandler;
    }

    public void connect(String host, int port) throws CinemaException {
        stopReconnectWorker();
        synchronized (this) {
            if (connected) {
                return;
            }
            this.manualClosing = false;
            this.sessionToken = null;
            this.viewingShowtimeId = null;
            this.lastHost = host;
            this.lastPort = port;
            connectInternal(host, port);
        }
    }

    private synchronized void connectInternal(String host, int port) throws CinemaException {
        if (connected) {
            return;
        }
        CompletableFuture<WelcomeEvent> welcomeFuture = new CompletableFuture<>();
        AtomicBoolean establishedFlag = new AtomicBoolean(false);
        this.currentWelcomeFuture = welcomeFuture;
        this.currentSessionEstablished = establishedFlag;
        this.consecutivePingFailures.set(0);
        this.disconnectNotified.set(false);

        try {
            if (tlsConfig.enabled()) {
                SSLContext sslContext = TlsContextFactory.createClientSslContext(tlsConfig);
                SSLSocket sslSocket = (SSLSocket) sslContext.getSocketFactory().createSocket();
                sslSocket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
                sslSocket.setTcpNoDelay(true);
                TlsContextFactory.configureClientSocket(sslSocket, tlsConfig.verifyHostname());
                sslSocket.startHandshake();
                this.socket = sslSocket;
            } else {
                this.socket = new Socket();
                this.socket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
                this.socket.setTcpNoDelay(true);
            }

            // Tạo ObjectOutputStream và flush() trước ObjectInputStream
            this.oos = new ObjectOutputStream(socket.getOutputStream());
            this.oos.flush();
            this.ois = new ObjectInputStream(socket.getInputStream());
            this.ois.setObjectInputFilter(SerializationFilter.createProtocolFilter());

            this.listenerThread = new ServerListenerThread(
                    ois,
                    callbackRegistry,
                    welcome -> {
                        this.clientId = welcome.getClientId();
                        this.holdDurationSeconds = welcome.getHoldDurationSeconds();
                        establishedFlag.set(true);
                        welcomeFuture.complete(welcome);
                    },
                    event -> {
                        if (pushHandler != null) {
                            pushHandler.onSeatsUpdated(event);
                        }
                    },
                    result -> {
                        if (pushHandler != null) {
                            pushHandler.onBookingCompleted(result);
                        }
                    },
                    reason -> handleUnexpectedDisconnect(reason, welcomeFuture, establishedFlag));
            this.connected = true;
            this.listenerThread.start();

            welcomeFuture.get(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            startHeartbeat();
        } catch (TimeoutException e) {
            cleanupTransportQuietly();
            throw new NetworkTimeoutException("Server không phản hồi gói chào WELCOME kịp thời", e);
        } catch (IOException e) {
            cleanupTransportQuietly();
            throw new NetworkTimeoutException(
                    "Không thể kết nối tới Server " + host + ":" + port + " - " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            cleanupTransportQuietly();
            throw new NetworkTimeoutException("Bị gián đoạn khi kết nối tới Server", e);
        } catch (ExecutionException e) {
            cleanupTransportQuietly();
            throw new NetworkTimeoutException("Kết nối thất bại: " + e.getCause().getMessage(), e.getCause());
        }
    }

    public Message sendRequest(MessageType type, Object payload) throws CinemaException {
        return sendRequest(type, payload, DEFAULT_REQUEST_TIMEOUT_MS);
    }

    public Message sendRequest(MessageType type, Object payload, long timeoutMillis) throws CinemaException {
        if (!connected || socket == null || socket.isClosed()) {
            throw new NetworkTimeoutException("Chưa kết nối tới Server");
        }

        if (type == MessageType.GET_SEATS && payload instanceof String showtimeId) {
            this.viewingShowtimeId = showtimeId;
        }

        Message request = Message.request(type, clientId, payload);
        CompletableFuture<Message> responseFuture = callbackRegistry.register(request.getRequestId());

        try {
            synchronized (sendLock) {
                oos.reset();
                oos.writeObject(request);
                oos.flush();
            }
            Message response = responseFuture.get(timeoutMillis, TimeUnit.MILLISECONDS);
            if (!response.isSuccess()) {
                throw translateException(response);
            }
            if ((type == MessageType.LOGIN || type == MessageType.REGISTER)
                    && response.getPayload() instanceof AuthResponse auth) {
                this.sessionToken = auth.getSessionToken();
                if (auth.getSessionClientId() != null) {
                    this.clientId = auth.getSessionClientId();
                }
            } else if (type == MessageType.LOGOUT) {
                this.sessionToken = null;
            }
            return response;
        } catch (TimeoutException e) {
            callbackRegistry.remove(request.getRequestId());
            throw new NetworkTimeoutException("Quá thời gian chờ phản hồi cho lệnh " + type, e);
        } catch (IOException e) {
            callbackRegistry.remove(request.getRequestId());
            throw new NetworkTimeoutException("Lỗi gửi yêu cầu qua mạng: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            callbackRegistry.remove(request.getRequestId());
            throw new NetworkTimeoutException("Luồng yêu cầu bị gián đoạn", e);
        } catch (ExecutionException e) {
            callbackRegistry.remove(request.getRequestId());
            if (e.getCause() instanceof CinemaException ce) {
                throw ce;
            }
            throw new NetworkTimeoutException("Lỗi mạng khi chờ phản hồi: " + e.getCause().getMessage(), e.getCause());
        }
    }

    private CinemaException translateException(Message response) {
        ErrorCode code = response.getErrorCode() != null ? response.getErrorCode() : ErrorCode.UNKNOWN_ERROR;
        String msg = response.getErrorMessage() != null ? response.getErrorMessage() : "Lỗi không xác định từ Server";
        return switch (code) {
            case TICKET_SOLD_OUT, SEAT_ALREADY_HELD -> new TicketSoldOutException(msg, response.getErrorSeatIds());
            case SEAT_HOLD_EXPIRED -> new SeatHoldExpiredException(msg, response.getErrorSeatIds());
            case AUTH_FAILED, EMAIL_ALREADY_EXISTS, UNAUTHORIZED, SESSION_EXPIRED -> new AuthException(code, msg);
            case NETWORK_TIMEOUT -> new NetworkTimeoutException(msg);
            case INVALID_REQUEST, RESOURCE_NOT_FOUND, BOOKING_INVALID_STATE -> new InvalidBookingException(code, msg);
            default -> new CinemaException(code, msg, response.getErrorSeatIds());
        };
    }

    public String getClientId() {
        return clientId;
    }

    public String getSessionToken() {
        return sessionToken;
    }

    public int getHoldDurationSeconds() {
        return holdDurationSeconds;
    }

    public boolean isConnected() {
        return connected && socket != null && !socket.isClosed();
    }

    public boolean isTlsEnabled() {
        return tlsConfig.enabled();
    }

    public boolean isAutoReconnectEnabled() {
        return reconnectConfig.enabled();
    }

    public boolean isReconnecting() {
        return reconnecting.get();
    }

    @Override
    public synchronized void close() {
        manualClosing = true;
        reconnecting.set(false);
        stopReconnectWorker();

        boolean wasConnected = connected;
        connected = false;
        stopHeartbeat();
        if (wasConnected && oos != null && socket != null && !socket.isClosed()) {
            try {
                synchronized (sendLock) {
                    oos.reset();
                    oos.writeObject(Message.request(MessageType.DISCONNECT, clientId, null));
                    oos.flush();
                }
            } catch (IOException ignored) {
            }
        }
        cleanupTransportQuietly();
        sessionToken = null;
        viewingShowtimeId = null;
    }

    private void cleanupTransportQuietly() {
        connected = false;
        stopHeartbeat();
        if (listenerThread != null) {
            listenerThread.stopListening();
        }
        callbackRegistry.failAll(new NetworkTimeoutException("Kết nối đã đóng"));
        try {
            if (ois != null) {
                ois.close();
            }
        } catch (IOException ignored) {
        }
        try {
            if (oos != null) {
                oos.close();
            }
        } catch (IOException ignored) {
        }
        try {
            if (socket != null && !socket.isClosed()) {
                socket.close();
            }
        } catch (IOException ignored) {
        }
    }

    private void startHeartbeat() {
        stopHeartbeat();
        this.heartbeatExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "client-ping-heartbeat");
            t.setDaemon(true);
            return t;
        });
        this.heartbeatExecutor.scheduleAtFixedRate(() -> {
            if (!isConnected()) {
                return;
            }
            try {
                sendRequest(MessageType.PING, null, heartbeatTimeoutMillis);
                consecutivePingFailures.set(0);
            } catch (CinemaException e) {
                int failures = consecutivePingFailures.incrementAndGet();
                if (failures >= maxConsecutivePingFailures) {
                    handleUnexpectedDisconnect(
                            "Mất kết nối tới máy chủ (heartbeat thất bại " + failures + " lần liên tiếp)",
                            currentWelcomeFuture,
                            currentSessionEstablished);
                }
            }
        }, heartbeatIntervalMillis, heartbeatIntervalMillis, TimeUnit.MILLISECONDS);
    }

    private void handleUnexpectedDisconnect(String reason,
                                            CompletableFuture<WelcomeEvent> welcomeFuture,
                                            AtomicBoolean establishedFlag) {
        if (manualClosing) {
            return;
        }
        boolean wasEstablished = establishedFlag != null && establishedFlag.get();
        if (welcomeFuture != null && !welcomeFuture.isDone()) {
            welcomeFuture.completeExceptionally(new NetworkTimeoutException(reason));
        }

        cleanupTransportQuietly();
        notifyDisconnectedOnce(reason);

        if (wasEstablished
                && reconnectConfig.enabled()
                && !manualClosing
                && lastHost != null
                && reconnecting.compareAndSet(false, true)) {
            startAutoReconnectLoop();
        }
    }

    private void startAutoReconnectLoop() {
        Thread worker = new Thread(() -> {
            long delay = reconnectConfig.initialDelayMillis();
            int maxAttempts = reconnectConfig.maxAttempts();
            try {
                for (int attempt = 1; attempt <= maxAttempts; attempt++) {
                    if (manualClosing || Thread.currentThread().isInterrupted()) {
                        return;
                    }
                    notifyReconnecting(attempt, maxAttempts, delay);
                    try {
                        Thread.sleep(delay);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    if (manualClosing || Thread.currentThread().isInterrupted()) {
                        return;
                    }

                    try {
                        connectInternal(lastHost, lastPort);
                        String tokenBeforeResume = this.sessionToken;
                        ResumeSessionResponse resumed = attemptResumeSessionAfterConnect();
                        reconnecting.set(false);
                        if (tokenBeforeResume == null || resumed != null) {
                            notifyReconnected(resumed);
                        }
                        return;
                    } catch (CinemaException ex) {
                        delay = Math.min(
                                reconnectConfig.maxDelayMillis(),
                                Math.max(1L, Math.round(delay * reconnectConfig.backoffMultiplier()))
                        );
                    }
                }
                reconnecting.set(false);
                if (!manualClosing) {
                    notifyReconnectFailed("Không thể kết nối lại tới máy chủ sau " + maxAttempts + " lần thử");
                }
            } finally {
                reconnecting.set(false);
            }
        }, "client-auto-reconnect");
        worker.setDaemon(true);
        this.reconnectThread = worker;
        worker.start();
    }

    private ResumeSessionResponse attemptResumeSessionAfterConnect() throws CinemaException {
        String token = this.sessionToken;
        if (token == null || token.isBlank()) {
            return null;
        }
        try {
            Message res = sendRequest(
                    MessageType.RESUME_SESSION,
                    new ResumeSessionRequest(token, viewingShowtimeId),
                    DEFAULT_REQUEST_TIMEOUT_MS
            );
            ResumeSessionResponse resumed = res.getPayloadAs(ResumeSessionResponse.class);
            if (resumed != null) {
                this.clientId = resumed.getClientId();
                if (resumed.getSessionToken() != null) {
                    this.sessionToken = resumed.getSessionToken();
                }
                if (resumed.getViewingShowtimeId() != null) {
                    this.viewingShowtimeId = resumed.getViewingShowtimeId();
                }
            }
            return resumed;
        } catch (CinemaException ex) {
            if (ex.getErrorCode() == ErrorCode.SESSION_EXPIRED || ex.getErrorCode() == ErrorCode.UNAUTHORIZED) {
                this.sessionToken = null;
                notifySessionExpired(ex.getMessage());
                return null;
            }
            // Lỗi mạng trong lúc khôi phục phiên -> đóng socket mới tạo và thử lại ở attempt tiếp theo
            cleanupTransportQuietly();
            throw ex;
        }
    }

    private void stopReconnectWorker() {
        Thread rt = this.reconnectThread;
        if (rt != null) {
            rt.interrupt();
            this.reconnectThread = null;
        }
    }

    private void notifyDisconnectedOnce(String reason) {
        if (disconnectNotified.compareAndSet(false, true) && pushHandler != null) {
            pushHandler.onDisconnected(reason);
        }
    }

    private void notifyReconnecting(int attempt, int maxAttempts, long delayMillis) {
        if (pushHandler != null) {
            pushHandler.onReconnecting(attempt, maxAttempts, delayMillis);
        }
    }

    private void notifyReconnected(ResumeSessionResponse resumed) {
        if (pushHandler != null) {
            pushHandler.onReconnected(resumed);
        }
    }

    private void notifySessionExpired(String reason) {
        if (pushHandler != null) {
            pushHandler.onSessionExpired(reason);
        }
    }

    private void notifyReconnectFailed(String reason) {
        if (pushHandler != null) {
            pushHandler.onReconnectFailed(reason);
        }
    }

    private void stopHeartbeat() {
        if (heartbeatExecutor != null) {
            heartbeatExecutor.shutdownNow();
            heartbeatExecutor = null;
        }
    }
}
