package com.cinema.server.network;

import com.cinema.server.service.AuthService;
import com.cinema.server.service.TicketManager;
import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.enums.MessageType;
import com.cinema.shared.exception.AuthException;
import com.cinema.shared.exception.CinemaException;
import com.cinema.shared.exception.InvalidBookingException;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.Message;
import com.cinema.shared.protocol.SerializationFilter;
import com.cinema.shared.protocol.dto.AuthResponse;
import com.cinema.shared.protocol.dto.BookingResultResponse;
import com.cinema.shared.protocol.dto.BookingSummary;
import com.cinema.shared.protocol.dto.ConfirmBookingRequest;
import com.cinema.shared.protocol.dto.HoldSeatRequest;
import com.cinema.shared.protocol.dto.HoldSeatResponse;
import com.cinema.shared.protocol.dto.LoginRequest;
import com.cinema.shared.protocol.dto.PaymentInitResponse;
import com.cinema.shared.protocol.dto.RegisterRequest;
import com.cinema.shared.protocol.dto.ResetPasswordRequest;
import com.cinema.shared.protocol.dto.ReleaseSeatRequest;
import com.cinema.shared.protocol.dto.ResumeSessionRequest;
import com.cinema.shared.protocol.dto.ResumeSessionResponse;
import com.cinema.shared.protocol.dto.WelcomeEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.EOFException;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;

