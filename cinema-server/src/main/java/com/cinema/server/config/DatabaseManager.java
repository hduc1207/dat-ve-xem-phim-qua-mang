package com.cinema.server.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.Calendar;
import java.util.TimeZone;

/**
 * Quản lý Connection Pool (HikariCP) tới SQL Server và các hàm tiện ích JDBC
 * dùng chung.
 */
public class DatabaseManager implements AutoCloseable {

    private static final TimeZone UTC_TZ = TimeZone.getTimeZone("UTC");

    private final HikariDataSource dataSource;

    public DatabaseManager(AppConfig config) {
        HikariConfig hikariConfig = new HikariConfig();
        hikariConfig.setPoolName("CinemaBookingDB");
        hikariConfig.setDriverClassName("com.microsoft.sqlserver.jdbc.SQLServerDriver");
        hikariConfig.setJdbcUrl(config.getDbJdbcUrl());
        hikariConfig.setUsername(config.getDbUsername());
        hikariConfig.setPassword(config.getDbPassword());

        hikariConfig.setMaximumPoolSize(config.getDbPoolMaxSize());
        hikariConfig.setMinimumIdle(Math.min(2, config.getDbPoolMaxSize()));
        hikariConfig.setConnectionTimeout(10_000);
        hikariConfig.setIdleTimeout(300_000);
        hikariConfig.setMaxLifetime(1_800_000);
        hikariConfig.setConnectionTestQuery("SELECT 1");

        this.dataSource = new HikariDataSource(hikariConfig);
    }

    /**
     * Lấy một kết nối từ HikariCP pool. Caller phải đóng bằng try-with-resources.
     */
    public Connection getConnection() throws SQLException {
        return dataSource.getConnection();
    }

    /**
     * Kiểm tra kết nối SQL Server có hoạt động hay không.
     */
    public boolean isHealthy() {
        try (Connection conn = getConnection();
                PreparedStatement ps = conn.prepareStatement("SELECT 1");
                ResultSet rs = ps.executeQuery()) {
            return rs.next();
        } catch (SQLException e) {
            return false;
        }
    }

    /**
     * Ghi giá trị Instant theo chuẩn UTC vào cột DATETIME2 để tránh lệch múi giờ hệ
     * điều hành.
     */
    public static void setUtcInstant(PreparedStatement ps, int index, Instant instant) throws SQLException {
        if (instant == null) {
            ps.setNull(index, Types.TIMESTAMP);
            return;
        }
        ps.setTimestamp(index, Timestamp.from(instant), Calendar.getInstance(UTC_TZ));
    }

    /**
     * Đọc cột DATETIME2 lưu theo UTC thành đối tượng Instant.
     */
    public static Instant getUtcInstant(ResultSet rs, String columnName) throws SQLException {
        Timestamp ts = rs.getTimestamp(columnName, Calendar.getInstance(UTC_TZ));
        return ts != null ? ts.toInstant() : null;
    }

    /**
     * Rollback an toàn trong khối catch khi giao dịch thất bại.
     */
    public static void rollbackQuietly(Connection conn) {
        if (conn == null) {
            return;
        }
        try {
            if (!conn.getAutoCommit()) {
                conn.rollback();
            }
        } catch (SQLException ignored) {
        }
    }

    @Override
    public void close() {
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }
    }
}
