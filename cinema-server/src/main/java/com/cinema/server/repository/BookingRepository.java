package com.cinema.server.repository;

import com.cinema.server.config.DatabaseManager;
import com.cinema.shared.enums.BookingStatus;
import com.cinema.shared.enums.PaymentMethod;
import com.cinema.shared.enums.SeatStatus;
import com.cinema.shared.enums.SeatType;
import com.cinema.shared.exception.SeatHoldExpiredException;
import com.cinema.shared.model.Seat;
import com.cinema.shared.model.Ticket;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.dto.BookingSummary;
import com.cinema.shared.protocol.dto.ServerStatsSnapshot;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Quản lý lưu trữ đơn đặt vé, người dùng, vé điện tử và lịch sử thanh toán trên SQL Server. */
public class BookingRepository {

    public record PendingBookingRecord(String bookingId, String userId, BigDecimal totalAmount, Instant holdExpiresAt) {
        public PendingBookingRecord(String bookingId, BigDecimal totalAmount, Instant holdExpiresAt) {
            this(bookingId, null, totalAmount, holdExpiresAt);
        }
    }

    public record BookingConfirmationResult(List<Ticket> tickets, List<Seat> bookedSeats, BigDecimal totalAmount) {
    }

    public record PersistedBookingRecord(
            String bookingId,
            String userId,
            String showtimeId,
            List<String> seatIds,
            String heldByClientId,
            PaymentMethod paymentMethod,
            BookingStatus status,
            BigDecimal totalAmount,
            User customer
    ) {
    }

    private final DatabaseManager db;
    private final SeatRepository seatRepository;

    public BookingRepository(DatabaseManager db, SeatRepository seatRepository) {
        this.db = db;
        this.seatRepository = seatRepository;
    }

    /** Tạo đơn đặt vé ở trạng thái PENDING_PAYMENT dựa trên các ghế khách đang giữ hợp lệ. */
    public PendingBookingRecord createPendingBooking(String showtimeId, List<String> seatIds,
                                                     String clientId, User customer,
                                                     PaymentMethod paymentMethod, Instant now)
            throws SQLException, SeatHoldExpiredException {
        return createPendingBooking(showtimeId, seatIds, clientId, customer, paymentMethod, now, null);
    }

