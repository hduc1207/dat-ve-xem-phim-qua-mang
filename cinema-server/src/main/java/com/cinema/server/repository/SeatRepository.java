package com.cinema.server.repository;

import com.cinema.server.config.DatabaseManager;
import com.cinema.shared.enums.SeatStatus;
import com.cinema.shared.enums.SeatType;
import com.cinema.shared.exception.SeatHoldExpiredException;
import com.cinema.shared.exception.TicketSoldOutException;
import com.cinema.shared.model.Seat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Thao tác dữ liệu ghế ngồi theo suất chiếu và cập nhật trạng thái an toàn ở tầng SQL Server.
 */
public class SeatRepository {

    public record ShowtimeSeatStats(
            String showtimeId,
            String movieTitle,
            String roomName,
            LocalDateTime startTime,
            int availableCount,
            int holdingCount,
            int bookedCount
    ) {
        public int totalSeats() {
            return availableCount + holdingCount + bookedCount;
        }

        public int occupancyPercent() {
            int total = totalSeats();
            return total <= 0 ? 0 : (int) Math.round((bookedCount * 100.0) / total);
        }
    }

    private static final String SELECT_SEATS_SQL = """
            SELECT ShowtimeId, SeatId, RowLabel, RowIndex, ColIndex,
                   SeatType, Price, Status, HeldByClientId, HoldExpiresAt
            FROM dbo.ShowtimeSeats
            WHERE ShowtimeId = ?
            ORDER BY RowIndex ASC, ColIndex ASC
            """;

    private final DatabaseManager db;

    public SeatRepository(DatabaseManager db) {
        this.db = db;
    }

