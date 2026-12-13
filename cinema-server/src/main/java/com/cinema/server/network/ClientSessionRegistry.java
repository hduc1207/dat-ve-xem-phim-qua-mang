package com.cinema.server.network;

import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.enums.MessageType;
import com.cinema.shared.exception.AuthException;
import com.cinema.shared.model.Seat;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.Message;
import com.cinema.shared.protocol.dto.SeatUpdateEvent;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Quản lý danh sách các Client đang kết nối trực tuyến, hỗ trợ Server Push (Broadcast),
 * cấp Session Token khi đăng nhập và giữ phiên làm việc trong khoảng Grace Period để Client
 * có thể tự động kết nối lại khi mạng chập chờn (mục 2.3).
 */
public class ClientSessionRegistry implements AutoCloseable {

    private static final int MAX_BUFFERED_PUSHES_PER_DETACHED_SESSION = 16;
    private static final SecureRandom TOKEN_RANDOM = new SecureRandom();

    public interface SessionListener {
        default void onClientConnected(String clientId, String remoteAddress) {}
        default void onClientDisconnected(String clientId) {}
        default void onSessionDetached(String clientId, long gracePeriodMillis) {}
        default void onSessionResumed(String clientId, String remoteAddress) {}
        default void onSeatsBroadcasted(String showtimeId, List<Seat> updatedSeats) {}
    }

    public record ClientSessionInfo(
            String clientId,
            String remoteAddress,
            String userEmail,
            String viewingShowtimeId,
            boolean detached
    ) {
    }

    public record ResumeResult(
            String clientId,
            String sessionToken,
            User user,
            String viewingShowtimeId,
            List<Message> bufferedPushes,
            ClientHandler previousHandler
    ) {
    }

    private static final class SessionRecord {
        final String sessionToken;
        final String clientId;
        final User user;
        volatile String viewingShowtimeId;
        volatile ClientHandler activeHandler;
        ScheduledFuture<?> expirationFuture;
        final List<Message> pendingPushMessages = new ArrayList<>();
        boolean expired = false;

        SessionRecord(String sessionToken, String clientId, User user,
                      String viewingShowtimeId, ClientHandler activeHandler) {
            this.sessionToken = sessionToken;
            this.clientId = clientId;
            this.user = user;
            this.viewingShowtimeId = viewingShowtimeId;
            this.activeHandler = activeHandler;
        }
    }

