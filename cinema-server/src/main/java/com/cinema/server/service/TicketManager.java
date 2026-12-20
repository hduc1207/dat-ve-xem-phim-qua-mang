package com.cinema.server.service;

import com.cinema.server.network.ClientSessionRegistry;
import com.cinema.server.repository.MovieRepository;
import com.cinema.server.repository.SeatRepository;
import com.cinema.server.repository.ShowtimeRepository;
import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.exception.CinemaException;
import com.cinema.shared.exception.InvalidBookingException;
import com.cinema.shared.model.Movie;
import com.cinema.shared.model.Seat;
import com.cinema.shared.model.Showtime;
import com.cinema.shared.protocol.dto.HoldSeatResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Bộ quản lý vé trung tâm — xử lý đồng bộ hóa (Synchronization) theo từng suất chiếu để ngăn chặn Race Condition khi nhiều Client cùng đặt một ghế tại cùng thời điểm. */
public class TicketManager {

    private static final Logger log = LoggerFactory.getLogger(TicketManager.class);

    public interface SeatLifecycleListener {
        void onSeatsReleased(String showtimeId, List<Seat> releasedSeats, boolean expired);
    }

    private final MovieRepository movieRepository;
    private final ShowtimeRepository showtimeRepository;
    private final SeatRepository seatRepository;
    private final ClientSessionRegistry sessionRegistry;
    private final int holdDurationSeconds;
    private final int maxSeatsPerHold;
    private volatile SeatLifecycleListener lifecycleListener;

    /** Khóa riêng cho từng showtimeId giúp suất chiếu khác nhau không bị chặn lẫn nhau. */
    private final ConcurrentHashMap<String, Object> showtimeLocks = new ConcurrentHashMap<>();

    /** Theo dõi các suất chiếu mà mỗi Client từng giữ ghế để dọn sạch nhanh khi mất kết nối. */
    private final ConcurrentHashMap<String, Set<String>> clientHeldShowtimes = new ConcurrentHashMap<>();

    public TicketManager(MovieRepository movieRepository,
                         ShowtimeRepository showtimeRepository,
                         SeatRepository seatRepository,
                         ClientSessionRegistry sessionRegistry,
                         int holdDurationSeconds) {
        this(movieRepository, showtimeRepository, seatRepository, sessionRegistry, holdDurationSeconds, 8);
    }

    public TicketManager(MovieRepository movieRepository,
                         ShowtimeRepository showtimeRepository,
                         SeatRepository seatRepository,
                         ClientSessionRegistry sessionRegistry,
                         int holdDurationSeconds,
                         int maxSeatsPerHold) {
        this.movieRepository = movieRepository;
        this.showtimeRepository = showtimeRepository;
        this.seatRepository = seatRepository;
        this.sessionRegistry = sessionRegistry;
        this.holdDurationSeconds = Math.max(1, holdDurationSeconds);
        this.maxSeatsPerHold = Math.max(1, maxSeatsPerHold);
    }

    public int getHoldDurationSeconds() {
        return holdDurationSeconds;
    }

    public void setLifecycleListener(SeatLifecycleListener lifecycleListener) {
        this.lifecycleListener = lifecycleListener;
    }

    public Object getShowtimeLock(String showtimeId) {
        return showtimeLocks.computeIfAbsent(showtimeId, k -> new Object());
    }

    public List<Movie> getMovies() throws CinemaException {
        try {
            return movieRepository.findAll();
        } catch (SQLException e) {
            throw new CinemaException(ErrorCode.SERVER_ERROR, "Không thể tải danh sách phim", e);
        }
    }

    public List<Showtime> getShowtimes(String movieId) throws CinemaException {
        if (movieId == null || movieId.isBlank()) {
            throw new InvalidBookingException("Mã phim không được để trống");
        }
        try {
            return showtimeRepository.findByMovieId(movieId);
        } catch (SQLException e) {
            throw new CinemaException(ErrorCode.SERVER_ERROR, "Không thể tải danh sách suất chiếu", e);
        }
    }

    public List<Seat> getSeats(String showtimeId) throws CinemaException {
        if (showtimeId == null || showtimeId.isBlank()) {
            throw new InvalidBookingException("Mã suất chiếu không được để trống");
        }
        try {
            ensureShowtimeExists(showtimeId);
            synchronized (getShowtimeLock(showtimeId)) {
                return seatRepository.findByShowtimeId(showtimeId).stream()
                        .map(Seat::new)
                        .toList();
            }
        } catch (CinemaException e) {
            throw e;
        } catch (SQLException e) {
            throw new CinemaException(ErrorCode.SERVER_ERROR, "Không thể tải sơ đồ ghế", e);
        }
    }

