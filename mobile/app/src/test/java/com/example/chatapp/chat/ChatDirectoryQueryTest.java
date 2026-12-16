package com.example.chatapp.chat;

import static com.example.chatapp.chat.ChatDirectoryQuery.Source.CONVERSATIONS;
import static com.example.chatapp.chat.ChatDirectoryQuery.Source.MESSAGES;
import static com.example.chatapp.chat.ChatDirectoryQuery.Source.USERS;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ChatDirectoryQueryTest {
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
