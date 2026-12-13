package com.cinema.shared.protocol.dto;

import java.io.Serial;
import java.io.Serializable;

/**
 * Yêu cầu đăng ký tài khoản mới.
 */
public class RegisterRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private String fullName;
    private String email;
    private String phone;
    private String password;

    public RegisterRequest() {
    }

    public RegisterRequest(String fullName, String email, String phone, String password) {
        this.fullName = fullName;
        this.email = email;
        this.phone = phone;
        this.password = password;
    }

    public String getFullName() {
        return fullName;
    }

    public void setFullName(String fullName) {
        this.fullName = fullName;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getPhone() {
        return phone;
    }

    public void setPhone(String phone) {
        this.phone = phone;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }
}
