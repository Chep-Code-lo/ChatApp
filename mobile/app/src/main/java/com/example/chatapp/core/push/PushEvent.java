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
    final boolean room;
    final boolean dismiss;
    final long id;
    final long conversationId;
    final String callerName;
    final long actor;
    final String eventId;

    private PushEvent(boolean call, long id, long conversationId, String callerName) {
        this(call, id, conversationId, callerName, 0, null, false, false);
    }

    private PushEvent(boolean call, long id, long conversationId, String callerName, long actor, String eventId,
                      boolean room, boolean dismiss) {
        this.call = call;
        this.room = room;
        this.dismiss = dismiss;
        this.id = id;
        this.conversationId = conversationId;
        this.callerName = callerName;
        this.actor = actor;
        this.eventId = eventId;
    }

    boolean reaction() { return eventId != null; }
    boolean friendRequest() { return actor != 0 && conversationId == 0; }

    static PushEvent invitation(long requestId, long sender, boolean dismissed) {
        if (requestId <= 0 || sender <= 0) return null;
        return new PushEvent(false, requestId, 0, "", sender, null, false, dismissed);
    }

    // Group DTOs can carry JSON integers, unlike the string-only message and call contracts.
    static long contactId(Object value) {
        if (value instanceof Long || value instanceof Integer) return Math.max(0L, ((Number) value).longValue());
        return id(value);
    }

    static PushEvent incoming(boolean room, long id, String name) {
        return new PushEvent(true, id, 0, name, 0, null, room, false);
    }

    static PushEvent reaction(String eventId, long conversation, long message, long actor) {
        if (eventId == null || eventId.length() != 36 || conversation <= 0 || message <= 0 || actor <= 0) return null;
        try {
            if (!java.util.UUID.fromString(eventId).toString().equals(eventId)) return null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        return new PushEvent(false, message, conversation, "", actor, eventId, false, false);
    }

    static PushEvent parse(Map<String, String> data) {
        if (data == null) return null;
        String type = data.get("type");
        if ("friend.request.created".equals(type) || "friend.request.updated".equals(type)) {
            if (data.containsKey("messageId") || data.containsKey("conversationId") || data.containsKey("callId")
                    || data.containsKey("roomId") || data.containsKey("callerName")) return null;
            return invitation(id(data.get("requestId")), id(data.get("senderId")), "friend.request.updated".equals(type));
        }
        if (data.containsKey("requestId")) return null;
        if (data.containsKey("roomId") || "call.dismissed".equals(type)) {
            boolean room = "room.incoming".equals(type) || "room.dismissed".equals(type);
            if ((!room && !"call.dismissed".equals(type)) || data.containsKey("messageId")
                    || data.containsKey("conversationId") || data.containsKey("callerName")
                    || data.containsKey(room ? "callId" : "roomId")) return null;
            long id = id(data.get(room ? "roomId" : "callId"));
            return id == 0 ? null : new PushEvent(true, id, 0, "", 0, null, room, !"room.incoming".equals(type));
        }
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
        if (friendRequest()) return "friend:" + id;
        if (room) return "room:" + id;
        if (reaction()) return "r:" + conversationId + ":" + id + ":" + actor;
        return call ? "c:" + id : "m:" + conversationId + ":" + id;
    }

    /** Returns the remaining notification lifetime in milliseconds, or zero for an unusable hint. */
    long verifiedLifetime(JSONObject detail, long accountId, Instant now) {
        if (detail == null || accountId <= 0 || now == null) return 0;
        if (friendRequest()) {
            JSONObject peer = detail.optJSONObject("otherUser");
            if (actor == accountId || contactId(detail.opt("requestId")) != id
                    || contactId(detail.opt("senderId")) != actor || contactId(detail.opt("receiverId")) != accountId
                    || !"PENDING".equals(detail.opt("status")) || peer == null
                    || contactId(peer.opt("userId")) != actor) return 0;
        } else if (room) {
            long caller = id(detail.opt("callerId"));
            if (id(detail.opt("roomId")) != id || caller == 0 || caller == accountId
                    || id(detail.opt("conversationId")) == 0 || !"INVITED".equals(detail.opt("membership"))
                    || !Boolean.FALSE.equals(detail.opt("selected"))
                    || !("RINGING".equals(detail.opt("status")) || "CONNECTED".equals(detail.opt("status")))
                    || !("VIDEO".equals(detail.opt("media")) || "AUDIO".equals(detail.opt("media")))) return 0;
        } else if (call) {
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
        Object timestamp = detail.opt(call && !room ? "expiresAt" : "createdAt");
        if (!(timestamp instanceof String)) return 0;
        try {
            Instant time = Instant.parse((String) timestamp);
            Instant expires = room ? time.plusSeconds(30) : call ? time : time.plusSeconds(3600);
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
