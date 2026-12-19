package com.example.chatapp.chat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

/** Correlation and scheduling only. The server verifies signatures and revocation. */
final class ChatSocketAccess {
    final UUID session;
    final UUID id;
    final Instant expires;

    private ChatSocketAccess(UUID session, UUID id, Instant expires) {
        this.session = session;
        this.id = id;
        this.expires = expires;
    }

    static ChatSocketAccess read(String token, long account) {
        if (token == null || token.length() > 2048) return null;
        int start = token.indexOf('.') + 1;
        int end = token.indexOf('.', start);
        if (start <= 1 || end <= start || end == token.length() - 1 || token.indexOf('.', end + 1) >= 0) {
            return null;
        }
        try {
            byte[] payload = Base64.getUrlDecoder().decode(token.substring(start, end));
            JSONObject claims = new JSONObject(new String(payload, StandardCharsets.UTF_8));
            if (!"access".equals(claims.opt("kind")) || !Long.toString(account).equals(claims.opt("sub"))) {
                return null;
            }
            return new ChatSocketAccess(UUID.fromString(claims.getString("sessionId")),
                    UUID.fromString(claims.getString("jti")), Instant.ofEpochSecond(claims.getLong("exp")));
        } catch (JSONException | IllegalArgumentException | java.time.DateTimeException invalid) {
            return null;
        }
    }
}
