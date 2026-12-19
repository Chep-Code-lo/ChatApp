package com.example.chatapp.group;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;
import org.junit.Test;

public class PendingRequestTest {
    private static final String TIME = "2026-12-18T12:30:00Z";

    @Test public void incomingActionsUseRequestIdAndCannotCancel() {
        PendingRequest row = new PendingRequest(7, false, 100, 8, 7, "PENDING", TIME);
        assertEquals("/friend-requests/100/accept", row.path(PendingRequest.Action.ACCEPT));
        assertEquals("/friend-requests/100/reject", row.path(PendingRequest.Action.REJECT));
        assertThrows(IllegalArgumentException.class, () -> row.path(PendingRequest.Action.CANCEL));
    }

    @Test public void outgoingAllowsOnlyCancellation() {
        PendingRequest row = new PendingRequest(7, true, 100, 7, 8, "PENDING", TIME);
        assertEquals("/friend-requests/100", row.path(PendingRequest.Action.CANCEL));
        assertThrows(IllegalArgumentException.class, () -> row.path(PendingRequest.Action.ACCEPT));
        assertThrows(IllegalArgumentException.class, () -> row.path(PendingRequest.Action.REJECT));
    }

    @Test public void responseMustMatchBothParticipantsRequestAndAction() {
        PendingRequest row = new PendingRequest(7, false, 100, 8, 7, "PENDING", TIME);
        assertTrue(row.matchesResponse(PendingRequest.Action.ACCEPT, 7, 100, 8, 7, "ACCEPTED"));
        assertTrue(row.matchesResponse(PendingRequest.Action.REJECT, 7, 100, 8, 7, "REJECTED"));
        assertFalse(row.matchesResponse(PendingRequest.Action.ACCEPT, 7, 100, 8, 7, "REJECTED"));
        assertFalse(row.matchesResponse(PendingRequest.Action.ACCEPT, 7, 101, 8, 7, "ACCEPTED"));
        assertFalse(row.matchesResponse(PendingRequest.Action.ACCEPT, 7, 100, 9, 7, "ACCEPTED"));
        assertFalse(row.matchesResponse(PendingRequest.Action.ACCEPT, 7, 100, 8, 9, "ACCEPTED"));
    }

    @Test public void receivedUsesSenderAndKeepsRequestId() {
        PendingRequest row = new PendingRequest(7, false, 100, 8, 7, "PENDING", TIME);
        assertEquals(8, row.peerId);
        assertEquals(100, row.requestId);
        assertEquals(TIME, row.createdAt.toString());
    }

    @Test public void sentUsesReceiver() {
        assertEquals(8, new PendingRequest(7, true, 100, 7, 8, "PENDING", TIME).peerId);
    }

    @Test public void rejectsWrongDirectionAndAccount() {
        assertThrows(IllegalArgumentException.class,
                () -> new PendingRequest(7, true, 100, 8, 7, "PENDING", TIME));
        assertThrows(IllegalArgumentException.class,
                () -> new PendingRequest(9, false, 100, 8, 7, "PENDING", TIME));
    }

    @Test public void rejectsResolvedSelfAndInvalidRequests() {
        assertThrows(IllegalArgumentException.class,
                () -> new PendingRequest(7, false, 100, 8, 7, "ACCEPTED", TIME));
        assertThrows(IllegalArgumentException.class,
                () -> new PendingRequest(7, false, 100, 7, 7, "PENDING", TIME));
        assertThrows(IllegalArgumentException.class,
                () -> new PendingRequest(7, false, 0, 8, 7, "PENDING", TIME));
    }
}
