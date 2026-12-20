package com.cinema.server.service;

import com.cinema.server.repository.UserRepository;
import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.exception.AuthException;
import com.cinema.shared.exception.CinemaException;
import com.cinema.shared.exception.InvalidBookingException;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.dto.ResetPasswordRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

public class PasswordResetService {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetService.class);

    public static final long DEFAULT_OTP_TTL_SECONDS = 300L;
    public static final int MAX_WRONG_ATTEMPTS = 5;
    public static final long RESEND_COOLDOWN_SECONDS = 60L;
    public static final int MAX_REQUESTS_PER_IP = 10;
    public static final long IP_WINDOW_SECONDS = 3600L;
    public static final int MIN_PASSWORD_LENGTH = 6;

    public static final String GENERIC_SENT_MESSAGE =
            "Nếu email này đã đăng ký, mã OTP gồm 6 chữ số vừa được gửi tới hộp thư. Mã có hiệu lực 5 phút.";

    private static final String WRONG_OR_EXPIRED = "Mã OTP không đúng hoặc đã hết hạn";

    public interface OtpSender {
        boolean isConfigured();

        void sendOtp(User user, String otp, long ttlMinutes) throws Exception;
    }

    private static final class OtpState {
        final String userId;
        final byte[] otpHash;
        final Instant expiresAt;
        int wrongAttempts;

        OtpState(String userId, byte[] otpHash, Instant expiresAt) {
            this.userId = userId;
            this.otpHash = otpHash;
            this.expiresAt = expiresAt;
        }
    }

    private static final class IpWindow {
        Instant windowStart;
        int count;
    }

    private final UserRepository userRepository;
    private final PasswordHasher passwordHasher;
    private final OtpSender sender;
    private final Executor sendExecutor;
    private final Clock clock;
    private final long otpTtlSeconds;
    private final SecureRandom random = new SecureRandom();

    private final ConcurrentHashMap<String, OtpState> otps = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Instant> lastRequestByEmail = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, IpWindow> requestsByIp = new ConcurrentHashMap<>();

    public PasswordResetService(UserRepository userRepository, PasswordHasher passwordHasher, OtpSender sender) {
        this(userRepository, passwordHasher, sender,
                command -> Thread.ofVirtual().name("otp-mail-sender").start(command),
                Clock.systemUTC(), DEFAULT_OTP_TTL_SECONDS);
    }

    public PasswordResetService(UserRepository userRepository,
                                PasswordHasher passwordHasher,
                                OtpSender sender,
                                Executor sendExecutor,
                                Clock clock,
                                long otpTtlSeconds) {
        this.userRepository = userRepository;
        this.passwordHasher = passwordHasher;
        this.sender = sender;
        this.sendExecutor = sendExecutor;
        this.clock = clock;
        this.otpTtlSeconds = Math.max(30L, otpTtlSeconds);
    }

    public String requestOtp(String rawEmail, String clientIp) throws CinemaException {
        if (rawEmail == null || rawEmail.isBlank()) {
            throw new InvalidBookingException("Vui lòng nhập email đã đăng ký");
        }
        String email = User.normalizeEmail(rawEmail);
        if (!looksLikeEmail(email)) {
            throw new InvalidBookingException("Địa chỉ email không hợp lệ");
        }
        if (sender == null || !sender.isConfigured()) {
            throw new CinemaException(ErrorCode.SERVER_ERROR,
                    "Server chưa cấu hình gửi email (SMTP) nên chưa dùng được chức năng quên mật khẩu."
                            + " Vui lòng liên hệ quản trị viên.");
        }

        Instant now = clock.instant();
        purgeExpired(now);
        checkIpLimit(clientIp, now);

        Instant last = lastRequestByEmail.get(email);
        if (last != null && last.plusSeconds(RESEND_COOLDOWN_SECONDS).isAfter(now)) {
            long wait = RESEND_COOLDOWN_SECONDS - (now.getEpochSecond() - last.getEpochSecond());
            throw new InvalidBookingException("Vui lòng chờ " + Math.max(1, wait) + " giây rồi mới xin mã mới");
        }
        lastRequestByEmail.put(email, now);

        Optional<UserRepository.UserRecord> found;
        try {
            found = userRepository.findByEmail(email);
        } catch (SQLException e) {
            throw new CinemaException(ErrorCode.SERVER_ERROR, "Lỗi CSDL khi xử lý quên mật khẩu", e);
        }
        if (found.isEmpty() || found.get().passwordHash() == null) {
            log.info("Yêu cầu quên mật khẩu cho email chưa đăng ký (không gửi mail)");
            return GENERIC_SENT_MESSAGE;
        }

        User user = found.get().user();
        String otp = String.format("%06d", random.nextInt(1_000_000));
        otps.put(email, new OtpState(user.getId(), sha256(otp), now.plusSeconds(otpTtlSeconds)));

        long ttlMinutes = Math.max(1, otpTtlSeconds / 60);
        sendExecutor.execute(() -> {
            try {
                sender.sendOtp(user, otp, ttlMinutes);
            } catch (Exception e) {
                log.error("Gửi mã OTP đặt lại mật khẩu thất bại: {}", e.getMessage());
            }
        });
        return GENERIC_SENT_MESSAGE;
    }

    public String resetPassword(ResetPasswordRequest req) throws CinemaException {
        if (req == null || isBlank(req.getEmail()) || isBlank(req.getOtp()) || isBlank(req.getNewPassword())) {
            throw new InvalidBookingException("Vui lòng nhập email, mã OTP và mật khẩu mới");
        }
        if (req.getNewPassword().length() < MIN_PASSWORD_LENGTH) {
            throw new InvalidBookingException("Mật khẩu mới phải có ít nhất " + MIN_PASSWORD_LENGTH + " ký tự");
        }
        String email = User.normalizeEmail(req.getEmail());
        String otp = req.getOtp().trim();
        Instant now = clock.instant();

        OtpState state = otps.get(email);
        if (state == null) {
            throw new AuthException(ErrorCode.AUTH_FAILED, WRONG_OR_EXPIRED);
        }
        synchronized (state) {
            if (otps.get(email) != state || !state.expiresAt.isAfter(now)) {
                otps.remove(email, state);
                throw new AuthException(ErrorCode.AUTH_FAILED, WRONG_OR_EXPIRED);
            }
            if (!MessageDigest.isEqual(state.otpHash, sha256(otp))) {
                state.wrongAttempts++;
                int left = MAX_WRONG_ATTEMPTS - state.wrongAttempts;
                if (left <= 0) {
                    otps.remove(email, state);
                    throw new AuthException(ErrorCode.AUTH_FAILED,
                            "Nhập sai mã OTP quá " + MAX_WRONG_ATTEMPTS + " lần. Mã đã bị hủy, vui lòng xin mã mới.");
                }
                throw new AuthException(ErrorCode.AUTH_FAILED,
                        "Mã OTP không đúng. Bạn còn " + left + " lần thử.");
            }
            otps.remove(email, state);
        }

        try {
            userRepository.updatePasswordHash(state.userId, passwordHasher.hash(req.getNewPassword()));
        } catch (SQLException e) {
            throw new CinemaException(ErrorCode.SERVER_ERROR, "Lỗi CSDL khi lưu mật khẩu mới", e);
        }
        lastRequestByEmail.remove(email);
        log.info("Tài khoản {} đã đặt lại mật khẩu bằng OTP", state.userId);
        return email;
    }

    private void checkIpLimit(String clientIp, Instant now) throws InvalidBookingException {
        String ip = isBlank(clientIp) ? "unknown" : clientIp.trim();
        IpWindow w = requestsByIp.computeIfAbsent(ip, k -> new IpWindow());
        synchronized (w) {
            if (w.windowStart == null || now.isAfter(w.windowStart.plusSeconds(IP_WINDOW_SECONDS))) {
                w.windowStart = now;
                w.count = 0;
            }
            if (w.count >= MAX_REQUESTS_PER_IP) {
                throw new InvalidBookingException(
                        "Máy của bạn đã xin mã quá nhiều lần. Vui lòng thử lại sau ít phút.");
            }
            w.count++;
        }
    }

    private void purgeExpired(Instant now) {
        otps.entrySet().removeIf(e -> !e.getValue().expiresAt.isAfter(now));
        lastRequestByEmail.entrySet().removeIf(e -> e.getValue().plusSeconds(RESEND_COOLDOWN_SECONDS).isBefore(now));
        requestsByIp.entrySet().removeIf(e -> {
            Instant start = e.getValue().windowStart;
            return start == null || start.plusSeconds(IP_WINDOW_SECONDS).isBefore(now);
        });
    }

    private static boolean looksLikeEmail(String email) {
        int at = email.indexOf('@');
        return at > 0 && at == email.lastIndexOf('@') && email.indexOf('.', at) > at + 1
                && !email.endsWith(".") && email.length() <= 254;
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
