package com.example.chatapp.chat;

import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import org.json.JSONException;
import org.json.JSONObject;

/** Signaling and media reports share the authenticated WebSocket. */
final class ChatCallEvents {
    private ChatCallEvents() {}

    static String mediaState(long callId, boolean connected) {
        if (callId <= 0) return null;
        try {
            JSONObject data = new JSONObject().put("callId", Long.toString(callId))
                    .put("state", connected ? "CONNECTED" : "FAILED");
            return new JSONObject().put("type", "call.media-state").put("data", data).toString();
        } catch (JSONException invalid) {
            return null;
        }
    }

    static String encode(JSONObject legacySignal) {
        long id = ChatData.id(legacySignal, "callId");
        if (id == 0) return null;
        String kind = string(legacySignal, "kind");
        String payload = string(legacySignal, "payload");
        if (!CallSignalPolicy.valid(kind, payload)) return null;
        try {
            JSONObject data = new JSONObject().put("callId", Long.toString(id));
            String type;
            if ("ICE".equals(kind)) {
                type = "call.ice-candidate";
                JSONObject ice = new JSONObject(payload);
                // WebRTC can omit the mid. The server expects a string even in that case.
                if (!ice.has("mid")) ice.put("mid", "");
                if (!copyIce(ice, data, true)) return null;
            } else {
                type = "OFFER".equals(kind) ? "call.offer" : "call.answer";
                data.put("sdp", payload);
            }
            String frame = new JSONObject().put("type", type).put("data", data).toString();
            return frame.getBytes(StandardCharsets.UTF_8).length <= 64 * 1024 ? frame : null;
        } catch (JSONException invalid) {
            return null;
        }
    }

    static void dispatch(ChatCallController calls, String type, JSONObject data) {
        dispatch(type, data, id -> calls.changed(id, "call.incoming".equals(type)
                ? data.optJSONObject("caller") : null), calls::receive);
    }

    static void dispatch(String type, JSONObject data, LongConsumer changed, Consumer<JSONObject> receive) {
        long id = ChatData.id(data, "callId");
        if (id == 0 || type == null) return;
        try {
            String kind;
            String payload;
            switch (type) {
                case "call.incoming":
                case "call.accepted":
                case "call.rejected":
                case "call.cancelled":
                case "call.connected":
                case "call.ended":
                    changed.accept(id);
                    return;
                case "call.offer":
                case "call.answer":
                    kind = "call.offer".equals(type) ? "OFFER" : "ANSWER";
                    payload = string(data, "sdp");
                    break;
                case "call.ice-candidate":
                    kind = "ICE";
                    JSONObject ice = new JSONObject();
                    if (!copyIce(data, ice, false)) return;
                    payload = ice.toString();
                    break;
                default:
                    return;
            }
            if (CallSignalPolicy.valid(kind, payload)) {
                receive.accept(new JSONObject().put("callId", id).put("kind", kind).put("payload", payload));
            }
        } catch (JSONException invalid) {
            // A malformed frame must not tear down the shared connection.
        }
    }

    private static boolean copyIce(JSONObject from, JSONObject to, boolean outbound) throws JSONException {
        String candidate = string(from, "candidate");
        String mid = string(from, outbound ? "mid" : "sdpMid");
        Object line = from.opt(outbound ? "line" : "sdpMLineIndex");
        if (candidate == null || candidate.isBlank() || mid == null
                || !(line instanceof Integer || line instanceof Long)) return false;
        long index = ((Number) line).longValue();
        if (index < 0 || index > Integer.MAX_VALUE) return false;
        to.put("candidate", candidate).put(outbound ? "sdpMid" : "mid", mid)
                .put(outbound ? "sdpMLineIndex" : "line", (int) index);
        return true;
    }

    private static String string(JSONObject object, String name) {
        Object value = object.opt(name);
        return value instanceof String ? (String) value : null;
    }
}
