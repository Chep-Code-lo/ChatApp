package com.example.chatapp.group;

import static org.junit.Assert.*;

import androidx.lifecycle.Observer;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class GroupRecoveryTest {
    @Test public void groupListOnlyReconcilesOwnReadReceipts() throws Exception {
        JSONObject event = new JSONObject().put("conversationId", "17").put("userId", "2");
        assertEquals(GroupEventRouter.Action.REFRESH, GroupEventRouter.route(
                GroupEventRouter.Screen.GROUPS, 2, 0, "conversation.read", event));
        assertEquals(GroupEventRouter.Action.IGNORE, GroupEventRouter.route(
                GroupEventRouter.Screen.GROUPS, 3, 0, "conversation.read", event));
        assertEquals(GroupEventRouter.Action.IGNORE, GroupEventRouter.route(
                GroupEventRouter.Screen.DETAIL, 2, 17, "conversation.read", event));
    }

    @Test public void submittedTermSurvivesRebindButDraftAndOtherSessionsDoNot() {
        FriendSearch search = new FriendSearch();
        Object session = new Object();
        search.bind(session);
        search.reset("+84 901 234 567");
        search.bind(session);
        assertTrue(search.submitted("+84 901 234 567"));
        assertTrue(search.path().contains("keyword=%2B84%20901%20234%20567"));
        assertFalse(search.submitted("0901234567"));
        search.reset(null);
        assertFalse(search.submitted("+84 901 234 567"));
        search.reset("An");
        assertThrows(IllegalArgumentException.class, search::path);
        search.reset("0901234567");
        search.bind(new Object());
        assertFalse(search.submitted("0901234567"));
    }

    @Test public void pageRetryKeepsCursorAndRowsAndDeduplicates() throws Exception {
        FriendSearch search = new FriendSearch();
        search.reset("0901234567");
        JSONObject first = new JSONObject().put("userId", 1);
        JSONObject second = new JSONObject().put("userId", 2);
        JSONObject page = new JSONObject().put("items", new JSONArray().put(first)).put("nextCursor", "a+/=");
        search.accept(page);
        assertTrue(search.path().endsWith("&cursor=a%2B%2F%3D"));
        try {
            search.accept(page.put("items", new JSONArray().put(second)));
            fail("Repeated cursor");
        } catch (IOException expected) {
            assertSame(first, search.people().get(0));
            assertEquals(1, search.people().size());
            assertTrue(search.hasMore());
        }
        search.accept(new JSONObject().put("items", new JSONArray().put(first).put(second)));
        assertEquals(2, search.people().size());
        assertFalse(search.hasMore());
        search.waitFor(60);
        search.reset("0901234568");
        assertTrue(search.waitSeconds() > 0);
        assertTrue(search.people().isEmpty());
    }

    @Test public void pendingInviteSurvivesRebindAndIsConsumedOnce() throws Exception {
        Object owner = new Object();
        PendingInvite pending = completedInvite(owner);
        try {
            pending.bind(owner, 45);
            assertEquals("offline", pending.verified(true, links(), 7).getString("inviteToken"));
            pending.clear();
            assertNull(pending.verified(true, links(), 7));
        } finally {
            pending.onCleared();
        }
    }

    @Test public void inviteCannotCrossRoleGroupOrSessionBoundaries() throws Exception {
        Object owner = new Object();
        for (int mode = 0; mode < 4; mode++) {
            PendingInvite pending = completedInvite(owner);
            try {
                if (mode == 0) assertNull(pending.verified(false, links(), 7));
                if (mode == 1) pending.bind(owner, 46);
                if (mode == 2) pending.bind(new Object(), 45);
                if (mode == 3) assertNull(pending.verified(true, new JSONArray(), 7));
                assertNull(pending.verified(true, links(), 7));
            } finally {
                pending.onCleared();
            }
        }
    }

    private static JSONArray links() throws Exception {
        return new JSONArray().put(new JSONObject().put("inviteId", 8).put("createdBy", 7));
    }

    private static PendingInvite completedInvite(Object owner) throws Exception {
        PendingInvite pending = new PendingInvite();
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch complete = new CountDownLatch(1);
        Observer<Boolean> observer = ignored -> complete.countDown();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            pending.bind(owner, 45);
            pending.completed.observeForever(observer);
            pending.create(() -> {
                calls.incrementAndGet();
                return new JSONObject().put("inviteId", 8).put("inviteToken", "offline")
                        .put("expiresAt", "2099-01-01T12:00:00Z");
            });
            pending.bind(owner, 45);
            pending.create(() -> { calls.incrementAndGet(); return null; });
        });
        assertTrue(complete.await(5, TimeUnit.SECONDS));
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> pending.completed.removeObserver(observer));
        assertEquals(1, calls.get());
        assertNull(pending.takeFailure());
        return pending;
    }
}