    /** Giữ ghế đồng bộ tuyệt đối (All-or-Nothing) theo khóa của từng suất chiếu. */
    public HoldSeatResponse holdSeats(String showtimeId, List<String> seatIds, String clientId)
            throws CinemaException {
        validateSeatRequest(showtimeId, seatIds, clientId);

        List<String> distinctSeats = seatIds.stream().distinct().toList();
        if (distinctSeats.size() > maxSeatsPerHold) {
            throw new InvalidBookingException("Chỉ được giữ tối đa " + maxSeatsPerHold + " ghế mỗi lần");
        }

        ensureShowtimeBookable(showtimeId);

        Instant expiresAt = Instant.now().plusSeconds(holdDurationSeconds);
        List<Seat> heldSeats;

        synchronized (getShowtimeLock(showtimeId)) {
            try {
                int alreadyHeld = seatRepository.countActiveHoldsByClient(showtimeId, clientId);
                if (alreadyHeld + distinctSeats.size() > maxSeatsPerHold) {
                    throw new InvalidBookingException(
                            "Bạn chỉ được giữ tối đa " + maxSeatsPerHold + " ghế cho mỗi suất chiếu");
                }
                heldSeats = seatRepository.holdSeatsAtomically(showtimeId, distinctSeats, clientId, expiresAt);
            } catch (SQLException e) {
                throw new CinemaException(ErrorCode.SERVER_ERROR, "Lỗi CSDL khi giữ ghế", e);
            }
        }

        clientHeldShowtimes
                .computeIfAbsent(clientId, k -> ConcurrentHashMap.newKeySet())
                .add(showtimeId);

        // Broadcast bên ngoài khối synchronized để tránh giữ lock khi gửi qua mạng
        sessionRegistry.broadcastSeatUpdate(showtimeId, heldSeats);
        monitor().ifPresent(m -> m.onSeatsHeld(clientId, showtimeId,
                heldSeats.stream().map(Seat::getSeatId).toList(), expiresAt));

        BigDecimal totalAmount = heldSeats.stream()
                .map(Seat::getPrice)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        List<Seat> seatCopies = heldSeats.stream().map(Seat::new).toList();
        return new HoldSeatResponse(showtimeId, seatCopies, expiresAt, totalAmount);
    }

    /** Nhả một hoặc nhiều ghế do chính clientId đang giữ. */
    public boolean releaseSeats(String showtimeId, List<String> seatIds, String clientId)
            throws CinemaException {
        validateSeatRequest(showtimeId, seatIds, clientId);
        try {
            ensureShowtimeExists(showtimeId);
        } catch (SQLException e) {
            throw new CinemaException(ErrorCode.SERVER_ERROR, "Lỗi CSDL khi kiểm tra suất chiếu", e);
        }

        List<Seat> releasedSeats;
        synchronized (getShowtimeLock(showtimeId)) {
            try {
                releasedSeats = seatRepository.releaseSeats(showtimeId, seatIds, clientId);
            } catch (SQLException e) {
                throw new CinemaException(ErrorCode.SERVER_ERROR, "Lỗi CSDL khi nhả ghế", e);
            }
        }

        if (!releasedSeats.isEmpty()) {
            sessionRegistry.broadcastSeatUpdate(showtimeId, releasedSeats);
            monitor().ifPresent(m -> m.onSeatsReleased(clientId, showtimeId,
                    releasedSeats.stream().map(Seat::getSeatId).toList()));
            // TB-04: Cập nhật đơn PENDING_PAYMENT tương ứng khi nhả ghế thủ công
            if (lifecycleListener != null) {
                lifecycleListener.onSeatsReleased(showtimeId, releasedSeats, false);
            }
            return true;
        }
        return false;
    }