    public PendingBookingRecord createPendingBooking(String showtimeId, List<String> seatIds,
                                                     String clientId, User customer,
                                                     PaymentMethod paymentMethod,
                                                     Instant now, Instant extendedHoldExpiresAt)
            throws SQLException, SeatHoldExpiredException {
        if (db == null) {
            return createPendingBooking(showtimeId, seatIds, clientId, customer, paymentMethod, now);
        }
        List<String> sortedSeatIds = seatIds.stream().distinct().sorted().toList();

        try (Connection conn = db.getConnection()) {
            boolean previousAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                List<Seat> seats = seatRepository.findSpecificSeats(conn, showtimeId, sortedSeatIds);
                if (seats.size() != sortedSeatIds.size()) {
                    throw new SeatHoldExpiredException("Một số mã ghế không tồn tại trong suất chiếu.", sortedSeatIds);
                }

                List<String> invalidSeats = new ArrayList<>();
                BigDecimal totalAmount = BigDecimal.ZERO;
                Instant earliestExpiry = null;

                for (Seat seat : seats) {
                    boolean validHold = seat.getStatus() == SeatStatus.HOLDING
                            && clientId.equals(seat.getHeldByClientId())
                            && (seat.getHoldExpiresAt() == null || seat.getHoldExpiresAt().isAfter(now));
                    if (!validHold) {
                        invalidSeats.add(seat.getSeatId());
                    } else {
                        totalAmount = totalAmount.add(seat.getPrice());
                        if (seat.getHoldExpiresAt() != null
                                && (earliestExpiry == null || seat.getHoldExpiresAt().isBefore(earliestExpiry))) {
                            earliestExpiry = seat.getHoldExpiresAt();
                        }
                    }
                }

                if (!invalidSeats.isEmpty()) {
                    throw new SeatHoldExpiredException(
                            "Ghế không còn ở trạng thái đang giữ hợp lệ: " + invalidSeats,
                            invalidSeats
                    );
                }

                // Đồng bộ gia hạn giữ ghế với thời gian thanh toán nếu có
                Instant effectiveExpiry = earliestExpiry;
                if (extendedHoldExpiresAt != null && extendedHoldExpiresAt.isAfter(now)) {
                    seatRepository.extendSeatHold(conn, showtimeId, sortedSeatIds, clientId, extendedHoldExpiresAt);
                    effectiveExpiry = extendedHoldExpiresAt;
                }

                String userId = upsertUser(conn, customer);
                String bookingId = "BK-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
                String joinedSeats = String.join(",", sortedSeatIds);

                String insertBookingSql = """
                        INSERT INTO dbo.Bookings (BookingId, UserId, ShowtimeId, SeatIds, HeldByClientId, TotalAmount, PaymentMethod, Status, CreatedAt)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """;
                try (PreparedStatement ps = conn.prepareStatement(insertBookingSql)) {
                    ps.setString(1, bookingId);
                    ps.setString(2, userId);
                    ps.setString(3, showtimeId);
                    ps.setString(4, joinedSeats);
                    ps.setString(5, clientId);
                    ps.setBigDecimal(6, totalAmount);
                    ps.setString(7, paymentMethod.name());
                    ps.setString(8, BookingStatus.PENDING_PAYMENT.name());
                    DatabaseManager.setUtcInstant(ps, 9, now);
                    ps.executeUpdate();
                }

                String insertPaymentSql = """
                        INSERT INTO dbo.Payments (BookingId, PaymentMethod, Amount, Status, CreatedAt)
                        VALUES (?, ?, ?, 'PENDING', ?)
                        """;
                try (PreparedStatement ps = conn.prepareStatement(insertPaymentSql)) {
                    ps.setString(1, bookingId);
                    ps.setString(2, paymentMethod.name());
                    ps.setBigDecimal(3, totalAmount);
                    DatabaseManager.setUtcInstant(ps, 4, now);
                    ps.executeUpdate();
                }

                conn.commit();
                return new PendingBookingRecord(bookingId, userId, totalAmount, effectiveExpiry);
            } catch (SQLException | SeatHoldExpiredException ex) {
                DatabaseManager.rollbackQuietly(conn);
                throw ex;
            } finally {
                conn.setAutoCommit(previousAutoCommit);
            }
        }
    }

    /** Xác nhận thanh toán thành công: chốt ghế BOOKED, cập nhật đơn PAID, ghi Payment SUCCESS và phát hành vé. */
    public BookingConfirmationResult confirmBookingPaid(String bookingId, String showtimeId,
                                                          List<String> seatIds, String clientId,
                                                          String transactionCode, String rawResponse,
                                                          Instant now)
            throws SQLException, SeatHoldExpiredException {
        try (Connection conn = db.getConnection()) {
            boolean previousAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                List<Seat> bookedSeats = seatRepository.markSeatsBooked(conn, showtimeId, seatIds, clientId, now);

                String updateBookingSql = """
                        UPDATE dbo.Bookings
                        SET Status = 'PAID', PaidAt = ?
                        WHERE BookingId = ? AND Status = 'PENDING_PAYMENT'
                        """;
                try (PreparedStatement ps = conn.prepareStatement(updateBookingSql)) {
                    DatabaseManager.setUtcInstant(ps, 1, now);
                    ps.setString(2, bookingId);
                    if (ps.executeUpdate() == 0) {
                        throw new SeatHoldExpiredException("Đơn đặt vé không tồn tại hoặc không còn ở trạng thái chờ thanh toán.");
                    }
                }

                String updatePaymentSql = """
                        UPDATE dbo.Payments
                        SET Status = 'SUCCESS', TransactionCode = ?, RawResponse = ?
                        WHERE BookingId = ?
                        """;
                try (PreparedStatement ps = conn.prepareStatement(updatePaymentSql)) {
                    ps.setString(1, transactionCode);
                    ps.setString(2, rawResponse);
                    ps.setString(3, bookingId);
                    ps.executeUpdate();
                }

                ShowtimeMeta meta = loadShowtimeMeta(conn, showtimeId);
                List<Ticket> tickets = insertTickets(conn, bookingId, meta, bookedSeats, now);
                BigDecimal totalAmount = bookedSeats.stream()
                        .map(Seat::getPrice)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);

                conn.commit();
                return new BookingConfirmationResult(tickets, bookedSeats, totalAmount);
            } catch (SQLException | SeatHoldExpiredException ex) {
                DatabaseManager.rollbackQuietly(conn);
                throw ex;
            } finally {
                conn.setAutoCommit(previousAutoCommit);
            }
        }
    }

    /** Ghi nhận thanh toán đã trừ tiền thành công nhưng ghế giữ đã hết hạn (C-04) để xử lý hoàn tiền. */
    public void markBookingPaidExpired(String bookingId, String transactionCode, String rawResponse, Instant now)
            throws SQLException {
        String updateBookingSql = """
                UPDATE dbo.Bookings
                SET Status = 'PAID_EXPIRED', PaidAt = ?
                WHERE BookingId = ? AND Status IN ('PENDING_PAYMENT', 'EXPIRED', 'CANCELLED')
                """;
        String updatePaymentSql = """
                UPDATE dbo.Payments
                SET Status = 'SUCCESS', TransactionCode = ?, RawResponse = ?
                WHERE BookingId = ?
                """;
        try (Connection conn = db.getConnection()) {
            boolean previousAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement(updateBookingSql)) {
                    DatabaseManager.setUtcInstant(ps, 1, now);
                    ps.setString(2, bookingId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(updatePaymentSql)) {
                    ps.setString(1, transactionCode);
                    ps.setString(2, rawResponse);
                    ps.setString(3, bookingId);
                    ps.executeUpdate();
                }
                conn.commit();
            } catch (SQLException ex) {
                DatabaseManager.rollbackQuietly(conn);
                throw ex;
            } finally {
                conn.setAutoCommit(previousAutoCommit);
            }
        }
    }

    /** Tải thông tin đơn hàng từ SQL Server (dùng cho khôi phục sau restart C-07 và kiểm tra chủ sở hữu C-02). */
    public PersistedBookingRecord findBookingSnapshot(String bookingId) throws SQLException {
        if (db == null) {
            return null;
        }
        String sql = """
                SELECT b.BookingId, b.UserId, b.ShowtimeId, b.SeatIds, b.HeldByClientId,
                       b.PaymentMethod, b.Status, b.TotalAmount,
                       u.FullName, u.Email, u.Phone, u.Role
                FROM dbo.Bookings b
                JOIN dbo.Users u ON b.UserId = u.UserId
                WHERE b.BookingId = ?
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, bookingId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String rawSeats = rs.getString("SeatIds");
                    List<String> seatList = (rawSeats == null || rawSeats.isBlank())
                            ? List.of()
                            : List.of(rawSeats.split(","));
                    User customer = new User(
                            rs.getString("UserId"),
                            rs.getString("FullName"),
                            rs.getString("Email"),
                            rs.getString("Phone"),
                            rs.getString("Role")
                    );
                    return new PersistedBookingRecord(
                            rs.getString("BookingId"),
                            rs.getString("UserId"),
                            rs.getString("ShowtimeId"),
                            seatList,
                            rs.getString("HeldByClientId"),
                            PaymentMethod.fromDatabase(rs.getString("PaymentMethod")),
                            BookingStatus.valueOf(rs.getString("Status")),
                            rs.getBigDecimal("TotalAmount"),
                            customer
                    );
                }
            }
        }
        return null;
    }

    public List<String> findPendingBookingIds() throws SQLException {
        if (db == null) {
            return List.of();
        }
        String sql = "SELECT BookingId FROM dbo.Bookings WHERE Status = 'PENDING_PAYMENT' AND PaymentMethod = 'PAYOS'";
        List<String> ids = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                ids.add(rs.getString(1));
            }
        }
        return ids;
    }

    public void updateBookingFailedOrCancelled(String bookingId, BookingStatus status, String rawResponse) throws SQLException {
        String updateBookingSql = "UPDATE dbo.Bookings SET Status = ? WHERE BookingId = ? AND Status = 'PENDING_PAYMENT'";
        String updatePaymentSql = "UPDATE dbo.Payments SET Status = 'FAILED', RawResponse = ? WHERE BookingId = ? AND Status = 'PENDING'";

        try (Connection conn = db.getConnection()) {
            boolean previousAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement(updateBookingSql)) {
                    ps.setString(1, status.name());
                    ps.setString(2, bookingId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(updatePaymentSql)) {
                    ps.setString(1, rawResponse);
                    ps.setString(2, bookingId);
                    ps.executeUpdate();
                }
                conn.commit();
            } catch (SQLException ex) {
                DatabaseManager.rollbackQuietly(conn);
                throw ex;
            } finally {
                conn.setAutoCommit(previousAutoCommit);
            }
        }
    }

    public List<Ticket> findTicketsByBookingId(String bookingId) throws SQLException {
        String sql = """
                SELECT t.TicketCode, t.BookingId, t.ShowtimeId, m.Title AS MovieTitle,
                       r.RoomName, s.StartTime, t.SeatId, ss.SeatType,
                       t.FinalPrice, t.QrContent, t.IssuedAt
                FROM dbo.Tickets t
                JOIN dbo.Showtimes s ON t.ShowtimeId = s.ShowtimeId
                JOIN dbo.Movies m ON s.MovieId = m.MovieId
                JOIN dbo.CinemaRooms r ON s.RoomId = r.RoomId
                JOIN dbo.ShowtimeSeats ss ON t.ShowtimeId = ss.ShowtimeId AND t.SeatId = ss.SeatId
                WHERE t.BookingId = ?
                ORDER BY t.SeatId
                """;
        List<Ticket> tickets = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, bookingId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Timestamp startTs = rs.getTimestamp("StartTime");
                    tickets.add(new Ticket(
                            rs.getString("TicketCode"),
                            rs.getString("BookingId"),
                            rs.getString("ShowtimeId"),
                            rs.getString("MovieTitle"),
                            rs.getString("RoomName"),
                            startTs != null ? startTs.toLocalDateTime() : null,
                            rs.getString("SeatId"),
                            SeatType.valueOf(rs.getString("SeatType")),
                            rs.getBigDecimal("FinalPrice"),
                            rs.getString("QrContent"),
                            DatabaseManager.getUtcInstant(rs, "IssuedAt")
                    ));
                }
            }
        }
        return tickets;
    }

    /** Lấy 50 đơn gần nhất của một người dùng (phục vụ màn hình "Đơn của tôi" trên GUI Client). */
    public List<BookingSummary> findBookingsByUser(String userId) throws SQLException {
        String sql = """
                SELECT TOP 50 b.BookingId, b.ShowtimeId, m.Title AS MovieTitle, r.RoomName,
                       s.StartTime, b.SeatIds, b.TotalAmount, b.PaymentMethod, b.Status, b.CreatedAt
                FROM dbo.Bookings b
                JOIN dbo.Showtimes s ON b.ShowtimeId = s.ShowtimeId
                JOIN dbo.Movies m ON s.MovieId = m.MovieId
                JOIN dbo.CinemaRooms r ON s.RoomId = r.RoomId
                WHERE b.UserId = ?
                ORDER BY b.CreatedAt DESC
                """;
        List<BookingSummary> result = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Timestamp startTs = rs.getTimestamp("StartTime");
                    result.add(new BookingSummary(
                            rs.getString("BookingId"),
                            rs.getString("ShowtimeId"),
                            rs.getString("MovieTitle"),
                            rs.getString("RoomName"),
                            startTs != null ? startTs.toLocalDateTime() : null,
                            rs.getString("SeatIds"),
                            rs.getBigDecimal("TotalAmount"),
                            PaymentMethod.fromDatabase(rs.getString("PaymentMethod")),
                            BookingStatus.valueOf(rs.getString("Status")),
                            DatabaseManager.getUtcInstant(rs, "CreatedAt")
                    ));
                }
            }
        }
        return result;
    }

    public ServerStatsSnapshot getServerStats(int onlineClients) throws SQLException {
        if (db == null) {
            return new ServerStatsSnapshot(onlineClients, 0L, BigDecimal.ZERO);
        }
        String sql = """
                SELECT COUNT(*) AS TotalTickets,
                       COALESCE(SUM(FinalPrice), 0) AS TotalRevenue
                FROM dbo.Tickets
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                return new ServerStatsSnapshot(
                        onlineClients,
                        rs.getLong("TotalTickets"),
                        rs.getBigDecimal("TotalRevenue")
                );
            }
        }
        return new ServerStatsSnapshot(onlineClients, 0L, BigDecimal.ZERO);
    }

    private String upsertUser(Connection conn, User customer) throws SQLException {
        if (customer.getId() != null && !customer.getId().isBlank()) {
            String byIdSql = "SELECT UserId FROM dbo.Users WHERE UserId = ?";
            try (PreparedStatement ps = conn.prepareStatement(byIdSql)) {
                ps.setString(1, customer.getId().trim());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return rs.getString("UserId");
                    }
                }
            }
        }

        String normalizedEmail = User.normalizeEmail(customer.getEmail());
        String findSql = "SELECT UserId, PasswordHash FROM dbo.Users WHERE LOWER(Email) = ?";
        try (PreparedStatement ps = conn.prepareStatement(findSql)) {
            ps.setString(1, normalizedEmail);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String existingId = rs.getString("UserId");
                    String passwordHash = rs.getString("PasswordHash");
                    // C-01: Tuyệt đối không ghi đè thông tin của tài khoản đã đăng ký mật khẩu
                    if (passwordHash == null || passwordHash.isBlank()) {
                        String updateSql = "UPDATE dbo.Users SET FullName = ?, Phone = ? WHERE UserId = ?";
                        try (PreparedStatement updatePs = conn.prepareStatement(updateSql)) {
                            updatePs.setString(1, customer.getFullName().trim());
                            updatePs.setString(2, customer.getPhone().trim());
                            updatePs.setString(3, existingId);
                            updatePs.executeUpdate();
                        }
                    }
                    return existingId;
                }
            }
        }

        String newUserId = "USR-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String insertSql = "INSERT INTO dbo.Users (UserId, FullName, Email, Phone) VALUES (?, ?, ?, ?)";
        try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
            ps.setString(1, newUserId);
            ps.setString(2, customer.getFullName().trim());
            ps.setString(3, normalizedEmail);
            ps.setString(4, customer.getPhone().trim());
            ps.executeUpdate();
        }
        return newUserId;
    }

    private ShowtimeMeta loadShowtimeMeta(Connection conn, String showtimeId) throws SQLException {
        String sql = """
                SELECT s.ShowtimeId, m.Title AS MovieTitle, r.RoomName, s.StartTime
                FROM dbo.Showtimes s
                JOIN dbo.Movies m ON s.MovieId = m.MovieId
                JOIN dbo.CinemaRooms r ON s.RoomId = r.RoomId
                WHERE s.ShowtimeId = ?
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, showtimeId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    Timestamp ts = rs.getTimestamp("StartTime");
                    return new ShowtimeMeta(
                            rs.getString("ShowtimeId"),
                            rs.getString("MovieTitle"),
                            rs.getString("RoomName"),
                            ts != null ? ts.toLocalDateTime() : null
                    );
                }
            }
        }
        throw new SQLException("Không tìm thấy thông tin suất chiếu: " + showtimeId);
    }

    private List<Ticket> insertTickets(Connection conn, String bookingId, ShowtimeMeta meta,
                                       List<Seat> seats, Instant now) throws SQLException {
        String insertSql = """
                INSERT INTO dbo.Tickets (TicketCode, BookingId, ShowtimeId, SeatId, FinalPrice, QrContent, IssuedAt)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """;
        List<Ticket> tickets = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
            for (Seat seat : seats) {
                String ticketCode = "TK-" + UUID.randomUUID().toString().substring(0, 10).toUpperCase();
                String qrContent = String.join("|", "CINEMA", ticketCode, bookingId, meta.showtimeId(), seat.getSeatId());

                ps.setString(1, ticketCode);
                ps.setString(2, bookingId);
                ps.setString(3, meta.showtimeId());
                ps.setString(4, seat.getSeatId());
                ps.setBigDecimal(5, seat.getPrice());
                ps.setString(6, qrContent);
                DatabaseManager.setUtcInstant(ps, 7, now);
                ps.executeUpdate();

                tickets.add(new Ticket(
                        ticketCode,
                        bookingId,
                        meta.showtimeId(),
                        meta.movieTitle(),
                        meta.roomName(),
                        meta.startTime(),
                        seat.getSeatId(),
                        seat.getType(),
                        seat.getPrice(),
                        qrContent,
                        now
                ));
            }
        }
        return tickets;
    }

    private record ShowtimeMeta(String showtimeId, String movieTitle, String roomName, LocalDateTime startTime) {
    }
}
