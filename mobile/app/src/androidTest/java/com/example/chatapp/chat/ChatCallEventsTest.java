package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

public class ChatCallEventsTest {
    private static final long ID = 9007199254740993L;
    private final List<Long> changed = new ArrayList<>();
    private final List<JSONObject> received = new ArrayList<>();

    @Test public void mediaReportsUseStringIdsAndOnlyTheTwoAllowedStates() throws Exception {
        for (boolean connected : new boolean[]{true, false}) {
            JSONObject event = new JSONObject(ChatCallEvents.mediaState(ID, connected));
            assertEquals("call.media-state", event.getString("type"));
            JSONObject data = event.getJSONObject("data");
            assertEquals(2, data.length());
            assertEquals(Long.toString(ID), data.get("callId"));
            assertEquals(connected ? "CONNECTED" : "FAILED", data.get("state"));
        }
        assertNull(ChatCallEvents.mediaState(0, true));
    }

    private JSONObject signal(String kind, String payload) throws JSONException {
        return new JSONObject().put("callId", ID).put("kind", kind).put("payload", payload);
    }

    private JSONObject roundTrip(String kind, String payload, String type) throws JSONException {
        JSONObject event = new JSONObject(ChatCallEvents.encode(signal(kind, payload)));
        assertEquals(type, event.getString("type"));
        JSONObject data = event.getJSONObject("data");
        assertEquals(Long.toString(ID), data.get("callId"));
        assertFalse(data.has("payload"));
        int count = received.size();
        ChatCallEvents.dispatch(type, data, changed::add, received::add);
        assertTrue(changed.isEmpty());
        assertEquals(count + 1, received.size());
        JSONObject local = received.get(count);
        assertEquals(ID, local.getLong("callId"));
        assertEquals(kind, local.getString("kind"));
        return data;
    }

    @Test public void sdpIsPreservedForBothRoles() throws Exception {
        String sdp = "v=0\r\n";
        assertEquals(sdp, roundTrip("OFFER", sdp, "call.offer").getString("sdp"));
        assertEquals(sdp, roundTrip("ANSWER", sdp, "call.answer").getString("sdp"));
        for (JSONObject signal : received) assertEquals(sdp, signal.getString("payload"));
    }

    @Test public void iceUsesTypedWebSocketFieldsAndSerializedPeerPayload() throws Exception {
        String ice = new JSONObject().put("candidate", "candidate:fixture")
                .put("line", 1).put("mid", "audio").toString();
        JSONObject data = roundTrip("ICE", ice, "call.ice-candidate");
        assertEquals("candidate:fixture", data.getString("candidate"));
        assertEquals("audio", data.getString("sdpMid"));
        assertEquals(1, data.get("sdpMLineIndex"));
        JSONObject local = new JSONObject(received.get(0).getString("payload"));
        assertEquals("candidate:fixture", local.getString("candidate"));
        assertEquals("audio", local.getString("mid"));
        assertEquals(1, local.get("line"));
    }

    @Test public void onlyStateEventsRequestCallDetails() throws Exception {
        JSONObject data = new JSONObject().put("callId", Long.toString(ID));
        for (String type : new String[]{"call.incoming", "call.accepted", "call.rejected",
                "call.cancelled", "call.connected", "call.ended"}) {
            ChatCallEvents.dispatch(type, data, changed::add, received::add);
        }
        ChatCallEvents.dispatch("call.media-state", data, changed::add, received::add);
        ChatCallEvents.dispatch("message.created", data, changed::add, received::add);
        assertEquals(List.of(ID, ID, ID, ID, ID, ID), changed);
        assertTrue(received.isEmpty());
    }

    @Test public void malformedSignalsNeverReachThePeerOrTriggerRest() throws Exception {
        assertNull(ChatCallEvents.encode(null));
        assertNull(ChatCallEvents.encode(signal("OFFER", "  ")));
        assertNull(ChatCallEvents.encode(signal("ICE", "invalid")));
        assertNull(ChatCallEvents.encode(signal("ANSWER", "a".repeat(20001))));
        assertNull(ChatCallEvents.encode(signal("CONNECTED", "ok")));
        assertNull(ChatCallEvents.encode(signal("OFFER", "v=0").put("callId", 0)));
        JSONObject data = new JSONObject().put("callId", "17").put("candidate", "candidate:fixture")
                .put("sdpMid", "audio").put("sdp", 1);
        for (Object line : new Object[]{"1", -1, 1.5, Long.MAX_VALUE}) {
            ChatCallEvents.dispatch("call.ice-candidate", data.put("sdpMLineIndex", line),
                    changed::add, received::add);
        }
        ChatCallEvents.dispatch("call.offer", data, changed::add, received::add);
        ChatCallEvents.dispatch("call.ended", data.put("callId", "bad"), changed::add, received::add);
        assertTrue(changed.isEmpty());
        assertTrue(received.isEmpty());
    }
}
