package com.cinema.shared.protocol.dto;

import com.cinema.shared.model.User;

import java.io.Serial;
import java.io.Serializable;

/**
 * Kết quả khôi phục phiên làm việc từ Server trả về khi Client gửi {@link ResumeSessionRequest} hợp lệ.
 */
public class ResumeSessionResponse implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private String clientId;
    private String sessionToken;
    private User user;
    private String viewingShowtimeId;

    public ResumeSessionResponse() {
    }

    public ResumeSessionResponse(String clientId, String sessionToken, User user, String viewingShowtimeId) {
        this.clientId = clientId;
        this.sessionToken = sessionToken;
        this.user = user;
        this.viewingShowtimeId = viewingShowtimeId;
    }

    public String getClientId() {
        return clientId;
    }

    public void setClientId(String clientId) {
        this.clientId = clientId;
    }

    public String getSessionToken() {
        return sessionToken;
    }

    public void setSessionToken(String sessionToken) {
        this.sessionToken = sessionToken;
    }

    public User getUser() {
        return user;
    }

    public void setUser(User user) {
        this.user = user;
    }

    public String getViewingShowtimeId() {
        return viewingShowtimeId;
    }

    public void setViewingShowtimeId(String viewingShowtimeId) {
        this.viewingShowtimeId = viewingShowtimeId;
    }
}
