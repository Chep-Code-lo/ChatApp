package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.webrtc.PeerConnection;

public class CallIceServersTest {
    private static final long NOW = 1_800_000_000L;
    private static final long ACCOUNT = 9_007_199_254_740_993L;
    private static final String STUN = "stun:stun.example.invalid:3478";
    private static final String TURN = "turn:relay.example.invalid:3478?transport=udp";
    private static final String TLS = "turns:[2001:db8::1]:5349?transport=tcp";

    private static JSONObject configuration(Object... entries) throws JSONException {
        return new JSONObject().put("iceServers", new JSONArray(entries));
    }

    private static JSONObject server(Object... urls) throws JSONException {
        return new JSONObject().put("urls", new JSONArray(urls));
    }

    private static JSONObject relay(long expires) throws JSONException {
        return server(TURN, TLS).put("username", expires + ":" + ACCOUNT).put("credential", "fixture");
    }

    private static void rejects(JSONObject config) {
        assertThrows(IOException.class, () -> CallIceServers.parse(config, ACCOUNT, NOW));
    }

    @Test public void mapsSeparateStunAndTurnEntriesWithoutDroppingUrls() throws Exception {
        List<PeerConnection.IceServer> servers = CallIceServers.parse(
                configuration(server(STUN), relay(NOW + 600)), ACCOUNT, NOW);
        assertEquals(2, servers.size());
        assertEquals(List.of(STUN), servers.get(0).urls);
        assertEquals(List.of(TURN, TLS), servers.get(1).urls);
        assertEquals((NOW + 600) + ":" + ACCOUNT, servers.get(1).username);
        assertEquals("fixture", servers.get(1).password);
        assertTrue(CallIceServers.usable(servers, ACCOUNT, NOW));
    }

    @Test public void stunOnlyDoesNotNeedTemporaryCredentials() throws Exception {
        List<PeerConnection.IceServer> servers = CallIceServers.parse(configuration(server(STUN)), ACCOUNT, NOW);
        assertEquals(1, servers.size());
        assertTrue(CallIceServers.usable(servers, ACCOUNT, NOW + 601));
        assertFalse(CallIceServers.usable(List.of(), ACCOUNT, NOW));
    }

    @Test public void checksTurnOwnerAndRemainingLifetimeAgainBeforeOpeningPeer() throws Exception {
        List<PeerConnection.IceServer> servers = CallIceServers.parse(configuration(relay(NOW + 600)), ACCOUNT, NOW);
        assertTrue(CallIceServers.usable(servers, ACCOUNT, NOW + 569));
        assertFalse(CallIceServers.usable(servers, ACCOUNT, NOW + 570));
        assertFalse(CallIceServers.usable(servers, ACCOUNT, NOW + 601));
        assertFalse(CallIceServers.usable(servers, ACCOUNT - 1, NOW));
        rejects(configuration(relay(NOW + 30)));
        rejects(configuration(relay(NOW - 1)));
        rejects(configuration(relay(NOW + 600).put("username", (NOW + 600) + ":" + (ACCOUNT - 1))));
    }

    @Test public void rejectsEmptyOrMalformedArraysAndNonStringUrls() throws Exception {
        rejects(null);
        rejects(new JSONObject());
        rejects(new JSONObject().put("iceServers", server(STUN)));
        rejects(configuration());
        rejects(configuration(JSONObject.NULL));
        rejects(configuration(new JSONObject()));
        rejects(configuration(new JSONObject().put("urls", STUN)));
        rejects(configuration(server()));
        for (Object value : new Object[]{JSONObject.NULL, 17, true, new JSONObject(), "", "  "}) {
            rejects(configuration(server(value)));
        }
    }

    @Test public void rejectsNonIceSchemesAndInvalidDestinations() throws Exception {
        for (String url : List.of("https://relay.example.invalid", "file:///fixture", "stun:",
                "stun:bad host", "stun:stun.example.invalid:65536", "stun:user@stun.example.invalid")) {
            rejects(configuration(server(url)));
        }
    }

    @Test public void turnRequiresBothStringCredentials() throws Exception {
        rejects(configuration(server(TURN)));
        for (String key : List.of("username", "credential")) {
            JSONObject missing = relay(NOW + 600);
            missing.remove(key);
            rejects(configuration(missing));
            for (Object value : new Object[]{JSONObject.NULL, "", "  ", 123, false}) {
                rejects(configuration(relay(NOW + 600).put(key, value)));
            }
        }
    }
}
