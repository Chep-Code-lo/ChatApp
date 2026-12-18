package com.example.chatapp.group;

import static org.junit.Assert.*;
import org.junit.Test;

public class GroupInviteTest {
    @Test public void validatesContractHours() {
        assertEquals(1, GroupInvite.hours("1"));
        assertEquals(24, GroupInvite.hours("24"));
        assertEquals(168, GroupInvite.hours("168"));
        for (String bad : new String[]{"", "0", "-1", "169", "1.5", "9999999999999"}) {
            assertEquals(0, GroupInvite.hours(bad));
        }
    }

    @Test public void acceptsOnlyUrlSafeCodesNotExternalLinks() {
        assertTrue(GroupInvite.validToken("aZ_0-".repeat(8) + "xyz"));
        assertTrue(GroupInvite.validToken("A".repeat(64)));
        assertFalse(GroupInvite.validToken("A".repeat(65)));
        assertFalse(GroupInvite.validToken(""));
        assertFalse(GroupInvite.validToken(null));
        assertFalse(GroupInvite.validToken("a b"));
        assertFalse(GroupInvite.validToken("https://example.org/?inviteToken=token"));
    }

    @Test public void backendLocalDateTimeIsUtc() {
        assertEquals(GroupInvite.localExpiry("2026-12-19T12:00:00+07:00"),
                GroupInvite.localExpiry("2026-12-19T05:00:00"));
        assertEquals(GroupInvite.localExpiry("2026-12-19T05:00:00Z"),
                GroupInvite.localExpiry("2026-12-19T05:00:00.000000"));
    }
}
