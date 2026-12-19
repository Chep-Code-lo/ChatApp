package com.example.chatapp.chat;

import static com.example.chatapp.chat.ChatDirectoryQuery.Source.CONVERSATIONS;
import static com.example.chatapp.chat.ChatDirectoryQuery.Source.MESSAGES;
import static com.example.chatapp.chat.ChatDirectoryQuery.Source.USERS;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

public class ChatDirectoryQueryTest {
    @Test
    public void messagePagesMergeExactAnchorsAndStopWhenAnOlderCursorComesBack() {
        ChatDirectoryQuery query = new ChatDirectoryQuery("needle");
        ConversationRow first = new ConversationRow(MESSAGES, ConversationRow.Type.GROUP,
                17, 99, "An", "needle", "", 0);
        ConversationRow second = new ConversationRow(MESSAGES, ConversationRow.Type.GROUP,
                17, 45, "An", "needle", "", 0);
        query.apply(MESSAGES, true, List.of(first), "opaque+a");
        query.apply(MESSAGES, false, List.of(first, second), "opaque+b");
        query.apply(MESSAGES, false, List.of(second), "opaque+a");
        assertEquals(List.of(first, second), query.snapshot());
        assertFalse(query.shouldFetch(MESSAGES, false));
        query.apply(MESSAGES, true, List.of(first), "opaque+a");
        assertTrue(query.shouldFetch(MESSAGES, false));
    }

    private ConversationRow group(long id, long unread) {
        return new ConversationRow(CONVERSATIONS, ConversationRow.Type.GROUP, id, 0,
                "Study", "", "", unread);
    }

    @Test
    public void overlappingPagesReplaceCountsWithoutDuplicatingOrReordering() {
        ChatDirectoryQuery query = new ChatDirectoryQuery("");
        ConversationRow first = group(4, 6);
        query.apply(CONVERSATIONS, true, List.of(first, group(8, 12)), "a+1=");
        ConversationRow updated = group(8, 2);
        ConversationRow last = group(3, 0);
        query.apply(CONVERSATIONS, false, List.of(updated, last), null);
        assertEquals(List.of(first, updated, last), query.snapshot());
        assertFalse(query.hasMore());
    }

    @Test
    public void returningFromGroupUpdatesOnlyItsRowAndPreservesAllCursors() {
        ChatDirectoryQuery query = new ChatDirectoryQuery("Study");
        ConversationRow person = new ConversationRow(USERS, ConversationRow.Type.DIRECT,
                7, 0, "Study", "", "", 0);
        ConversationRow first = group(4, 6);
        query.apply(CONVERSATIONS, true, List.of(first), "page2");
        query.apply(USERS, true, List.of(person), "34");
        query.apply(CONVERSATIONS, false, List.of(group(7, 8)), "page3");
        ConversationRow read = group(7, 0);
        query.updateConversation(7, read);
        assertEquals(List.of(first, person, read), query.snapshot());
        assertEquals("page3", query.cursor(CONVERSATIONS, false));
        assertEquals("34", query.cursor(USERS, false));
        query.updateConversation(7, null);
        assertEquals(List.of(first, person), query.snapshot());
        assertFalse(query.containsConversation(7));
    }

    @Test
    public void firstPageReplacesStaleRowsAndCancelledResponsesCannotRestoreThem() {
        ChatDirectoryQuery query = new ChatDirectoryQuery("");
        query.apply(CONVERSATIONS, true, List.of(group(9, 10)), "before");
        ConversationRow latest = group(11, 2);
        query.apply(CONVERSATIONS, true, List.of(latest), "new");
        query.cancel();
        query.apply(CONVERSATIONS, false, List.of(group(9, 1)), null);
        query.updateConversation(11, group(11, 0));
        assertEquals(List.of(latest), query.snapshot());
        assertFalse(query.hasMore());
    }

    @Test
    public void refreshingScrolledResultsReplacesUnreadWithoutMovingRowsOrAdvancingCursors() {
        ChatDirectoryQuery query = new ChatDirectoryQuery("Study");
        ConversationRow first = group(1, 6);
        ConversationRow person = new ConversationRow(USERS, ConversationRow.Type.DIRECT,
                7, 0, "Study", "", "", 0);
        query.apply(CONVERSATIONS, true, List.of(first), "opaque+==");
        query.apply(USERS, true, List.of(person), "person");
        query.apply(CONVERSATIONS, false, List.of(group(7, 8)), "next");
        ConversationRow updated = group(7, 9);
        query.refreshWindow(List.of(updated, group(99, 2)));
        query.refreshWindow(List.of(updated));
        assertEquals(List.of(first, person, updated), query.snapshot());
        assertNull(query.pageStart(1));
        assertEquals("opaque+==", query.pageStart(7));
        assertEquals("next", query.cursor(CONVERSATIONS, false));
        assertEquals("person", query.cursor(USERS, false));
        ConversationRow read = group(7, 0);
        query.refreshWindow(List.of(read));
        query.cancel();
        query.refreshWindow(List.of(updated));
        assertEquals(List.of(first, person, read), query.snapshot());
    }