    private final ConcurrentHashMap<String, ClientHandler> sessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> viewingShowtimeByClient = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, User> authenticatedUsers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, SessionRecord> recordsByToken = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, SessionRecord> recordsByClientId = new ConcurrentHashMap<>();
    private final List<SessionListener> listeners = new CopyOnWriteArrayList<>();
    private final Object sessionStateLock = new Object();
    private final ScheduledExecutorService graceScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "session-reconnect-grace");
        t.setDaemon(true);
        return t;
    });

    public void addListener(SessionListener listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public void removeListener(SessionListener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    public void register(ClientHandler handler) {
        sessions.put(handler.getClientId(), handler);
        for (SessionListener listener : listeners) {
            listener.onClientConnected(handler.getClientId(), handler.getRemoteAddress());
        }
    }

    /**
     * Cấp Session Token ngẫu nhiên an toàn khi Client đăng ký hoặc đăng nhập thành công.
     */
    public String issueSessionToken(ClientHandler handler, User user) {
        if (handler == null || user == null) {
            return null;
        }
        byte[] bytes = new byte[32];
        TOKEN_RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String clientId = handler.getClientId();

        synchronized (sessionStateLock) {
            SessionRecord old = recordsByClientId.remove(clientId);
            if (old != null) {
                recordsByToken.remove(old.sessionToken);
                old.expired = true;
                if (old.expirationFuture != null) {
                    old.expirationFuture.cancel(false);
                }
            }
            String viewing = viewingShowtimeByClient.get(clientId);
            SessionRecord record = new SessionRecord(token, clientId, user, viewing, handler);
            recordsByToken.put(token, record);
            recordsByClientId.put(clientId, record);
            authenticatedUsers.put(clientId, user);
        }
        return token;
    }

    /**
     * Hủy Session Token ngay lập tức (khi người dùng chủ động LOGOUT).
     */
    public void invalidateSession(String clientId) {
        if (clientId == null) {
            return;
        }
        synchronized (sessionStateLock) {
            SessionRecord old = recordsByClientId.remove(clientId);
            if (old != null) {
                recordsByToken.remove(old.sessionToken);
                old.expired = true;
                if (old.expirationFuture != null) {
                    old.expirationFuture.cancel(false);
                }
                old.pendingPushMessages.clear();
            }
            authenticatedUsers.remove(clientId);
        }
    }

    public void unregister(String clientId) {
        ClientHandler removed;
        synchronized (sessionStateLock) {
            removed = sessions.remove(clientId);
            viewingShowtimeByClient.remove(clientId);
            authenticatedUsers.remove(clientId);
            SessionRecord old = recordsByClientId.remove(clientId);
            if (old != null) {
                recordsByToken.remove(old.sessionToken);
                old.expired = true;
                if (old.expirationFuture != null) {
                    old.expirationFuture.cancel(false);
                }
                old.pendingPushMessages.clear();
            }
        }
        if (removed != null) {
            for (SessionListener listener : listeners) {
                listener.onClientDisconnected(clientId);
            }
        }
    }

    /**
     * Xử lý khi kết nối TCP của ClientHandler kết thúc.
     * - Nếu đóng có chủ đích (DISCONNECT) hoặc chưa có phiên đăng nhập (chưa có token) hoặc gracePeriod <= 0:
     *   hủy phiên ngay lập tức và trả về false để giải phóng ghế.
     * - Nếu đứt kết nối bất thường khi đã có Session Token:
     *   chuyển phiên sang trạng thái chờ khôi phục trong gracePeriodMillis và trả về true.
     */
    public boolean detachOrUnregister(ClientHandler handler,
                                        boolean gracefulDisconnect,
                                        long gracePeriodMillis,
                                        Consumer<String> onGraceExpired) {
        if (handler == null) {
            return false;
        }
        String clientId = handler.getClientId();
        boolean detached = false;
        boolean notifyRemoved = false;

        synchronized (sessionStateLock) {
            SessionRecord rec = recordsByClientId.get(clientId);
            if (rec != null && rec.activeHandler != null && rec.activeHandler != handler) {
                // Phiên đã được handler mới tiếp quản qua RESUME_SESSION trước khi cleanup() chạy tới đây
                return true;
            }

            ClientHandler removedTcp = sessions.remove(clientId, handler) ? handler : null;

            if (!gracefulDisconnect && gracePeriodMillis > 0 && rec != null && !rec.expired) {
                rec.activeHandler = null;
                rec.viewingShowtimeId = viewingShowtimeByClient.get(clientId);
                if (rec.expirationFuture != null) {
                    rec.expirationFuture.cancel(false);
                }
                if (!graceScheduler.isShutdown()) {
                    rec.expirationFuture = graceScheduler.schedule(
                            () -> expireDetachedSession(rec, onGraceExpired),
                            gracePeriodMillis,
                            TimeUnit.MILLISECONDS
                    );
                }
                detached = true;
            } else {
                viewingShowtimeByClient.remove(clientId);
                authenticatedUsers.remove(clientId);
                if (rec != null) {
                    recordsByClientId.remove(clientId, rec);
                    recordsByToken.remove(rec.sessionToken, rec);
                    rec.expired = true;
                    if (rec.expirationFuture != null) {
                        rec.expirationFuture.cancel(false);
                    }
                    rec.pendingPushMessages.clear();
                }
                notifyRemoved = (removedTcp != null);
            }
        }

        if (detached) {
            for (SessionListener listener : listeners) {
                listener.onSessionDetached(clientId, gracePeriodMillis);
            }
            return true;
        }

        if (notifyRemoved) {
            for (SessionListener listener : listeners) {
                listener.onClientDisconnected(clientId);
            }
        }
        return false;
    }

    private void expireDetachedSession(SessionRecord rec, Consumer<String> onGraceExpired) {
        boolean shouldRelease = false;
        synchronized (sessionStateLock) {
            if (!rec.expired && rec.activeHandler == null) {
                rec.expired = true;
                recordsByClientId.remove(rec.clientId, rec);
                recordsByToken.remove(rec.sessionToken, rec);
                viewingShowtimeByClient.remove(rec.clientId);
                authenticatedUsers.remove(rec.clientId);
                rec.pendingPushMessages.clear();
                shouldRelease = true;
            }
        }
        if (shouldRelease) {
            if (onGraceExpired != null) {
                onGraceExpired.accept(rec.clientId);
            }
            for (SessionListener listener : listeners) {
                listener.onClientDisconnected(rec.clientId);
            }
        }
    }

    /**
     * Gắn kết nối Socket mới vào phiên làm việc cũ dựa trên Session Token hợp lệ.
     */
    public ResumeResult resumeSession(String sessionToken, ClientHandler newHandler, String requestedShowtimeId)
            throws AuthException {
        if (sessionToken == null || sessionToken.isBlank() || newHandler == null) {
            throw new AuthException(ErrorCode.SESSION_EXPIRED, "Thiếu session token để khôi phục phiên");
        }

        ClientHandler previousHandler = null;
        String restoredClientId;
        User restoredUser;
        String effectiveShowtime;
        List<Message> bufferedPushes;
        String tempClientId = newHandler.getClientId();

        synchronized (sessionStateLock) {
            SessionRecord rec = recordsByToken.get(sessionToken);
            if (rec == null || rec.expired) {
                throw new AuthException(ErrorCode.SESSION_EXPIRED,
                        "Phiên làm việc đã hết hạn hoặc không tồn tại, vui lòng đăng nhập lại");
            }

            if (rec.expirationFuture != null) {
                rec.expirationFuture.cancel(false);
                rec.expirationFuture = null;
            }

            if (rec.activeHandler != null && rec.activeHandler != newHandler) {
                previousHandler = rec.activeHandler;
                previousHandler.markSuperseded();
                sessions.remove(rec.clientId, previousHandler);
            }

            sessions.remove(tempClientId, newHandler);
            viewingShowtimeByClient.remove(tempClientId);
            authenticatedUsers.remove(tempClientId);

            restoredClientId = rec.clientId;
            restoredUser = rec.user;
            if (requestedShowtimeId != null && !requestedShowtimeId.isBlank()) {
                rec.viewingShowtimeId = requestedShowtimeId;
            }
            effectiveShowtime = rec.viewingShowtimeId;

            newHandler.adoptResumedSession(restoredClientId, restoredUser, rec.sessionToken);
            rec.activeHandler = newHandler;
            sessions.put(restoredClientId, newHandler);
            authenticatedUsers.put(restoredClientId, restoredUser);
            if (effectiveShowtime != null && !effectiveShowtime.isBlank()) {
                viewingShowtimeByClient.put(restoredClientId, effectiveShowtime);
            }

            bufferedPushes = new ArrayList<>(rec.pendingPushMessages);
            rec.pendingPushMessages.clear();
        }

        for (SessionListener listener : listeners) {
            listener.onSessionResumed(restoredClientId, newHandler.getRemoteAddress());
        }

        return new ResumeResult(
                restoredClientId,
                sessionToken,
                restoredUser,
                effectiveShowtime,
                bufferedPushes,
                previousHandler
        );
    }

    public List<ClientSessionInfo> getActiveSessionsSnapshot() {
        List<ClientSessionInfo> result = new ArrayList<>();
        synchronized (sessionStateLock) {
            for (Map.Entry<String, ClientHandler> entry : sessions.entrySet()) {
                String clientId = entry.getKey();
                ClientHandler handler = entry.getValue();
                User user = authenticatedUsers.get(clientId);
                if (user == null) {
                    SessionRecord rec = recordsByClientId.get(clientId);
                    if (rec != null) {
                        user = rec.user;
                    }
                }
                String email = user != null ? user.getEmail() : null;
                String viewing = viewingShowtimeByClient.get(clientId);
                result.add(new ClientSessionInfo(
                        clientId,
                        handler.getRemoteAddress(),
                        email,
                        viewing,
                        false
                ));
            }
            for (SessionRecord rec : recordsByClientId.values()) {
                if (!rec.expired && rec.activeHandler == null) {
                    String email = rec.user != null ? rec.user.getEmail() : null;
                    result.add(new ClientSessionInfo(
                            rec.clientId,
                            "(Chờ kết nối lại)",
                            email,
                            rec.viewingShowtimeId,
                            true
                    ));
                }
            }
        }
        result.sort((a, b) -> {
            int cmp = Boolean.compare(a.detached(), b.detached());
            return cmp != 0 ? cmp : a.clientId().compareTo(b.clientId());
        });
        return Collections.unmodifiableList(result);
    }

    public int getDetachedSessionCount() {
        synchronized (sessionStateLock) {
            int count = 0;
            for (SessionRecord rec : recordsByClientId.values()) {
                if (!rec.expired && rec.activeHandler == null) {
                    count++;
                }
            }
            return count;
        }
    }

    public void setAuthenticatedUser(String clientId, User user) {
        if (clientId == null) {
            return;
        }
        if (user == null) {
            authenticatedUsers.remove(clientId);
        } else {
            authenticatedUsers.put(clientId, user);
        }
    }

    public Map<String, User> getAuthenticatedUsersSnapshot() {
        return Map.copyOf(authenticatedUsers);
    }

    public void setViewingShowtime(String clientId, String showtimeId) {
        if (clientId != null && showtimeId != null) {
            viewingShowtimeByClient.put(clientId, showtimeId);
            SessionRecord rec = recordsByClientId.get(clientId);
            if (rec != null) {
                rec.viewingShowtimeId = showtimeId;
            }
        }
    }

    public int getOnlineCount() {
        return sessions.size();
    }

    public List<String> getOnlineClientIds() {
        return Collections.unmodifiableList(new ArrayList<>(sessions.keySet()));
    }

    public Map<String, String> getClientViewingSnapshot() {
        return Map.copyOf(viewingShowtimeByClient);
    }

    /**
     * Đẩy sự kiện cập nhật ghế tới tất cả các Client đang xem suất chiếu đó.
     */
    public void broadcastSeatUpdate(String showtimeId, List<Seat> updatedSeats) {
        if (showtimeId == null || updatedSeats == null || updatedSeats.isEmpty()) {
            return;
        }
        List<Seat> defensiveCopies = updatedSeats.stream().map(Seat::new).toList();
        Message pushMessage = Message.push(
                MessageType.SEAT_UPDATED,
                new SeatUpdateEvent(showtimeId, defensiveCopies)
        );

        for (Map.Entry<String, ClientHandler> entry : sessions.entrySet()) {
            String clientId = entry.getKey();
            String viewingShowtime = viewingShowtimeByClient.get(clientId);
            if (showtimeId.equals(viewingShowtime)) {
                entry.getValue().sendMessageSafely(pushMessage);
            }
        }

        for (SessionListener listener : listeners) {
            listener.onSeatsBroadcasted(showtimeId, defensiveCopies);
        }
    }

    /**
     * Gửi gói tin Push riêng cho một Client cụ thể (ví dụ BOOKING_COMPLETED từ IPN thanh toán).
     * Nếu Client đang tạm mất kết nối trong Grace Period, gói tin sẽ được đệm lại để giao ngay khi kết nối lại.
     */
    public boolean sendToClient(String clientId, Message message) {
        if (clientId == null || message == null) {
            return false;
        }
        ClientHandler handler = sessions.get(clientId);
        if (handler != null) {
            return handler.sendMessageSafely(message);
        }
        synchronized (sessionStateLock) {
            SessionRecord rec = recordsByClientId.get(clientId);
            if (rec != null && !rec.expired && rec.activeHandler == null) {
                if (rec.pendingPushMessages.size() < MAX_BUFFERED_PUSHES_PER_DETACHED_SESSION) {
                    rec.pendingPushMessages.add(message);
                }
                return true;
            }
        }
        return false;
    }

    public void clearDetachedSessions() {
        synchronized (sessionStateLock) {
            for (SessionRecord rec : recordsByClientId.values()) {
                rec.expired = true;
                if (rec.expirationFuture != null) {
                    rec.expirationFuture.cancel(false);
                }
                rec.pendingPushMessages.clear();
            }
            recordsByClientId.clear();
            recordsByToken.clear();
        }
    }

    @Override
    public void close() {
        clearDetachedSessions();
        graceScheduler.shutdownNow();
    }
}
