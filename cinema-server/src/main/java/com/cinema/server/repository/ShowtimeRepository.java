package com.cinema.server.repository;

import com.cinema.server.config.DatabaseManager;
import com.cinema.shared.model.Showtime;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Truy vấn thông tin suất chiếu kết hợp tên phim và tên phòng chiếu. */
public class ShowtimeRepository {

    private static final String BASE_SELECT = """
            SELECT s.ShowtimeId, s.MovieId, m.Title AS MovieTitle,
                   s.RoomId, r.RoomName, s.StartTime, s.BasePrice
            FROM dbo.Showtimes s
            JOIN dbo.Movies m ON s.MovieId = m.MovieId
            JOIN dbo.CinemaRooms r ON s.RoomId = r.RoomId
            """;

    private final DatabaseManager db;

    public ShowtimeRepository(DatabaseManager db) {
        this.db = db;
    }

    public List<Showtime> findAll() throws SQLException {
        String sql = BASE_SELECT + " ORDER BY s.StartTime ASC";
        List<Showtime> list = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                list.add(mapRow(rs));
            }
        }
        return list;
    }

    public List<Showtime> findByMovieId(String movieId) throws SQLException {
        String sql = BASE_SELECT + " WHERE s.MovieId = ? AND s.StartTime > ? ORDER BY s.StartTime ASC";
        List<Showtime> list = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, movieId);
            ps.setTimestamp(2, Timestamp.valueOf(LocalDateTime.now()));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(mapRow(rs));
                }
            }
        }
        return list;
    }

    public Optional<Showtime> findById(String showtimeId) throws SQLException {
        String sql = BASE_SELECT + " WHERE s.ShowtimeId = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, showtimeId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(mapRow(rs));
                }
            }
        }
        return Optional.empty();
    }

    /** Kiểm tra suất chiếu có tồn tại trước khi tạo khóa showtimeLock (TB-01). */
    public boolean existsById(String showtimeId) throws SQLException {
        if (db == null) {
            return true;
        }
        String sql = "SELECT 1 FROM dbo.Showtimes WHERE ShowtimeId = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, showtimeId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    public boolean hasStarted(String showtimeId) throws SQLException {
        if (db == null) {
            return false;
        }
        String sql = "SELECT StartTime FROM dbo.Showtimes WHERE ShowtimeId = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, showtimeId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return false;
                }
                Timestamp startTs = rs.getTimestamp("StartTime");
                return startTs != null && !startTs.toLocalDateTime().isAfter(LocalDateTime.now());
            }
        }
    }

    private Showtime mapRow(ResultSet rs) throws SQLException {
        Timestamp startTs = rs.getTimestamp("StartTime");
        return new Showtime(
                rs.getString("ShowtimeId"),
                rs.getString("MovieId"),
                rs.getString("MovieTitle"),
                rs.getString("RoomId"),
                rs.getString("RoomName"),
                startTs != null ? startTs.toLocalDateTime() : null,
                rs.getBigDecimal("BasePrice")
        );
    }
}