/** Luồng xử lý riêng cho từng kết nối Client qua TCP Socket. */
public class ClientHandler implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(ClientHandler.class);
    private static final int MAX_OUTBOUND_QUEUE_SIZE = 128;
    private static final int MAX_INFLIGHT_REQUESTS = 16;
    public static final long DEFAULT_RECONNECT_GRACE_MILLIS = 30_000L;

    public interface BookingCommandDelegate {
        PaymentInitResponse initPayment(ConfirmBookingRequest request, String clientId) throws CinemaException;

        BookingResultResponse checkPaymentStatus(String bookingId, String clientId, String userId) throws CinemaException;

        boolean cancelBooking(String bookingId, String clientId) throws CinemaException;

        /** Sửa lỗi #4: phiên bản có userId để chủ đơn hủy được đơn từ phiên/máy khác. */
        default boolean cancelBooking(String bookingId, String clientId, String userId) throws CinemaException {
            return cancelBooking(bookingId, clientId);
        }

        /** Danh sách đơn của người dùng (GET_MY_BOOKINGS). Mặc định rỗng để các delegate cũ/test không phải cài đặt. */
        default List<BookingSummary> getMyBookings(String userId) throws CinemaException {
            return List.of();
        }
    }

    private volatile String clientId;
    private final Socket socket;
    private final TicketManager ticketManager;
    private final ClientSessionRegistry sessionRegistry;
    private final BookingCommandDelegate bookingDelegate;
    private final AuthService authService;
    private final boolean requireAuthForBooking;
    private final long reconnectGraceMillis;
    private final BlockingQueue<Message> outboundQueue = new LinkedBlockingQueue<>(MAX_OUTBOUND_QUEUE_SIZE);
    private final Semaphore inflightPermits = new Semaphore(MAX_INFLIGHT_REQUESTS);
    private final ExecutorService requestExecutor;

    private ObjectOutputStream oos;
    private ObjectInputStream ois;
    private Thread writerThread;
    private volatile User authenticatedUser;
    private volatile String sessionToken;
    private volatile boolean active = true;
    private volatile boolean gracefulDisconnect = false;
    private volatile boolean superseded = false;

    public ClientHandler(Socket socket,
                         TicketManager ticketManager,
                         ClientSessionRegistry sessionRegistry,
                         BookingCommandDelegate bookingDelegate,
                         AuthService authService) {
        this(socket, ticketManager, sessionRegistry, bookingDelegate, authService, false, DEFAULT_RECONNECT_GRACE_MILLIS);
    }

    public ClientHandler(Socket socket,
                         TicketManager ticketManager,
                         ClientSessionRegistry sessionRegistry,
                         BookingCommandDelegate bookingDelegate,
                         AuthService authService,
                         boolean requireAuthForBooking) {
        this(socket, ticketManager, sessionRegistry, bookingDelegate, authService,
                requireAuthForBooking, DEFAULT_RECONNECT_GRACE_MILLIS);
    }

    public ClientHandler(Socket socket,
                         TicketManager ticketManager,
                         ClientSessionRegistry sessionRegistry,
                         BookingCommandDelegate bookingDelegate,
                         AuthService authService,
                         boolean requireAuthForBooking,
                         long reconnectGraceMillis) {
        this.clientId = "CLI-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        this.socket = socket;
        this.ticketManager = ticketManager;
        this.sessionRegistry = sessionRegistry;
        this.bookingDelegate = bookingDelegate;
        this.authService = authService;
        this.requireAuthForBooking = requireAuthForBooking;
        this.reconnectGraceMillis = Math.max(0L, reconnectGraceMillis);
        this.requestExecutor = Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("client-worker-" + clientId + "-", 1).factory()
        );
    }

    public void markSuperseded() {
        this.superseded = true;
    }

    public void adoptResumedSession(String restoredClientId, User restoredUser, String restoredToken) {
        this.clientId = restoredClientId;
        this.authenticatedUser = restoredUser;
        this.sessionToken = restoredToken;
    }

    public String getClientId() {
        return clientId;
    }

    public String getRemoteAddress() {
        return socket.getRemoteSocketAddress() != null
                ? socket.getRemoteSocketAddress().toString()
                : "unknown";
    }

    private String currentUserId() {
        User user = authenticatedUser;
        return user != null ? user.getId() : null;
    }

    public String getRemoteIp() {
        return socket.getInetAddress() != null
                ? socket.getInetAddress().getHostAddress()
                : "unknown";
    }

    @Override
    public void run() {
        try {
            // Tạo ObjectOutputStream và flush() trước ObjectInputStream để tránh deadlock
            this.oos = new ObjectOutputStream(socket.getOutputStream());
            this.oos.flush();
            this.ois = new ObjectInputStream(socket.getInputStream());
            this.ois.setObjectInputFilter(SerializationFilter.createProtocolFilter());

            this.writerThread = Thread.ofVirtual()
                    .name("client-writer-" + clientId)
                    .start(this::writeLoop);

            sessionRegistry.register(this);

            // Gửi gói WELCOME kèm clientId để Client phân biệt ghế do chính mình giữ
            sendMessageSafely(Message.push(
                    MessageType.WELCOME,
                    new WelcomeEvent(clientId, ticketManager.getHoldDurationSeconds())
            ));

            while (active && !socket.isClosed()) {
                Object obj = ois.readObject();
                if (!(obj instanceof Message request)) {
                    continue;
                }
                if (request.getType() == MessageType.DISCONNECT) {
                    this.gracefulDisconnect = true;
                    break;
                }
                dispatchIncomingRequest(request);
            }
        } catch (SocketTimeoutException e) {
            log.info("[{}] Ngắt kết nối do quá thời gian chờ đọc (idle timeout).", clientId);
        } catch (EOFException | SocketException ignored) {
            // Client đóng kết nối bình thường hoặc mất mạng đột ngột
        } catch (IOException | ClassNotFoundException e) {
            log.warn("[{}] Lỗi đọc gói tin: {}", clientId, e.getMessage());
        } finally {
            cleanup();
        }
    }

    private void writeLoop() {
        try {
            while (active && !socket.isClosed()) {
                Message message = outboundQueue.take();
                oos.reset();
                oos.writeObject(message);
                oos.flush();
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            if (active) {
                log.warn("[{}] Lỗi ghi gói tin tới Client: {}", clientId, e.getMessage());
            }
            closeQuietly();
        }
    }

    private void dispatchIncomingRequest(Message request) {
        // Phản hồi PING, RESUME_SESSION hoặc lỗi thiếu MessageType ngay trên luồng đọc để giữ thứ tự khôi phục phiên và không bị trễ bởi lệnh chậm
        if (request.getType() == MessageType.RESUME_SESSION) {
            handleResumeSessionInline(request);
            return;
        }
        if (request.getType() == null || request.getType() == MessageType.PING) {
            Message immediate = processRequest(request);
            if (immediate != null) {
                sendMessageSafely(immediate);
            }
            return;
        }

        if (!inflightPermits.tryAcquire()) {
            sendMessageSafely(Message.error(
                    request.getRequestId(),
                    request.getType(),
                    ErrorCode.SERVER_ERROR,
                    "Phiên kết nối đang xử lý quá nhiều yêu cầu đồng thời, vui lòng thử lại"
            ));
            return;
        }

        requestExecutor.execute(() -> {
            try {
                if (!active || socket.isClosed()) {
                    return;
                }
                String userBefore = authenticatedUser != null ? authenticatedUser.getEmail() : null;
                Message response = processRequest(request);
                recordActivity(request, response, userBefore);
                if (response != null) {
                    sendMessageSafely(response);
                }
            } finally {
                inflightPermits.release();
            }
        });
    }

    private Message processRequest(Message request) {
        String requestId = request.getRequestId();
        MessageType type = request.getType();
        if (type == null) {
            return Message.error(requestId, null, ErrorCode.INVALID_REQUEST, "Thiếu MessageType");
        }

        try {
            return switch (type) {
                case PING -> Message.ok(requestId, MessageType.PONG, "PONG");

                case REGISTER -> {
                    ensureAuthService();
                    RegisterRequest regReq = requirePayload(request, RegisterRequest.class);
                    User registered = authService.register(regReq);
                    this.authenticatedUser = registered;
                    this.sessionToken = sessionRegistry.issueSessionToken(this, registered);
                    yield Message.ok(requestId, type, new AuthResponse(registered, clientId, sessionToken));
                }

                case LOGIN -> {
                    ensureAuthService();
                    LoginRequest loginReq = requirePayload(request, LoginRequest.class);
                    User loggedIn = authService.login(loginReq, getRemoteIp());
                    this.authenticatedUser = loggedIn;
                    this.sessionToken = sessionRegistry.issueSessionToken(this, loggedIn);
                    yield Message.ok(requestId, type, new AuthResponse(loggedIn, clientId, sessionToken));
                }

                case FORGOT_PASSWORD -> {
                    ensureAuthService();
                    String email = requirePayload(request, String.class);
                    yield Message.ok(requestId, type, authService.requestPasswordReset(email, getRemoteIp()));
                }

                case RESET_PASSWORD -> {
                    ensureAuthService();
                    ResetPasswordRequest resetReq = requirePayload(request, ResetPasswordRequest.class);
                    authService.resetPassword(resetReq);
                    yield Message.ok(requestId, type, "Đã đặt lại mật khẩu. Hãy đăng nhập bằng mật khẩu mới.");
                }

                case LOGOUT -> {
                    // Sửa lỗi #2: nhả toàn bộ ghế đang giữ của phiên này trước khi đăng xuất.
                    ticketManager.releaseAllSeatsForClient(clientId);
                    this.authenticatedUser = null;
                    this.sessionToken = null;
                    sessionRegistry.invalidateSession(clientId);
                    yield Message.ok(requestId, type, true);
                }

                case GET_MOVIES -> Message.ok(requestId, type, ticketManager.getMovies());

                case GET_SHOWTIMES -> {
                    String movieId = request.getPayloadAs(String.class);
                    yield Message.ok(requestId, type, ticketManager.getShowtimes(movieId));
                }

                case GET_SEATS -> {
                    String showtimeId = request.getPayloadAs(String.class);
                    sessionRegistry.setViewingShowtime(clientId, showtimeId);
                    yield Message.ok(requestId, type, ticketManager.getSeats(showtimeId));
                }

                case HOLD_SEATS -> {
                    ensureAuthenticatedForBooking();
                    HoldSeatRequest holdReq = requirePayload(request, HoldSeatRequest.class);
                    HoldSeatResponse holdRes = ticketManager.holdSeats(
                            holdReq.getShowtimeId(), holdReq.getSeatIds(), clientId);
                    yield Message.ok(requestId, type, holdRes);
                }

                case RELEASE_SEATS -> {
                    ensureAuthenticatedForBooking();
                    ReleaseSeatRequest releaseReq = requirePayload(request, ReleaseSeatRequest.class);
                    boolean released = ticketManager.releaseSeats(
                            releaseReq.getShowtimeId(), releaseReq.getSeatIds(), clientId);
                    yield Message.ok(requestId, type, released);
                }

                case INIT_PAYMENT -> {
                    ensureAuthenticatedForBooking();
                    ensureBookingDelegate();
                    ConfirmBookingRequest confirmReq = requirePayload(request, ConfirmBookingRequest.class);
                    if (authenticatedUser != null) {
                        confirmReq.setCustomer(authenticatedUser);
                    }
                    yield Message.ok(requestId, type, bookingDelegate.initPayment(confirmReq, clientId));
                }

                case CHECK_PAYMENT_STATUS -> {
                    ensureAuthenticatedForBooking();
                    ensureBookingDelegate();
                    String bookingId = requirePayload(request, String.class);
                    String userId = authenticatedUser != null ? authenticatedUser.getId() : null;
                    yield Message.ok(requestId, type, bookingDelegate.checkPaymentStatus(bookingId, clientId, userId));
                }

                case CANCEL_BOOKING -> {
                    ensureAuthenticatedForBooking();
                    ensureBookingDelegate();
                    String bookingId = requirePayload(request, String.class);
                    yield Message.ok(requestId, type,
                            bookingDelegate.cancelBooking(bookingId, clientId, currentUserId()));
                }

                case GET_MY_BOOKINGS -> {
                    if (authenticatedUser == null) {
                        throw new AuthException(ErrorCode.UNAUTHORIZED, "Vui lòng đăng nhập để xem đơn của bạn");
                    }
                    ensureBookingDelegate();
                    yield Message.ok(requestId, type,
                            new ArrayList<>(bookingDelegate.getMyBookings(authenticatedUser.getId())));
                }

                default -> Message.error(requestId, type, ErrorCode.INVALID_REQUEST,
                        "Loại lệnh không được hỗ trợ từ Client: " + type);
            };
        } catch (CinemaException ex) {
            return Message.error(requestId, type, ex.getErrorCode(), ex.getMessage(), ex.getAffectedSeatIds());
        } catch (ClassCastException ex) {
            return Message.error(requestId, type, ErrorCode.INVALID_REQUEST,
                    "Sai kiểu dữ liệu payload cho lệnh " + type);
        } catch (Exception ex) {
            // TB-05: Chỉ ghi log chi tiết ở Server, trả về Client thông báo chung
            log.error("[{}] Lỗi nội bộ khi xử lý {}: {} - {}", clientId, type, ex.getClass().getName(), ex.getMessage());
            return Message.error(requestId, type, ErrorCode.SERVER_ERROR,
                    "Đã xảy ra lỗi xử lý trên máy chủ. Vui lòng thử lại sau.");
        }
    }

    private void recordActivity(Message request, Message response, String userBefore) {
        try {
            if (response == null) {
                return;
            }
            String action = describe(request, response);
            if (action == null) {
                return;
            }
            String user = authenticatedUser != null ? authenticatedUser.getEmail() : userBefore;
            String error = response.isSuccess() ? null : response.getErrorMessage();
            sessionRegistry.getActivityMonitor().recordAction(clientId, user, action, error);
        } catch (RuntimeException e) {
            log.debug("[{}] Không ghi được nhật ký hoạt động: {}", clientId, e.getMessage());
        }
    }

    private static String describe(Message request, Message response) {
        Object p = request.getPayload();
        Object r = response.isSuccess() ? response.getPayload() : null;
        MessageType type = request.getType();
        if (type == null) {
            return null;
        }
        return switch (type) {
            case LOGIN -> "Đăng nhập" + (p instanceof LoginRequest l ? " " + l.getEmail() : "");
            case REGISTER -> "Đăng ký tài khoản" + (p instanceof RegisterRequest rr ? " " + rr.getEmail() : "");
            case FORGOT_PASSWORD -> "Quên mật khẩu: xin mã OTP cho " + p;
            case RESET_PASSWORD -> "Đặt lại mật khẩu bằng OTP"
                    + (p instanceof ResetPasswordRequest rp ? " cho " + rp.getEmail() : "");
            case LOGOUT -> "Đăng xuất";
            case GET_MOVIES -> "Xem danh sách phim";
            case GET_SHOWTIMES -> "Xem suất chiếu của phim " + p;
            case GET_SEATS -> "Xem sơ đồ ghế suất " + p;
            case HOLD_SEATS -> p instanceof HoldSeatRequest h
                    ? "Giữ ghế " + String.join(", ", h.getSeatIds()) + " (suất " + h.getShowtimeId() + ")"
                    : "Giữ ghế";
            case RELEASE_SEATS -> p instanceof ReleaseSeatRequest h
                    ? "Nhả ghế " + String.join(", ", h.getSeatIds()) + " (suất " + h.getShowtimeId() + ")"
                    : "Nhả ghế";
            case INIT_PAYMENT -> "Bấm thanh toán"
                    + (p instanceof ConfirmBookingRequest c ? " ghế " + String.join(", ", c.getSeatIds()) : "")
                    + (r instanceof PaymentInitResponse init ? " -> đơn " + init.getBookingId() : "");
            case CHECK_PAYMENT_STATUS -> "Kiểm tra thanh toán đơn " + p
                    + (r instanceof BookingResultResponse b ? " -> " + b.getStatus() : "");
            case CANCEL_BOOKING -> "Hủy đơn " + p
                    + (Boolean.FALSE.equals(r) ? " (không hủy được)" : "");
            case GET_MY_BOOKINGS -> "Xem đơn của tôi";
            default -> null;
        };
    }

    private <T> T requirePayload(Message request, Class<T> clazz) throws InvalidBookingException {
        T payload = request.getPayloadAs(clazz);
        if (payload == null) {
            throw new InvalidBookingException("Thiếu dữ liệu payload cho lệnh " + request.getType());
        }
        return payload;
    }

    private void ensureBookingDelegate() throws CinemaException {
        if (bookingDelegate == null) {
            throw new CinemaException(ErrorCode.SERVER_ERROR, "Dịch vụ đặt vé chưa được khởi tạo trên Server");
        }
    }

    private void ensureAuthService() throws CinemaException {
        if (authService == null) {
            throw new CinemaException(ErrorCode.SERVER_ERROR, "Dịch vụ xác thực chưa được khởi tạo trên Server");
        }
    }

    private void ensureAuthenticatedForBooking() throws AuthException {
        if (requireAuthForBooking && authenticatedUser == null) {
            throw new AuthException(ErrorCode.UNAUTHORIZED, "Vui lòng đăng nhập trước khi giữ ghế hoặc đặt vé");
        }
    }

    /** Đẩy gói tin vào hàng đợi gửi riêng của Client (non-blocking). */
    public boolean sendMessageSafely(Message message) {
        if (!active || socket.isClosed() || message == null) {
            return false;
        }
        boolean enqueued = outboundQueue.offer(message);
        if (!enqueued) {
            log.warn("[{}] Hàng đợi gửi bị đầy do Client đọc quá chậm, đóng kết nối.", clientId);
            closeQuietly();
            return false;
        }
        return true;
    }

    public void closeQuietly() {
        active = false;
        if (writerThread != null) {
            writerThread.interrupt();
        }
        try {
            if (socket != null && !socket.isClosed()) {
                socket.close();
            }
        } catch (IOException ignored) {
        }
    }

    private void handleResumeSessionInline(Message request) {
        String requestId = request.getRequestId();
        try {
            ResumeSessionRequest resumeReq = requirePayload(request, ResumeSessionRequest.class);
            ClientSessionRegistry.ResumeResult resumed = sessionRegistry.resumeSession(
                    resumeReq.getSessionToken(),
                    this,
                    resumeReq.getLastShowtimeId()
            );

            sendMessageSafely(Message.ok(
                    requestId,
                    MessageType.RESUME_SESSION,
                    new ResumeSessionResponse(
                            resumed.clientId(),
                            resumed.sessionToken(),
                            resumed.user(),
                            resumed.viewingShowtimeId()
                    )
            ));

            if (resumed.previousHandler() != null) {
                resumed.previousHandler().closeQuietly();
            }
            for (Message bufferedPush : resumed.bufferedPushes()) {
                sendMessageSafely(bufferedPush);
            }
        } catch (CinemaException ex) {
            sendMessageSafely(Message.error(requestId, MessageType.RESUME_SESSION,
                    ex.getErrorCode(), ex.getMessage(), ex.getAffectedSeatIds()));
        } catch (ClassCastException ex) {
            sendMessageSafely(Message.error(requestId, MessageType.RESUME_SESSION,
                    ErrorCode.INVALID_REQUEST, "Sai kiểu dữ liệu payload cho lệnh RESUME_SESSION"));
        } catch (Exception ex) {
            log.error("[{}] Lỗi nội bộ khi xử lý RESUME_SESSION: {}", clientId, ex.getMessage());
            sendMessageSafely(Message.error(requestId, MessageType.RESUME_SESSION,
                    ErrorCode.SERVER_ERROR, "Không thể khôi phục phiên làm việc"));
        }
    }

    private void cleanup() {
        active = false;
        outboundQueue.clear();
        requestExecutor.shutdownNow();
        if (writerThread != null) {
            writerThread.interrupt();
        }
        if (!superseded) {
            boolean retainedForGrace = sessionRegistry.detachOrUnregister(
                    this,
                    gracefulDisconnect,
                    reconnectGraceMillis,
                    ticketManager::releaseAllSeatsForClient
            );
            if (!retainedForGrace) {
                ticketManager.releaseAllSeatsForClient(clientId);
            }
        }
        authenticatedUser = null;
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
        closeQuietly();
    }
}
