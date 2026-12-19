package com.example.chatapp.core.push;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.time.Instant;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class PushEventTest {
    private static final Instant NOW = Instant.parse("2026-12-19T12:00:00Z");
    private static final long ACCOUNT = 42;
    private static final String ID = "9007199254740993";

    private static PushEvent call() {
        return PushEvent.parse(Map.of("callId", ID, "callerName", "Fixture"));
    }

    private static PushEvent message() {
        return PushEvent.parse(Map.of("type", "message.created", "conversationId", "7", "messageId", ID));
    }

    private static JSONObject ringing() throws JSONException {
        return new JSONObject().put("callId", ID).put("callerId", "19").put("calleeId", "42")
                .put("status", "RINGING").put("acceptedBySessionId", JSONObject.NULL)
                .put("expiresAt", NOW.plusMillis(12345).toString());
    }

    private static JSONObject delivered() throws JSONException {
        return new JSONObject().put("messageId", ID).put("conversationId", "7")
                .put("sender", new JSONObject().put("userId", "19"))
                .put("createdAt", NOW.minusSeconds(60).toString());
    }

    @Test public void untypedIncomingCallHasStableKeyAndSingleLineName() {
        PushEvent event = PushEvent.parse(Map.of("callId", ID, "callerName", "  An\n\u202E\tBình  "));
        assertNotNull(event);
        assertTrue(event.call);
        assertEquals(9007199254740993L, event.id);
        assertEquals(0, event.conversationId);
        assertEquals("An Bình", event.callerName);
        assertEquals("c:" + ID, event.key());
        assertEquals(event.key(), PushEvent.parse(Map.of("type", "call.incoming",
                "callId", ID, "callerName", "Fixture")).key());
    }

    @Test public void nameLimitDoesNotSplitSurrogatePairs() {
        String emoji = "\uD83D\uDE00";
        PushEvent event = PushEvent.parse(Map.of("callId", ID, "callerName", emoji.repeat(51)));
        assertEquals(emoji.repeat(50), event.callerName);
    }

    @Test public void messageKeyIncludesConversationAndDoesNotCollideWithCall() {
        PushEvent event = message();
        assertNotNull(event);
        assertFalse(event.call);
        assertEquals(7, event.conversationId);
        assertEquals("m:7:" + ID, event.key());
        assertFalse(call().key().equals(event.key()));
    }

    @Test public void rejectsMissingUnknownOrAmbiguousData() {
        assertNull(PushEvent.parse(null));
        assertNull(PushEvent.parse(Map.of()));
        assertNull(PushEvent.parse(Map.of("callId", ID)));
        assertNull(PushEvent.parse(Map.of("callId", ID, "callerName", "\t\u202E")));
        assertNull(PushEvent.parse(Map.of("type", "call.ended", "callId", ID, "callerName", "Fixture")));
        assertNull(PushEvent.parse(Map.of("conversationId", "7", "messageId", ID)));
        assertNull(PushEvent.parse(Map.of("type", "message.created", "messageId", ID)));
        assertNull(PushEvent.parse(Map.of("type", "message.created", "conversationId", "7",
                "messageId", ID, "callId", ID)));
        assertNull(PushEvent.parse(Map.of("callId", ID, "callerName", "Fixture", "messageId", ID)));
    }

    @Test public void identifiersMustBeCanonicalPositiveDecimalStrings() {
        for (String invalid : new String[]{"", "0", "-1", "+1", "01", " 1", "1.0", "1e2",
                "\u0661", "9223372036854775808", "99999999999999999999"}) {
            assertNull(PushEvent.parse(Map.of("callId", invalid, "callerName", "Fixture")));
            assertNull(PushEvent.parse(Map.of("type", "message.created", "conversationId", invalid, "messageId", ID)));
            assertNull(PushEvent.parse(Map.of("type", "message.created", "conversationId", "7", "messageId", invalid)));
        }
        assertEquals(Long.MAX_VALUE, PushEvent.parse(Map.of("callId", Long.toString(Long.MAX_VALUE),
                "callerName", "Fixture")).id);
    }

    @Test public void callUsesServerDeadlineAndCapsRemainingTime() throws Exception {
        assertEquals(12345, call().verifiedLifetime(ringing(), ACCOUNT, NOW));
        assertEquals(30000, call().verifiedLifetime(ringing().put("expiresAt", NOW.plusSeconds(60).toString()),
                ACCOUNT, NOW));
        assertEquals(0, call().verifiedLifetime(ringing(), ACCOUNT, NOW.plusMillis(12345)));
        assertEquals(0, call().verifiedLifetime(ringing(), ACCOUNT, NOW.plusSeconds(30)));
        assertEquals(0, call().verifiedLifetime(ringing().put("expiresAt", "invalid"), ACCOUNT, NOW));
    }

    @Test public void callRequiresExactRecipientAndUnclaimedRingingState() throws Exception {
        PushEvent event = call();
        assertEquals(0, event.verifiedLifetime(ringing(), 19, NOW));
        assertEquals(0, event.verifiedLifetime(ringing().put("callId", "9007199254740992"), ACCOUNT, NOW));
        assertEquals(0, event.verifiedLifetime(ringing().put("callId", event.id), ACCOUNT, NOW));
        assertEquals(0, event.verifiedLifetime(ringing().put("callerId", "42"), ACCOUNT, NOW));
        assertEquals(0, event.verifiedLifetime(ringing().put("callerId", JSONObject.NULL), ACCOUNT, NOW));
        assertEquals(0, event.verifiedLifetime(ringing().put("acceptedBySessionId", "other"), ACCOUNT, NOW));
        for (String status : new String[]{"ACCEPTED", "CONNECTED", "REJECTED", "CANCELLED", "ENDED", "MISSED"}) {
            assertEquals(0, event.verifiedLifetime(ringing().put("status", status), ACCOUNT, NOW));
        }
    }

    @Test public void messageLifetimeUsesOriginalCreationTime() throws Exception {
        PushEvent event = message();
        assertEquals(3_540_000, event.verifiedLifetime(delivered(), ACCOUNT, NOW));
        assertEquals(1, event.verifiedLifetime(delivered(), ACCOUNT, NOW.plusMillis(3_539_999)));
        assertEquals(0, event.verifiedLifetime(delivered(), ACCOUNT, NOW.plusSeconds(3540)));
        assertEquals(0, event.verifiedLifetime(delivered().put("createdAt", JSONObject.NULL), ACCOUNT, NOW));
        assertEquals(0, event.verifiedLifetime(delivered().put("createdAt", "invalid"), ACCOUNT, NOW));
    }

    @Test public void messageMustMatchBothIdsAndHaveAnotherSender() throws Exception {
        PushEvent event = message();
        assertEquals(0, event.verifiedLifetime(null, ACCOUNT, NOW));
        assertEquals(0, event.verifiedLifetime(delivered(), 0, NOW));
        assertEquals(0, event.verifiedLifetime(delivered(), 19, NOW));
        assertEquals(0, event.verifiedLifetime(delivered().put("messageId", "9007199254740992"), ACCOUNT, NOW));
        assertEquals(0, event.verifiedLifetime(delivered().put("conversationId", "8"), ACCOUNT, NOW));
        assertEquals(0, event.verifiedLifetime(delivered().put("sender", JSONObject.NULL), ACCOUNT, NOW));
        assertEquals(0, event.verifiedLifetime(delivered().put("sender", new JSONObject().put("userId", 19)),
                ACCOUNT, NOW));
    }
}
