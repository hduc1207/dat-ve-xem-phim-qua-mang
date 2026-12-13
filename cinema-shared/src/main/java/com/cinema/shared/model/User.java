package com.cinema.shared.model;

import java.io.Serial;
import java.io.Serializable;
import java.util.Locale;
import java.util.Objects;

/**
 * Thông tin khách hàng đặt vé.
 */
public class User implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private String id;
    private String fullName;
    private String email;
    private String phone;
    private String role;

    public User() {
    }

    public User(String id, String fullName, String email, String phone) {
        this(id, fullName, email, phone, "CUSTOMER");
    }

    public User(String id, String fullName, String email, String phone, String role) {
        this.id = id;
        this.fullName = fullName;
        this.email = normalizeEmail(email);
        this.phone = phone;
        this.role = role != null ? role : "CUSTOMER";
    }

    /**
     * Chuẩn hóa địa chỉ email thống nhất (trim + chữ thường) cho toàn bộ hệ thống (T-01).
     */
    public static String normalizeEmail(String email) {
        return email == null ? null : email.trim().toLowerCase(Locale.ROOT);
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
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
        this.email = normalizeEmail(email);
    }

    public String getPhone() {
        return phone;
    }

    public void setPhone(String phone) {
        this.phone = phone;
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof User user)) return false;
        return Objects.equals(id, user.id);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id);
    }

    @Override
    public String toString() {
        return "User{id='" + id + "', fullName='" + fullName + "', email='" + email + "', phone='" + phone + "'}";
    }
}
