package com.example.chatapp.chat.service;

import com.example.chatapp.common.exception.ApiException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Keyset positions are valid only for the account, conversation, direction and filter that issued them. */
@Component
public class ChatCursor {
    enum Direction { LIST, GROUP_LIST, DIRECT_LIST, BEFORE, AFTER, SEARCH, REACTIONS, UNREAD }
    record Scope(long user, long conversation, Direction direction, String keyword) {}
    record Position(long id, long updatedMillis) {}

    public record Unread(long after, long through, long count) {}

    // The signed window is independent of subsequent read receipts and new messages.
    String unread(long user, long conversation, long after, long through, long count) {
        String prefix = (System.currentTimeMillis() + 1_800_000L) + "." + count;
        return prefix + "." + encode(new Scope(user, conversation, Direction.UNREAD, prefix), after, through);
    }

    public Unread verifyUnread(long user, long conversation, String token) {
        if (token == null || token.length() > 110) throw invalid();
        String[] parts = token.split("[.]", -1);
        if (parts.length != 3) throw invalid();
        var position = decode(new Scope(user, conversation, Direction.UNREAD, parts[0] + "." + parts[1]), parts[2]);
        if (Long.parseLong(parts[0]) < System.currentTimeMillis()) {
            throw new ApiException(HttpStatus.CONFLICT, "AI_SOURCE_CHANGED", "Mốc chưa đọc đã hết hạn.");
        }
        return new Unread(position.id(), position.updatedMillis(), Long.parseLong(parts[1]));
    }

    private static final int POSITION_BYTES = 2 * Long.BYTES;
    private final SecretKeySpec key;

    ChatCursor(@Value("${SESSION_JWT_KEY:}") String encodedKey) {
        byte[] root = encodedKey.isBlank() ? new SecureRandom().generateSeed(32) : Base64.getDecoder().decode(encodedKey);
        byte[] derived = mac(new SecretKeySpec(root, "HmacSHA256"))
                .doFinal("chatapp/conversation-cursor/v1".getBytes(StandardCharsets.US_ASCII));
        key = new SecretKeySpec(derived, "HmacSHA256");
    }

    String encode(Scope scope, long id, long updatedMillis) {
        byte[] position = ByteBuffer.allocate(POSITION_BYTES).putLong(id).putLong(updatedMillis).array();
        byte[] signature = sign(scope, position);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
                ByteBuffer.allocate(POSITION_BYTES + signature.length).put(position).put(signature).array());
    }

    Position decode(Scope scope, String cursor) {
        if (cursor == null) return null;
        if (cursor.length() != 64) throw invalid();
        try {
            var buffer = ByteBuffer.wrap(Base64.getUrlDecoder().decode(cursor));
            if (buffer.remaining() != POSITION_BYTES + 32) throw invalid();
            byte[] position = new byte[POSITION_BYTES];
            byte[] signature = new byte[32];
            buffer.get(position).get(signature);
            if (!MessageDigest.isEqual(signature, sign(scope, position))) throw invalid();
            var values = ByteBuffer.wrap(position);
            return new Position(values.getLong(), values.getLong());
        } catch (IllegalArgumentException failure) {
            throw invalid();
        }
    }

    private byte[] sign(Scope scope, byte[] position) {
        Mac mac = mac(key);
        mac.update(position);
        String context = scope.user() + "/" + scope.conversation() + "/" + scope.direction() + "/" + scope.keyword();
        return mac.doFinal(context.getBytes(StandardCharsets.UTF_8));
    }

    private static Mac mac(SecretKeySpec key) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac;
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("HmacSHA256 unavailable", failure);
        }
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Cursor không hợp lệ");
    }
}
