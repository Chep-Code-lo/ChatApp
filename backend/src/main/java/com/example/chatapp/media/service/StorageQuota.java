package com.example.chatapp.media.service;

import com.example.chatapp.common.exception.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.unit.DataSize;

@Service
public class StorageQuota {
    private final JdbcClient db;
    private final long maxBytes;

    public StorageQuota(JdbcClient db, @Value("${app.storage.per-user:1GB}") DataSize limit) {
        this.db = db;
        this.maxBytes = limit.toBytes();
        if (maxBytes <= 0) throw new IllegalArgumentException("app.storage.per-user must be positive");
    }

    public void check(long owner, long size) {
        long used = db.sql("SELECT COALESCE(SUM(size_bytes),0) FROM files WHERE owner_id=?")
                .param(owner).query(Long.class).single();
        if (size > maxBytes - used) {
            throw new ApiException(HttpStatus.CONTENT_TOO_LARGE, "STORAGE_QUOTA_EXCEEDED",
                    "Đã hết dung lượng lưu trữ của tài khoản.");
        }
    }

    /** Serialize final accounting and insertion across all application instances. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockAndCheck(long owner, long size) {
        db.sql("SELECT id FROM users WHERE id=? FOR UPDATE").param(owner).query(Long.class).single();
        check(owner, size);
    }
}