    @Test
    public void summariesReplaceCountsOnceAndOnlyServerSearchCanChangeMembership() {
        ChatDirectoryQuery query = new ChatDirectoryQuery("Study");
        ConversationRow person = new ConversationRow(USERS, ConversationRow.Type.DIRECT,
                7, 0, "Study", "", "", 0);
        query.apply(USERS, true, List.of(person), "users");
        query.apply(CONVERSATIONS, true, List.of(group(7, 3), group(8, 6)), "more");
        ConversationRow newest = group(7, 4);
        assertTrue(query.applySummary(newest));
        assertFalse(query.applySummary(group(7, 4)));
        assertFalse(query.applySummary(group(9, 2)));
        assertFalse(query.applySummary(new ConversationRow(CONVERSATIONS,
                ConversationRow.Type.GROUP, 7, 0, "Other", "", "", 5)));
        assertEquals(newest, query.snapshot().get(1));
        ConversationRow joined = group(9, 2);
        query.refreshComplete(List.of(newest, joined));
        assertEquals(List.of(person, newest, joined), query.snapshot());
        assertEquals("users", query.cursor(USERS, false));
        assertNull(query.cursor(CONVERSATIONS, false));
        query.cancel();
        assertFalse(query.applySummary(group(7, 10)));
        query.refreshComplete(List.of());
        assertEquals(List.of(person, newest, joined), query.snapshot());
    }

    @Test
    public void resettingDirectoryDropsOldRefreshBoundaries() {
        ChatDirectoryQuery query = new ChatDirectoryQuery("");
        query.apply(CONVERSATIONS, true, List.of(group(1, 0)), "page2");
        query.apply(CONVERSATIONS, false, List.of(group(2, 4)), null);
        assertEquals("page2", query.pageStart(2));
        query.apply(CONVERSATIONS, true, List.of(group(2, 0)), null);
        assertNull(query.pageStart(2));
        assertFalse(query.containsConversation(1));
    }

    @Test
    public void blankSearchOnlyLoadsConversations() {
        ChatDirectoryQuery query = new ChatDirectoryQuery("   ");
        assertTrue(query.shouldFetch(CONVERSATIONS, true));
        assertFalse(query.shouldFetch(USERS, true));
        assertFalse(query.shouldFetch(MESSAGES, true));
    }

    @Test
    public void changingKeywordStopsRemainingRequestsAndStartsWithoutCursors() {
        ChatDirectoryQuery old = new ChatDirectoryQuery("An");
        old.advance(CONVERSATIONS, "old", true);
        old.cancel();
        assertFalse(old.shouldFetch(USERS, true));
        assertFalse(old.shouldFetch(MESSAGES, true));
        assertFalse(old.hasMore());
        ChatDirectoryQuery next = new ChatDirectoryQuery("  Anh  ");
        assertEquals("Anh", next.keyword);
        assertFalse(next.hasMore());
        assertNull(next.cursor(CONVERSATIONS, false));
        assertTrue(next.shouldFetch(CONVERSATIONS, true));
    }

    @Test
    public void eachSourceUsesItsOwnOpaqueCursor() {
        ChatDirectoryQuery query = new ChatDirectoryQuery("An");
        query.advance(CONVERSATIONS, "opaque+==", true);
        query.advance(USERS, "123", true);
        query.advance(MESSAGES, null, true);
        assertEquals("opaque+==", query.cursor(CONVERSATIONS, false));
        assertEquals("123", query.cursor(USERS, false));
        assertFalse(query.shouldFetch(MESSAGES, false));
        query.advance(USERS, null, false);
        assertTrue(query.hasMore());
        assertFalse(query.shouldFetch(USERS, false));
    }

    @Test
    public void repeatedCursorStopsPaginationButNotFirstPageRefresh() {
        ChatDirectoryQuery query = new ChatDirectoryQuery("");
        query.advance(CONVERSATIONS, "abc", true);
        assertNull(query.cursor(CONVERSATIONS, true));
        query.advance(CONVERSATIONS, "abc", true);
        assertTrue(query.hasMore());
        query.advance(CONVERSATIONS, "abc", false);
        assertFalse(query.hasMore());
        assertTrue(query.shouldFetch(CONVERSATIONS, true));
    }
}
