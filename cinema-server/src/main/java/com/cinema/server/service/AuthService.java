package com.cinema.server.service;

import com.cinema.server.repository.UserRepository;
import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.exception.AuthException;
import com.cinema.shared.exception.CinemaException;
import com.cinema.shared.exception.InvalidBookingException;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.dto.LoginRequest;
import com.cinema.shared.protocol.dto.RegisterRequest;
import com.cinema.shared.protocol.dto.ResetPasswordRequest;

import java.sql.SQLException;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Xử lý nghiệp vụ đăng ký và đăng nhập tài khoản khách hàng, kèm giới hạn số lần đăng nhập sai theo email và IP (TB-06). */
public class AuthService {

    private static final int DEFAULT_MAX_FAILED_ATTEMPTS = 5;
    private static final long DEFAULT_LOCKOUT_SECONDS = 300L;

    private static final class AttemptState {
        int failedCount;
        Instant windowStart;
        Instant lockedUntil;
    }

    private final UserRepository userRepository;
    private final PasswordHasher passwordHasher;
    private final int maxFailedAttempts;
    private final long lockoutSeconds;
    private final ConcurrentHashMap<String, AttemptState> loginAttempts = new ConcurrentHashMap<>();
    private volatile PasswordResetService passwordResetService;

    public AuthService(UserRepository userRepository, PasswordHasher passwordHasher) {
        this(userRepository, passwordHasher, DEFAULT_MAX_FAILED_ATTEMPTS, DEFAULT_LOCKOUT_SECONDS);
    }

    public AuthService(UserRepository userRepository,
                       PasswordHasher passwordHasher,
                       int maxFailedAttempts,
                       long lockoutSeconds) {
        this.userRepository = userRepository;
        this.passwordHasher = passwordHasher;
        this.maxFailedAttempts = Math.max(1, maxFailedAttempts);
        this.lockoutSeconds = Math.max(1L, lockoutSeconds);
    }

    public User register(RegisterRequest req) throws CinemaException {
        if (req == null || isBlank(req.getFullName()) || isBlank(req.getEmail())
                || isBlank(req.getPhone()) || isBlank(req.getPassword())) {
            throw new InvalidBookingException("Vui lòng nhập đầy đủ họ tên, email, số điện thoại và mật khẩu");
        }
        String email = User.normalizeEmail(req.getEmail());
        if (!email.contains("@")) {
            throw new InvalidBookingException("Địa chỉ email không hợp lệ");
        }
        if (req.getPassword().length() < 6) {
            throw new InvalidBookingException("Mật khẩu phải có ít nhất 6 ký tự");
        }

        try {
            Optional<UserRepository.UserRecord> existing = userRepository.findByEmail(email);
            if (existing.isPresent()) {
                // TB-06: Không tự động gán đè lên email khách vãng lai chưa xác minh email
                throw new AuthException(ErrorCode.EMAIL_ALREADY_EXISTS,
                        "Email '" + email + "' đã được sử dụng trong hệ thống");
            }

            String hashed = passwordHasher.hash(req.getPassword());
            return userRepository.createUser(req.getFullName(), email, req.getPhone(), hashed, "CUSTOMER");
        } catch (SQLException e) {
            throw new CinemaException(ErrorCode.SERVER_ERROR, "Lỗi CSDL khi đăng ký tài khoản", e);
        }
    }

    public User login(LoginRequest req) throws CinemaException {
        return login(req, "unknown");
    }

    public User login(LoginRequest req, String clientIp) throws CinemaException {
        if (req == null || isBlank(req.getEmail()) || isBlank(req.getPassword())) {
            throw new InvalidBookingException("Email và mật khẩu không được để trống");
        }
        String email = User.normalizeEmail(req.getEmail());
        String ipKey = "ip:" + (isBlank(clientIp) ? "unknown" : clientIp.trim());
        String emailKey = "email:" + email;

        Instant now = Instant.now();
        ensureNotLocked(emailKey, now);
        if (!"ip:unknown".equals(ipKey)) {
            ensureNotLocked(ipKey, now);
        }

        try {
            Optional<UserRepository.UserRecord> found = userRepository.findByEmail(email);
            if (found.isEmpty() || found.get().passwordHash() == null
                    || !passwordHasher.verify(req.getPassword(), found.get().passwordHash())) {
                recordFailure(emailKey, now);
                if (!"ip:unknown".equals(ipKey)) {
                    recordFailure(ipKey, now);
                }
                throw new AuthException(ErrorCode.AUTH_FAILED, "Email hoặc mật khẩu không chính xác");
            }

            loginAttempts.remove(emailKey);
            if (!"ip:unknown".equals(ipKey)) {
                loginAttempts.remove(ipKey);
            }
            return found.get().user();
        } catch (SQLException e) {
            throw new CinemaException(ErrorCode.SERVER_ERROR, "Lỗi CSDL khi đăng nhập", e);
        }
    }

    public void setPasswordResetService(PasswordResetService passwordResetService) {
        this.passwordResetService = passwordResetService;
    }

    public String requestPasswordReset(String email, String clientIp) throws CinemaException {
        return requireResetService().requestOtp(email, clientIp);
    }

    public void resetPassword(ResetPasswordRequest req) throws CinemaException {
        String email = requireResetService().resetPassword(req);
        loginAttempts.remove("email:" + email);
    }

    private PasswordResetService requireResetService() throws CinemaException {
        PasswordResetService service = passwordResetService;
        if (service == null) {
            throw new CinemaException(ErrorCode.SERVER_ERROR, "Server chưa bật chức năng quên mật khẩu");
        }
        return service;
    }

    private void ensureNotLocked(String key, Instant now) throws AuthException {
        AttemptState state = loginAttempts.get(key);
        if (state == null) {
            return;
        }
        synchronized (state) {
            if (state.lockedUntil != null && state.lockedUntil.isAfter(now)) {
                throw new AuthException(ErrorCode.AUTH_FAILED,
                        "Tài khoản hoặc địa chỉ tạm thời bị khóa do nhập sai quá nhiều lần. Vui lòng thử lại sau.");
            }
            if (state.lockedUntil != null && !state.lockedUntil.isAfter(now)) {
                state.failedCount = 0;
                state.lockedUntil = null;
                state.windowStart = now;
            }
        }
    }

    private void recordFailure(String key, Instant now) {
        AttemptState state = loginAttempts.computeIfAbsent(key, k -> {
            AttemptState s = new AttemptState();
            s.windowStart = now;
            return s;
        });
        synchronized (state) {
            if (state.windowStart == null || now.isAfter(state.windowStart.plusSeconds(lockoutSeconds))) {
                state.failedCount = 0;
                state.windowStart = now;
            }
            state.failedCount++;
            if (state.failedCount >= maxFailedAttempts) {
                state.lockedUntil = now.plusSeconds(lockoutSeconds);
            }
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
