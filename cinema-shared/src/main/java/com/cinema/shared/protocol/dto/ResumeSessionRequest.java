package com.cinema.shared.protocol.dto;

import java.io.Serial;
import java.io.Serializable;

/**
 * Yêu cầu khôi phục phiên làm việc sau khi Client tự động kết nối lại TCP/TLS (mục 2.3).
 */
public class ResumeSessionRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private String sessionToken;
    private String lastShowtimeId;

    public ResumeSessionRequest() {
    }

    public ResumeSessionRequest(String sessionToken, String lastShowtimeId) {
        this.sessionToken = sessionToken;
        this.lastShowtimeId = lastShowtimeId;
    }

    public String getSessionToken() {
        return sessionToken;
    }

    public void setSessionToken(String sessionToken) {
        this.sessionToken = sessionToken;
    }

    public String getLastShowtimeId() {
        return lastShowtimeId;
    }

    public void setLastShowtimeId(String lastShowtimeId) {
        this.lastShowtimeId = lastShowtimeId;
    }
}
