package com.cinema.server.repository;

import com.cinema.server.config.DatabaseManager;
import com.cinema.shared.model.User;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

/** Truy vấn và lưu trữ tài khoản khách hàng trong bảng dbo.Users. */
public class UserRepository {

    public record UserRecord(User user, String passwordHash) {
    }

    private final DatabaseManager db;

    public UserRepository(DatabaseManager db) {
        this.db = db;
    }

    public Optional<UserRecord> findByEmail(String email) throws SQLException {
        String sql = """
                SELECT UserId, FullName, Email, Phone, PasswordHash, Role
                FROM dbo.Users
                WHERE LOWER(Email) = LOWER(?)
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, User.normalizeEmail(email));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    User user = new User(
                            rs.getString("UserId"),
                            rs.getString("FullName"),
                            rs.getString("Email"),
                            rs.getString("Phone"),
                            rs.getString("Role")
                    );
                    return Optional.of(new UserRecord(user, rs.getString("PasswordHash")));
                }
            }
        }
        return Optional.empty();
    }

    public User createUser(String fullName, String email, String phone, String passwordHash, String role)
            throws SQLException {
        String userId = "USR-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String normalizedRole = (role == null || role.isBlank()) ? "CUSTOMER" : role;
        String normalizedEmail = User.normalizeEmail(email);
        String sql = """
                INSERT INTO dbo.Users (UserId, FullName, Email, Phone, PasswordHash, Role)
                VALUES (?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, userId);
            ps.setString(2, fullName.trim());
            ps.setString(3, normalizedEmail);
            ps.setString(4, phone.trim());
            ps.setString(5, passwordHash);
            ps.setString(6, normalizedRole);
            ps.executeUpdate();
        }
        return new User(userId, fullName.trim(), normalizedEmail, phone.trim(), normalizedRole);
    }

    public User activateGuestAccount(String userId, String fullName, String phone, String passwordHash)
            throws SQLException {
        String sql = """
                UPDATE dbo.Users
                SET FullName = ?, Phone = ?, PasswordHash = ?
                WHERE UserId = ?
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, fullName.trim());
            ps.setString(2, phone.trim());
            ps.setString(3, passwordHash);
            ps.setString(4, userId);
            ps.executeUpdate();
        }
        return findById(userId).orElseThrow();
    }

    public boolean updatePasswordHash(String userId, String passwordHash) throws SQLException {
        String sql = "UPDATE dbo.Users SET PasswordHash = ? WHERE UserId = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, passwordHash);
            ps.setString(2, userId);
            return ps.executeUpdate() == 1;
        }
    }

    public Optional<User> findById(String userId) throws SQLException {
        String sql = "SELECT UserId, FullName, Email, Phone, Role FROM dbo.Users WHERE UserId = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(new User(
                            rs.getString("UserId"),
                            rs.getString("FullName"),
                            rs.getString("Email"),
                            rs.getString("Phone"),
                            rs.getString("Role")
                    ));
                }
            }
        }
        return Optional.empty();
    }
}