    public List<Seat> findByShowtimeId(String showtimeId) throws SQLException {
        List<Seat> seats = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(SELECT_SEATS_SQL)) {
            ps.setString(1, showtimeId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    seats.add(mapRow(rs));
                }
            }
        }
        return seats;
    }

    /**
     * Đếm số ghế đang được clientId giữ trong cùng một suất chiếu (hỗ trợ giới hạn C-03).
     */
    public int countActiveHoldsByClient(String showtimeId, String clientId) throws SQLException {
        if (db == null) {
            return (int) findByShowtimeId(showtimeId).stream()
                    .filter(s -> s.getStatus() == SeatStatus.HOLDING && clientId.equals(s.getHeldByClientId()))
                    .count();
        }
        String sql = """
                SELECT COUNT(*)
                FROM dbo.ShowtimeSeats
                WHERE ShowtimeId = ? AND Status = 'HOLDING' AND HeldByClientId = ?
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, showtimeId);
            ps.setString(2, clientId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /**
     * Gia hạn thời gian giữ ghế khi khách bắt đầu thanh toán (C-04).
     */
    public void extendSeatHold(Connection conn, String showtimeId, List<String> seatIds,
                               String clientId, Instant newExpiresAt) throws SQLException {
        if (newExpiresAt == null || seatIds == null || seatIds.isEmpty()) {
            return;
        }
        String sql = """
                UPDATE dbo.ShowtimeSeats
                SET HoldExpiresAt = ?
                WHERE ShowtimeId = ? AND SeatId = ? AND Status = 'HOLDING' AND HeldByClientId = ?
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (String seatId : seatIds) {
                DatabaseManager.setUtcInstant(ps, 1, newExpiresAt);
                ps.setString(2, showtimeId);
                ps.setString(3, seatId);
                ps.setString(4, clientId);
                ps.executeUpdate();
            }
        }
    }

    /**
     * Giữ toàn bộ danh sách ghế theo nguyên tắc All-or-Nothing trong một SQL Transaction.
     * Sắp xếp seatIds trước khi cập nhật để tránh deadlock khi 2 luồng đặt giao nhau.
     */
    public List<Seat> holdSeatsAtomically(String showtimeId, List<String> seatIds,
                                          String clientId, Instant expiresAt)
            throws SQLException, TicketSoldOutException {
        List<String> sortedSeatIds = seatIds.stream().distinct().sorted().toList();
        String updateSql = """
                UPDATE dbo.ShowtimeSeats
                SET Status = 'HOLDING', HeldByClientId = ?, HoldExpiresAt = ?
                WHERE ShowtimeId = ? AND SeatId = ? AND Status = 'AVAILABLE'
                """;

        try (Connection conn = db.getConnection()) {
            boolean previousAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                List<String> conflictSeats = new ArrayList<>();
                try (PreparedStatement ps = conn.prepareStatement(updateSql)) {
                    for (String seatId : sortedSeatIds) {
                        ps.setString(1, clientId);
                        DatabaseManager.setUtcInstant(ps, 2, expiresAt);
                        ps.setString(3, showtimeId);
                        ps.setString(4, seatId);
                        if (ps.executeUpdate() == 0) {
                            conflictSeats.add(seatId);
                        }
                    }
                }

                if (!conflictSeats.isEmpty()) {
                    conn.rollback();
                    throw new TicketSoldOutException(
                            "Không thể giữ ghế vì đã có người nhanh tay hơn hoặc ghế không hợp lệ: " + conflictSeats,
                            conflictSeats
                    );
                }

                List<Seat> updatedSeats = findSpecificSeats(conn, showtimeId, sortedSeatIds);
                conn.commit();
                return updatedSeats;
            } catch (SQLException | TicketSoldOutException ex) {
                DatabaseManager.rollbackQuietly(conn);
                throw ex;
            } finally {
                conn.setAutoCommit(previousAutoCommit);
            }
        }
    }

    /**
     * Nhả một danh sách ghế cụ thể đang được giữ bởi chính clientId đó.
     */
    public List<Seat> releaseSeats(String showtimeId, List<String> seatIds, String clientId) throws SQLException {
        List<String> sortedSeatIds = seatIds.stream().distinct().sorted().toList();
        String updateSql = """
                UPDATE dbo.ShowtimeSeats
                SET Status = 'AVAILABLE', HeldByClientId = NULL, HoldExpiresAt = NULL
                WHERE ShowtimeId = ? AND SeatId = ? AND Status = 'HOLDING' AND HeldByClientId = ?
                """;

        try (Connection conn = db.getConnection()) {
            boolean previousAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                List<String> releasedIds = new ArrayList<>();
                try (PreparedStatement ps = conn.prepareStatement(updateSql)) {
                    for (String seatId : sortedSeatIds) {
                        ps.setString(1, showtimeId);
                        ps.setString(2, seatId);
                        ps.setString(3, clientId);
                        if (ps.executeUpdate() > 0) {
                            releasedIds.add(seatId);
                        }
                    }
                }
                List<Seat> releasedSeats = releasedIds.isEmpty()
                        ? List.of()
                        : findSpecificSeats(conn, showtimeId, releasedIds);
                conn.commit();
                return releasedSeats;
            } catch (SQLException ex) {
                DatabaseManager.rollbackQuietly(conn);
                throw ex;
            } finally {
                conn.setAutoCommit(previousAutoCommit);
            }
        }
    }

    /**
     * Giải phóng toàn bộ ghế đang giữ của một Client trong một suất chiếu cụ thể (TB-01).
     */
    public List<Seat> releaseSeatsHeldByClientForShowtime(String clientId, String showtimeId) throws SQLException {
        if (db == null) {
            return releaseSeatsHeldByClient(clientId).getOrDefault(showtimeId, List.of());
        }
        String selectSql = """
                SELECT ShowtimeId, SeatId, RowLabel, RowIndex, ColIndex,
                       SeatType, Price, Status, HeldByClientId, HoldExpiresAt
                FROM dbo.ShowtimeSeats
                WHERE ShowtimeId = ? AND Status = 'HOLDING' AND HeldByClientId = ?
                """;
        String updateSql = """
                UPDATE dbo.ShowtimeSeats
                SET Status = 'AVAILABLE', HeldByClientId = NULL, HoldExpiresAt = NULL
                WHERE ShowtimeId = ? AND Status = 'HOLDING' AND HeldByClientId = ?
                """;

        try (Connection conn = db.getConnection()) {
            boolean previousAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                List<Seat> released = new ArrayList<>();
                try (PreparedStatement selectPs = conn.prepareStatement(selectSql)) {
                    selectPs.setString(1, showtimeId);
                    selectPs.setString(2, clientId);
                    try (ResultSet rs = selectPs.executeQuery()) {
                        while (rs.next()) {
                            Seat seat = mapRow(rs);
                            seat.setStatus(SeatStatus.AVAILABLE);
                            seat.setHeldByClientId(null);
                            seat.setHoldExpiresAt(null);
                            released.add(seat);
                        }
                    }
                }
                if (!released.isEmpty()) {
                    try (PreparedStatement updatePs = conn.prepareStatement(updateSql)) {
                        updatePs.setString(1, showtimeId);
                        updatePs.setString(2, clientId);
                        updatePs.executeUpdate();
                    }
                }
                conn.commit();
                return released;
            } catch (SQLException ex) {
                DatabaseManager.rollbackQuietly(conn);
                throw ex;
            } finally {
                conn.setAutoCommit(previousAutoCommit);
            }
        }
    }

    /**
     * Truy vấn danh sách các suất chiếu hiện có ghế giữ đã hết hạn (TB-01).
     * Trả về null nếu chạy với test stub không có DatabaseManager.
     */
    public List<String> findShowtimeIdsWithExpiredHolds(Instant now) throws SQLException {
        if (db == null) {
            return null;
        }
        String sql = """
                SELECT DISTINCT ShowtimeId
                FROM dbo.ShowtimeSeats
                WHERE Status = 'HOLDING' AND HoldExpiresAt IS NOT NULL AND HoldExpiresAt <= ?
                ORDER BY ShowtimeId ASC
                """;
        List<String> showtimeIds = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            DatabaseManager.setUtcInstant(ps, 1, now);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    showtimeIds.add(rs.getString("ShowtimeId"));
                }
            }
        }
        return showtimeIds;
    }

    /**
     * Thu hồi ghế quá hạn cho duy nhất một suất chiếu để tránh khóa chéo toàn rạp (TB-01).
     */
    public List<Seat> releaseExpiredHoldsForShowtime(String showtimeId, Instant now) throws SQLException {
        if (db == null) {
            return releaseExpiredHolds(now).getOrDefault(showtimeId, List.of());
        }
        String selectSql = """
                SELECT ShowtimeId, SeatId, RowLabel, RowIndex, ColIndex,
                       SeatType, Price, Status, HeldByClientId, HoldExpiresAt
                FROM dbo.ShowtimeSeats
                WHERE ShowtimeId = ? AND Status = 'HOLDING' AND HoldExpiresAt IS NOT NULL AND HoldExpiresAt <= ?
                """;
        String updateSql = """
                UPDATE dbo.ShowtimeSeats
                SET Status = 'AVAILABLE', HeldByClientId = NULL, HoldExpiresAt = NULL
                WHERE ShowtimeId = ? AND Status = 'HOLDING' AND HoldExpiresAt IS NOT NULL AND HoldExpiresAt <= ?
                """;

        try (Connection conn = db.getConnection()) {
            boolean previousAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                List<Seat> released = new ArrayList<>();
                try (PreparedStatement selectPs = conn.prepareStatement(selectSql)) {
                    selectPs.setString(1, showtimeId);
                    DatabaseManager.setUtcInstant(selectPs, 2, now);
                    try (ResultSet rs = selectPs.executeQuery()) {
                        while (rs.next()) {
                            Seat seat = mapRow(rs);
                            seat.setStatus(SeatStatus.AVAILABLE);
                            seat.setHeldByClientId(null);
                            seat.setHoldExpiresAt(null);
                            released.add(seat);
                        }
                    }
                }
                if (!released.isEmpty()) {
                    try (PreparedStatement updatePs = conn.prepareStatement(updateSql)) {
                        updatePs.setString(1, showtimeId);
                        DatabaseManager.setUtcInstant(updatePs, 2, now);
                        updatePs.executeUpdate();
                    }
                }
                conn.commit();
                return released;
            } catch (SQLException ex) {
                DatabaseManager.rollbackQuietly(conn);
                throw ex;
            } finally {
                conn.setAutoCommit(previousAutoCommit);
            }
        }
    }

    /**
     * Giải phóng toàn bộ ghế đang giữ của một Client khi Client bị ngắt kết nối đột ngột.
     */
    public Map<String, List<Seat>> releaseSeatsHeldByClient(String clientId) throws SQLException {
        String selectSql = """
                SELECT ShowtimeId, SeatId, RowLabel, RowIndex, ColIndex,
                       SeatType, Price, Status, HeldByClientId, HoldExpiresAt
                FROM dbo.ShowtimeSeats
                WHERE Status = 'HOLDING' AND HeldByClientId = ?
                """;
        String updateSql = """
                UPDATE dbo.ShowtimeSeats
                SET Status = 'AVAILABLE', HeldByClientId = NULL, HoldExpiresAt = NULL
                WHERE Status = 'HOLDING' AND HeldByClientId = ?
                """;

        try (Connection conn = db.getConnection()) {
            boolean previousAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                Map<String, List<Seat>> releasedByShowtime = new LinkedHashMap<>();
                try (PreparedStatement selectPs = conn.prepareStatement(selectSql)) {
                    selectPs.setString(1, clientId);
                    try (ResultSet rs = selectPs.executeQuery()) {
                        while (rs.next()) {
                            Seat seat = mapRow(rs);
                            seat.setStatus(SeatStatus.AVAILABLE);
                            seat.setHeldByClientId(null);
                            seat.setHoldExpiresAt(null);
                            releasedByShowtime
                                    .computeIfAbsent(seat.getShowtimeId(), k -> new ArrayList<>())
                                    .add(seat);
                        }
                    }
                }

                if (!releasedByShowtime.isEmpty()) {
                    try (PreparedStatement updatePs = conn.prepareStatement(updateSql)) {
                        updatePs.setString(1, clientId);
                        updatePs.executeUpdate();
                    }
                }

                conn.commit();
                return releasedByShowtime;
            } catch (SQLException ex) {
                DatabaseManager.rollbackQuietly(conn);
                throw ex;
            } finally {
                conn.setAutoCommit(previousAutoCommit);
            }
        }
    }

    /**
     * Giải phóng tất cả các ghế giữ quá hạn (HoldExpiresAt <= now) và trả về theo từng suất chiếu.
     */
    public Map<String, List<Seat>> releaseExpiredHolds(Instant now) throws SQLException {
        String selectSql = """
                SELECT ShowtimeId, SeatId, RowLabel, RowIndex, ColIndex,
                       SeatType, Price, Status, HeldByClientId, HoldExpiresAt
                FROM dbo.ShowtimeSeats
                WHERE Status = 'HOLDING' AND HoldExpiresAt IS NOT NULL AND HoldExpiresAt <= ?
                """;
        String updateSql = """
                UPDATE dbo.ShowtimeSeats
                SET Status = 'AVAILABLE', HeldByClientId = NULL, HoldExpiresAt = NULL
                WHERE Status = 'HOLDING' AND HoldExpiresAt IS NOT NULL AND HoldExpiresAt <= ?
                """;

        try (Connection conn = db.getConnection()) {
            boolean previousAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                Map<String, List<Seat>> releasedByShowtime = new LinkedHashMap<>();
                try (PreparedStatement selectPs = conn.prepareStatement(selectSql)) {
                    DatabaseManager.setUtcInstant(selectPs, 1, now);
                    try (ResultSet rs = selectPs.executeQuery()) {
                        while (rs.next()) {
                            Seat seat = mapRow(rs);
                            seat.setStatus(SeatStatus.AVAILABLE);
                            seat.setHeldByClientId(null);
                            seat.setHoldExpiresAt(null);
                            releasedByShowtime
                                    .computeIfAbsent(seat.getShowtimeId(), k -> new ArrayList<>())
                                    .add(seat);
                        }
                    }
                }

                if (!releasedByShowtime.isEmpty()) {
                    try (PreparedStatement updatePs = conn.prepareStatement(updateSql)) {
                        DatabaseManager.setUtcInstant(updatePs, 1, now);
                        updatePs.executeUpdate();
                    }
                }

                conn.commit();
                return releasedByShowtime;
            } catch (SQLException ex) {
                DatabaseManager.rollbackQuietly(conn);
                throw ex;
            } finally {
                conn.setAutoCommit(previousAutoCommit);
            }
        }
    }

    /**
     * Chốt ghế từ HOLDING sang BOOKED trong cùng Transaction tạo đơn hàng & xuất vé.
     */
    public List<Seat> markSeatsBooked(Connection conn, String showtimeId, List<String> seatIds,
                                      String clientId, Instant now)
            throws SQLException, SeatHoldExpiredException {
        List<String> sortedSeatIds = seatIds.stream().distinct().sorted().toList();
        String updateSql = """
                UPDATE dbo.ShowtimeSeats
                SET Status = 'BOOKED', HeldByClientId = NULL, HoldExpiresAt = NULL
                WHERE ShowtimeId = ? AND SeatId = ?
                  AND Status = 'HOLDING'
                  AND HeldByClientId = ?
                  AND (HoldExpiresAt IS NULL OR HoldExpiresAt > ?)
                """;

        List<String> expiredOrInvalidSeats = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(updateSql)) {
            for (String seatId : sortedSeatIds) {
                ps.setString(1, showtimeId);
                ps.setString(2, seatId);
                ps.setString(3, clientId);
                DatabaseManager.setUtcInstant(ps, 4, now);
                if (ps.executeUpdate() == 0) {
                    expiredOrInvalidSeats.add(seatId);
                }
            }
        }

        if (!expiredOrInvalidSeats.isEmpty()) {
            throw new SeatHoldExpiredException(
                    "Thời gian giữ ghế đã hết hoặc ghế không thuộc phiên đặt vé hiện tại: " + expiredOrInvalidSeats,
                    expiredOrInvalidSeats
            );
        }

        return findSpecificSeats(conn, showtimeId, sortedSeatIds);
    }

    List<Seat> findSpecificSeats(Connection conn, String showtimeId, List<String> seatIds) throws SQLException {
        if (seatIds == null || seatIds.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", seatIds.stream().map(id -> "?").toList());
        String sql = """
                SELECT ShowtimeId, SeatId, RowLabel, RowIndex, ColIndex,
                       SeatType, Price, Status, HeldByClientId, HoldExpiresAt
                FROM dbo.ShowtimeSeats
                WHERE ShowtimeId = ? AND SeatId IN (%s)
                ORDER BY RowIndex ASC, ColIndex ASC
                """.formatted(placeholders);

        List<Seat> result = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, showtimeId);
            for (int i = 0; i < seatIds.size(); i++) {
                ps.setString(i + 2, seatIds.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(mapRow(rs));
                }
            }
        }
        return result;
    }

    /**
     * Thống kê tổng hợp trạng thái ghế theo từng suất chiếu phục vụ Server Dashboard.
     */
    public List<ShowtimeSeatStats> getShowtimeSeatStats() throws SQLException {
        if (db == null) {
            return List.of();
        }
        String sql = """
                SELECT s.ShowtimeId,
                       m.Title AS MovieTitle,
                       r.RoomName,
                       s.StartTime,
                       SUM(CASE WHEN ss.Status = 'AVAILABLE' THEN 1 ELSE 0 END) AS AvailableCount,
                       SUM(CASE WHEN ss.Status = 'HOLDING' THEN 1 ELSE 0 END) AS HoldingCount,
                       SUM(CASE WHEN ss.Status = 'BOOKED' THEN 1 ELSE 0 END) AS BookedCount
                FROM dbo.Showtimes s
                JOIN dbo.Movies m ON s.MovieId = m.MovieId
                JOIN dbo.CinemaRooms r ON s.RoomId = r.RoomId
                LEFT JOIN dbo.ShowtimeSeats ss ON s.ShowtimeId = ss.ShowtimeId
                GROUP BY s.ShowtimeId, m.Title, r.RoomName, s.StartTime
                ORDER BY s.StartTime ASC
                """;
        List<ShowtimeSeatStats> stats = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Timestamp startTs = rs.getTimestamp("StartTime");
                stats.add(new ShowtimeSeatStats(
                        rs.getString("ShowtimeId"),
                        rs.getString("MovieTitle"),
                        rs.getString("RoomName"),
                        startTs != null ? startTs.toLocalDateTime() : null,
                        rs.getInt("AvailableCount"),
                        rs.getInt("HoldingCount"),
                        rs.getInt("BookedCount")
                ));
            }
        }
        return stats;
    }

    static Seat mapRow(ResultSet rs) throws SQLException {
        return new Seat(
                rs.getString("SeatId"),
                rs.getString("ShowtimeId"),
                rs.getString("RowLabel"),
                rs.getInt("RowIndex"),
                rs.getInt("ColIndex"),
                SeatType.valueOf(rs.getString("SeatType")),
                rs.getBigDecimal("Price"),
                SeatStatus.valueOf(rs.getString("Status")),
                rs.getString("HeldByClientId"),
                DatabaseManager.getUtcInstant(rs, "HoldExpiresAt")
        );
    }
}
