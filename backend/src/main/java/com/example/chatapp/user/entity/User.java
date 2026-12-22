package com.example.chatapp.user.entity;

import java.time.LocalDateTime;

import org.hibernate.annotations.Generated;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "users")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(
            name = "phone_number",
            nullable = false,
            length = 16,
            updatable = false
    )
    private String phoneNumber;

    @Column(
            name = "email",
            nullable = false,
            length = 254,
            updatable = false
    )
    private String email;

    @Column(name = "password_hash", nullable = false, length = 255)
    private String passwordHash;

    @Column(name = "display_name", nullable = false, length = 100)
    private String displayName;

    @Column(name = "bio", length = 200)
    private String bio;

    @Column(name = "avatar_file_id")
    private Long avatarFileId;

    @Column(name = "cover_file_id")
    private Long coverFileId;

    public void updateCover(Long id) {
        if (id != null && id <= 0) throw new IllegalArgumentException("Invalid cover file");
        coverFileId = id;
    }

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private UserStatus status;

    @Generated
    @Column(
            name = "created_at",
            nullable = false,
            insertable = false,
            updatable = false
    )
    private LocalDateTime createdAt;

    @Column(
            name = "updated_at",
            nullable = false,
            insertable = false,
            updatable = false
    )
    private LocalDateTime updatedAt;

    public User(
            String phoneNumber,
            String email,
            String passwordHash,
            String displayName
    ) {
        this.phoneNumber = phoneNumber;
        this.email = email;
        this.passwordHash = passwordHash;
        this.displayName = displayName;
        this.status = UserStatus.PENDING;
    }

    public void rename(String name) {
        if (name == null || name.isBlank() || name.codePointCount(0, name.length()) > 100) {
            throw new IllegalArgumentException("Tên hiển thị không hợp lệ.");
        }
        displayName = name;
    }

    public void updateBio(String value) {
        if (value != null && value.codePointCount(0, value.length()) > 200) {
            throw new IllegalArgumentException("Tiểu sử vượt quá 200 ký tự.");
        }
        bio = value;
    }

    public void updateAvatar(Long fileId) {
        if (fileId != null && fileId <= 0) {
            throw new IllegalArgumentException("Mã tệp không hợp lệ.");
        }
        avatarFileId = fileId;
    }

    public void replacePasswordHash(String encoded) {
        if (encoded == null || encoded.isBlank() || encoded.length() > 255) {
            throw new IllegalArgumentException("Giá trị băm mật khẩu không hợp lệ.");
        }
        passwordHash = encoded;
    }

    public void disable() {
        if (status != UserStatus.ACTIVE) {
            throw new IllegalStateException("Tài khoản không ở trạng thái hoạt động.");
        }
        status = UserStatus.DISABLED;
        bio = null;
        avatarFileId = null;
        coverFileId = null;
    }
}