    /** Giải phóng toàn bộ ghế đang giữ của một Client khi ngắt kết nối đột ngột (xử lý từng suất chiếu, không đệ quy). */
    public void releaseAllSeatsForClient(String clientId) {
        if (clientId == null || clientId.isBlank()) {
            return;
        }
        monitor().ifPresent(m -> m.onAllSeatsReleased(clientId, "đăng xuất / ngắt kết nối"));
        Set<String> touchedShowtimes = clientHeldShowtimes.remove(clientId);
        try {
            if (touchedShowtimes != null && !touchedShowtimes.isEmpty()) {
                List<String> sortedShowtimes = new ArrayList<>(touchedShowtimes);
                sortedShowtimes.sort(String::compareTo);
                for (String showtimeId : sortedShowtimes) {
                    List<Seat> released;
                    synchronized (getShowtimeLock(showtimeId)) {
                        released = seatRepository.releaseSeatsHeldByClientForShowtime(clientId, showtimeId);
                    }
                    notifySeatsReleased(showtimeId, released, false);
                }
            } else {
                Map<String, List<Seat>> releasedByShowtime = seatRepository.releaseSeatsHeldByClient(clientId);
                releasedByShowtime.forEach((showtimeId, seats) -> notifySeatsReleased(showtimeId, seats, false));
            }
        } catch (SQLException e) {
            log.error("Lỗi giải phóng ghế khi client {} ngắt kết nối: {}", clientId, e.getMessage());
        }
    }

    /** Quét và trả lại các ghế giữ quá hạn TTL theo từng suất chiếu riêng biệt (TB-01: không khóa toàn rạp, không đệ quy). */
    public int releaseExpiredHolds() {
        try {
            Instant now = Instant.now();
            monitor().ifPresent(m -> m.expireHolds(now));
            List<String> expiredShowtimes = seatRepository.findShowtimeIdsWithExpiredHolds(now);
            int totalReleased = 0;

            if (expiredShowtimes != null) {
                for (String showtimeId : expiredShowtimes) {
                    List<Seat> released;
                    synchronized (getShowtimeLock(showtimeId)) {
                        released = seatRepository.releaseExpiredHoldsForShowtime(showtimeId, now);
                    }
                    totalReleased += released.size();
                    notifySeatsReleased(showtimeId, released, true);
                }
                return totalReleased;
            }

            // Fallback cho test stub in-memory (db == null)
            List<String> knownShowtimes = new ArrayList<>(showtimeLocks.keySet());
            knownShowtimes.sort(String::compareTo);
            for (String showtimeId : knownShowtimes) {
                Map<String, List<Seat>> releasedMap;
                synchronized (getShowtimeLock(showtimeId)) {
                    releasedMap = seatRepository.releaseExpiredHolds(now);
                }
                for (Map.Entry<String, List<Seat>> entry : releasedMap.entrySet()) {
                    totalReleased += entry.getValue().size();
                    notifySeatsReleased(entry.getKey(), entry.getValue(), true);
                }
            }
            return totalReleased;
        } catch (SQLException e) {
            log.error("Lỗi quét ghế hết hạn: {}", e.getMessage());
            return 0;
        }
    }

    private void notifySeatsReleased(String showtimeId, List<Seat> seats, boolean expired) {
        if (seats == null || seats.isEmpty()) {
            return;
        }
        sessionRegistry.broadcastSeatUpdate(showtimeId, seats);
        if (lifecycleListener != null) {
            lifecycleListener.onSeatsReleased(showtimeId, seats, expired);
        }
    }

    private java.util.Optional<com.cinema.server.monitor.ClientActivityMonitor> monitor() {
        return java.util.Optional.ofNullable(sessionRegistry).map(ClientSessionRegistry::getActivityMonitor);
    }

    public void ensureShowtimeBookable(String showtimeId) throws CinemaException {
        try {
            ensureShowtimeExists(showtimeId);
            if (showtimeRepository.hasStarted(showtimeId)) {
                throw new InvalidBookingException(ErrorCode.BOOKING_INVALID_STATE,
                        "Suất chiếu " + showtimeId + " đã bắt đầu, không thể đặt vé nữa");
            }
        } catch (SQLException e) {
            throw new CinemaException(ErrorCode.SERVER_ERROR, "Lỗi CSDL khi kiểm tra suất chiếu", e);
        }
    }

    private void ensureShowtimeExists(String showtimeId) throws SQLException, InvalidBookingException {
        if (!showtimeRepository.existsById(showtimeId)) {
            throw new InvalidBookingException(ErrorCode.RESOURCE_NOT_FOUND, "Suất chiếu không tồn tại: " + showtimeId);
        }
    }

    private void validateSeatRequest(String showtimeId, List<String> seatIds, String clientId)
            throws InvalidBookingException {
        if (showtimeId == null || showtimeId.isBlank()) {
            throw new InvalidBookingException("Mã suất chiếu không hợp lệ");
        }
        if (seatIds == null || seatIds.isEmpty()) {
            throw new InvalidBookingException("Danh sách ghế chọn không được rỗng");
        }
        if (clientId == null || clientId.isBlank()) {
            throw new InvalidBookingException("Thiếu định danh phiên kết nối Client");
        }
    }
}
