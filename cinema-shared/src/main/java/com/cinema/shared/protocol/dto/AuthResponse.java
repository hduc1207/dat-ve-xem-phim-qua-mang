package com.cinema.shared.protocol.dto;

import com.cinema.shared.model.User;

import java.io.Serial;
import java.io.Serializable;

/**
 * Phản hồi khi đăng nhập hoặc đăng ký thành công.
 */
public class AuthResponse implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private User user;
    private String sessionClientId;
    private String sessionToken;

    public AuthResponse() {
    }

    public AuthResponse(User user, String sessionClientId) {
        this(user, sessionClientId, null);
    }

    public AuthResponse(User user, String sessionClientId, String sessionToken) {
        this.user = user;
        this.sessionClientId = sessionClientId;
        this.sessionToken = sessionToken;
    }

    public User getUser() {
        return user;
    }

    public void setUser(User user) {
        this.user = user;
    }

    public String getSessionClientId() {
        return sessionClientId;
    }

    public void setSessionClientId(String sessionClientId) {
        this.sessionClientId = sessionClientId;
    }

    public String getSessionToken() {
        return sessionToken;
    }

    public void setSessionToken(String sessionToken) {
        this.sessionToken = sessionToken;
    }
}
