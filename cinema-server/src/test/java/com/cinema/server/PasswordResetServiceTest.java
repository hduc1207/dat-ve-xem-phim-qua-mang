package com.cinema.server;

import com.cinema.server.repository.UserRepository;
import com.cinema.server.service.AuthService;
import com.cinema.server.service.PasswordHasher;
import com.cinema.server.service.PasswordResetService;
import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.exception.CinemaException;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.dto.LoginRequest;
import com.cinema.shared.protocol.dto.ResetPasswordRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PasswordResetServiceTest {

    private static final String EMAIL = "khach@example.com";

    private final PasswordHasher hasher = new PasswordHasher();
    private MemoryUserRepo users;
    private CapturingSender sender;
    private MutableClock clock;
    private PasswordResetService reset;
    private AuthService auth;

    @BeforeEach
    void setUp() {
        users = new MemoryUserRepo();
        users.add(new User("USR-1", "Khach Hang", EMAIL, "0900000000", "CUSTOMER"), hasher.hash("old-pass1"));
        sender = new CapturingSender();
        clock = new MutableClock(Instant.parse("2026-12-20T10:00:00Z"));
        reset = new PasswordResetService(users, hasher, sender, Runnable::run, clock, 300);
        auth = new AuthService(users, hasher);
        auth.setPasswordResetService(reset);
    }

    @Test
    void correctOtpShouldChangePasswordOnlyOnce() throws Exception {
        assertEquals(PasswordResetService.GENERIC_SENT_MESSAGE, auth.requestPasswordReset(EMAIL, "10.0.0.1"));
        assertEquals(1, sender.otps.size());
        String otp = sender.otps.get(0);
        assertTrue(otp.matches("\\d{6}"), otp);

        auth.resetPassword(new ResetPasswordRequest(EMAIL, otp, "new-pass1"));

        assertThrows(CinemaException.class, () -> auth.login(new LoginRequest(EMAIL, "old-pass1")));
        assertEquals("USR-1", auth.login(new LoginRequest(EMAIL, "new-pass1")).getId());

        CinemaException reuse = assertThrows(CinemaException.class,
                () -> auth.resetPassword(new ResetPasswordRequest(EMAIL, otp, "another-pass")));
        assertEquals(ErrorCode.AUTH_FAILED, reuse.getErrorCode());
    }

    @Test
    void unknownEmailGetsSameAnswerButNoMail() throws Exception {
        assertEquals(PasswordResetService.GENERIC_SENT_MESSAGE, reset.requestOtp("nobody@example.com", "10.0.0.1"));
        assertTrue(sender.otps.isEmpty());
    }

    @Test
    void fiveWrongAttemptsShouldCancelTheOtp() throws Exception {
        reset.requestOtp(EMAIL, "10.0.0.1");
        String otp = sender.otps.get(0);
        String wrong = otp.equals("000000") ? "111111" : "000000";

        for (int i = 1; i <= PasswordResetService.MAX_WRONG_ATTEMPTS; i++) {
            CinemaException e = assertThrows(CinemaException.class,
                    () -> reset.resetPassword(new ResetPasswordRequest(EMAIL, wrong, "new-pass1")));
            assertEquals(ErrorCode.AUTH_FAILED, e.getErrorCode());
        }
        assertThrows(CinemaException.class,
                () -> reset.resetPassword(new ResetPasswordRequest(EMAIL, otp, "new-pass1")));
        assertTrue(hasher.verify("old-pass1", users.hashOf(EMAIL)), "Mật khẩu cũ phải giữ nguyên");
    }

    @Test
    void otpShouldExpireAfterTtl() throws Exception {
        reset.requestOtp(EMAIL, "10.0.0.1");
        String otp = sender.otps.get(0);
        clock.advance(Duration.ofSeconds(301));
        assertThrows(CinemaException.class,
                () -> reset.resetPassword(new ResetPasswordRequest(EMAIL, otp, "new-pass1")));
    }

    @Test
    void resendShouldWait60SecondsAndOnlyLatestOtpWorks() throws Exception {
        reset.requestOtp(EMAIL, "10.0.0.1");
        assertThrows(CinemaException.class, () -> reset.requestOtp(EMAIL, "10.0.0.1"));
        assertEquals(1, sender.otps.size());

        clock.advance(Duration.ofSeconds(61));
        reset.requestOtp(EMAIL, "10.0.0.1");
        assertEquals(2, sender.otps.size());
        String first = sender.otps.get(0);
        String latest = sender.otps.get(1);
        if (!first.equals(latest)) {
            assertThrows(CinemaException.class,
                    () -> reset.resetPassword(new ResetPasswordRequest(EMAIL, first, "new-pass1")));
        }
        reset.resetPassword(new ResetPasswordRequest(EMAIL, latest, "new-pass1"));
        assertTrue(hasher.verify("new-pass1", users.hashOf(EMAIL)));
    }

    @Test
    void oneIpCannotRequestTooManyOtps() throws Exception {
        for (int i = 0; i < PasswordResetService.MAX_REQUESTS_PER_IP; i++) {
            reset.requestOtp("user" + i + "@example.com", "10.0.0.9");
        }
        assertThrows(CinemaException.class, () -> reset.requestOtp("other@example.com", "10.0.0.9"));
        reset.requestOtp(EMAIL, "10.0.0.10");
        assertEquals(1, sender.otps.size());
    }

    @Test
    void shortPasswordAndMissingSmtpShouldBeRejected() throws Exception {
        reset.requestOtp(EMAIL, "10.0.0.1");
        String otp = sender.otps.get(0);
        assertThrows(CinemaException.class,
                () -> reset.resetPassword(new ResetPasswordRequest(EMAIL, otp, "123")));

        sender.configured = false;
        CinemaException e = assertThrows(CinemaException.class, () -> reset.requestOtp("x@example.com", "10.0.0.2"));
        assertEquals(ErrorCode.SERVER_ERROR, e.getErrorCode());
    }

    private static final class CapturingSender implements PasswordResetService.OtpSender {
        final List<String> otps = new ArrayList<>();
        volatile boolean configured = true;

        @Override
        public boolean isConfigured() {
            return configured;
        }

        @Override
        public void sendOtp(User user, String otp, long ttlMinutes) {
            otps.add(otp);
        }
    }

    private static final class MemoryUserRepo extends UserRepository {
        private final Map<String, UserRecord> byEmail = new ConcurrentHashMap<>();

        MemoryUserRepo() {
            super(null);
        }

        void add(User user, String hash) {
            byEmail.put(user.getEmail(), new UserRecord(user, hash));
        }

        String hashOf(String email) {
            return byEmail.get(email).passwordHash();
        }

        @Override
        public Optional<UserRecord> findByEmail(String email) {
            return Optional.ofNullable(byEmail.get(email.trim().toLowerCase()));
        }

        @Override
        public boolean updatePasswordHash(String userId, String passwordHash) {
            for (Map.Entry<String, UserRecord> e : byEmail.entrySet()) {
                if (e.getValue().user().getId().equals(userId)) {
                    e.setValue(new UserRecord(e.getValue().user(), passwordHash));
                    return true;
                }
            }
            return false;
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
