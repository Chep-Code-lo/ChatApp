package com.example.chatapp.group;

import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.exception.ApiException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;
import java.util.function.ToLongFunction;
import org.springframework.http.HttpStatus;

/** Keyset cursor bound to the account, list and filter without exposing the keyword. */
record GroupPage(String scope, int size, long position) {
    static GroupPage of(String scope, String cursor, int limit, long start) {
        if (limit < 1) throw invalid("limit phải lớn hơn 0.");
        int size = Math.min(50, limit);
        if (cursor == null) return new GroupPage(scope, size, start);
        try {
            if (cursor.length() != 54) throw new IllegalArgumentException();
            byte[] bytes = Base64.getUrlDecoder().decode(cursor);
            long id = ByteBuffer.wrap(bytes).getLong();
            if (id <= 0 || !encode(scope, id).equals(cursor)) throw new IllegalArgumentException();
            return new GroupPage(scope, size, id);
        } catch (IllegalArgumentException e) {
            throw invalid("Cursor không hợp lệ.");
        }
    }

    private static String encode(String scope, long id) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest((scope + ":" + id).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    ByteBuffer.allocate(Long.BYTES + hash.length).putLong(id).put(hash).array());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    <T> CursorPage<T> result(List<T> rows, ToLongFunction<T> id) {
        if (rows.size() <= size) return CursorPage.of(rows, null);
        return CursorPage.of(rows.subList(0, size), encode(scope, id.applyAsLong(rows.get(size - 1))));
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }
}
