package com.cinema.server.repository;

import com.cinema.server.config.DatabaseManager;
import com.cinema.shared.model.Movie;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Truy vấn dữ liệu phim từ bảng dbo.Movies.
 */
public class MovieRepository {

    private final DatabaseManager db;

    public MovieRepository(DatabaseManager db) {
        this.db = db;
    }

    public List<Movie> findAll() throws SQLException {
        String sql = """
                SELECT MovieId, Title, Genre, DurationMinutes, AgeRating, PosterUrl, Description
                FROM dbo.Movies
                ORDER BY MovieId
                """;
        List<Movie> movies = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                movies.add(mapRow(rs));
            }
        }
        return movies;
    }

    public Optional<Movie> findById(String movieId) throws SQLException {
        String sql = """
                SELECT MovieId, Title, Genre, DurationMinutes, AgeRating, PosterUrl, Description
                FROM dbo.Movies
                WHERE MovieId = ?
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, movieId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(mapRow(rs));
                }
            }
        }
        return Optional.empty();
    }

    private Movie mapRow(ResultSet rs) throws SQLException {
        return new Movie(
                rs.getString("MovieId"),
                rs.getString("Title"),
                rs.getString("Genre"),
                rs.getInt("DurationMinutes"),
                rs.getString("AgeRating"),
                rs.getString("PosterUrl"),
                rs.getString("Description")
        );
    }
}
