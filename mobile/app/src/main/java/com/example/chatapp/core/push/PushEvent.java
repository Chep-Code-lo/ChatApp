package com.example.chatapp.core.push;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.json.JSONObject;

/** A data-only push identifies a resource. Only its authenticated REST response can authorize display. */
final class PushEvent {
    private static final int NAME_LIMIT = 50;

    final boolean call;
    final long id;
    final long conversationId;
    final String callerName;
    final long actor;
    final String eventId;

    private PushEvent(boolean call, long id, long conversationId, String callerName) {
        this(call, id, conversationId, callerName, 0, null);
    }

    private PushEvent(boolean call, long id, long conversationId, String callerName, long actor, String eventId) {
        this.call = call;
        this.id = id;
        this.conversationId = conversationId;
        this.callerName = callerName;
        this.actor = actor;
        this.eventId = eventId;
    }

    boolean reaction() { return actor != 0; }

    static PushEvent reaction(String eventId, long conversation, long message, long actor) {
        if (eventId == null || eventId.length() != 36 || conversation <= 0 || message <= 0 || actor <= 0) return null;
        try {
            if (!java.util.UUID.fromString(eventId).toString().equals(eventId)) return null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        return new PushEvent(false, message, conversation, "", actor, eventId);
    }

    static PushEvent parse(Map<String, String> data) {
        if (data == null) return null;
        String type = data.get("type");
        if ("message.reaction.updated".equals(type)) {
            if (data.containsKey("callId") || data.containsKey("callerName")) return null;
            return reaction(data.get("eventId"), id(data.get("conversationId")), id(data.get("messageId")),
                    id(data.get("userId")));
        }
        if ("message.created".equals(type)) {
            if (data.containsKey("callId") || data.containsKey("callerName")) return null;
            long message = id(data.get("messageId"));
            long conversation = id(data.get("conversationId"));
            return message == 0 || conversation == 0 ? null : new PushEvent(false, message, conversation, "");
        }
        // IncomingPush sends callId and callerName without a WebSocket event envelope.
        if ((data.containsKey("type") && !"call.incoming".equals(type))
                || data.containsKey("messageId") || data.containsKey("conversationId")) return null;
        long call = id(data.get("callId"));
        String name = data.get("callerName");
        if (call == 0 || name == null) return null;
        name = name.replaceAll("[\\p{Cc}\\p{Cf}\\p{Z}\\p{Cs}]+", " ").trim();
        if (name.isEmpty()) return null;
        if (name.codePointCount(0, name.length()) > NAME_LIMIT) {
            name = name.substring(0, name.offsetByCodePoints(0, NAME_LIMIT)).trim();
        }
        return new PushEvent(true, call, 0, name);
    }

    String key() {
        if (reaction()) return "r:" + conversationId + ":" + id + ":" + actor;
        return call ? "c:" + id : "m:" + conversationId + ":" + id;
    }

    /** Returns the remaining notification lifetime in milliseconds, or zero for an unusable hint. */
    long verifiedLifetime(JSONObject detail, long accountId, Instant now) {
        if (detail == null || accountId <= 0 || now == null) return 0;
        if (call) {
            long caller = id(detail.opt("callerId"));
            if (id(detail.opt("callId")) != id || id(detail.opt("calleeId")) != accountId
                    || caller == 0 || caller == accountId || !"RINGING".equals(detail.opt("status"))
                    || !detail.isNull("acceptedBySessionId")) return 0;
        } else {
            JSONObject sender = detail.optJSONObject("sender");
            long senderId = sender == null ? 0 : id(sender.opt("userId"));
            if (id(detail.opt("messageId")) != id || id(detail.opt("conversationId")) != conversationId
                    || senderId == 0) return 0;
            // A reaction may be new even if the original message is old or already read.
            if (reaction()) return senderId == accountId && actor != accountId ? 3_600_000L : 0;
            if (senderId == accountId) return 0;
        }
        Object timestamp = detail.opt(call ? "expiresAt" : "createdAt");
        if (!(timestamp instanceof String)) return 0;
        try {
            Instant time = Instant.parse((String) timestamp);
            Instant expires = call ? time : time.plusSeconds(3600);
            long remaining = Duration.between(now, expires).toMillis();
            return Math.max(0, Math.min(remaining, call ? 30_000L : 3_600_000L));
        } catch (DateTimeException | ArithmeticException invalid) {
            return 0;
        }
    }

    // Preserve decimal IDs exactly, including those beyond the precision of a JSON double.
    static long id(Object value) {
        if (!(value instanceof String) || ((String) value).length() > 19) return 0;
        try {
            long parsed = Long.parseLong((String) value);
            return parsed > 0 && Long.toString(parsed).equals(value) ? parsed : 0;
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }
}
