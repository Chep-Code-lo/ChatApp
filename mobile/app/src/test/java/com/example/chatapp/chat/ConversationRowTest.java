package com.example.chatapp.chat;

import static com.example.chatapp.chat.ChatDirectoryQuery.Source.CONVERSATIONS;
import static com.example.chatapp.chat.ChatDirectoryQuery.Source.MESSAGES;
import static com.example.chatapp.chat.ChatDirectoryQuery.Source.USERS;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import com.example.chatapp.chat.ChatDirectoryQuery.Source;
import org.junit.Test;

public class ConversationRowTest {
    private ConversationRow row(Source source, long anchor, long unread) {
        return new ConversationRow(source, ConversationRow.Type.DIRECT, 42, anchor, "An", "Hi", "12:00", unread);
    }

    @Test
    public void distinguishesUsersConversationsAndMessageAnchors() {
        assertNotEquals(row(USERS, 0, 0).key, row(CONVERSATIONS, 0, 0).key);
        assertNotEquals(row(MESSAGES, 10, 0).key, row(MESSAGES, 11, 0).key);
    }

    @Test
    public void unreadChangeKeepsIdentityButChangesContent() {
        ConversationRow before = row(CONVERSATIONS, 0, 3);
        ConversationRow after = row(CONVERSATIONS, 0, 0);
        assertEquals(before.key, after.key);
        assertFalse(before.sameContent(after));
        assertTrue(after.sameContent(row(CONVERSATIONS, 0, 0)));
    }

    @Test
    public void avatarChangeRebindsWithoutChangingConversationIdentity() {
        ConversationRow before = row(CONVERSATIONS, 0, 0);
        ConversationRow after = new ConversationRow(CONVERSATIONS, ConversationRow.Type.DIRECT,
                42, 0, "An", "Hi", "12:00", 0, 51);
        assertEquals(before.key, after.key);
        assertFalse(before.sameContent(after));
    }

    @Test
    public void previewChangesRefreshTheSameConversation() {
        ConversationRow before = row(CONVERSATIONS, 0, 1);
        ConversationRow after = new ConversationRow(CONVERSATIONS, ConversationRow.Type.DIRECT,
                42, 0, "An", "Bye", "12:00", 1);
        assertEquals(before.key, after.key);
        assertFalse(before.sameContent(after));
    }

    @Test
    public void groupRebindsAvatarAndKeepsItsUnreadCount() {
        ConversationRow direct = row(CONVERSATIONS, 0, 104);
        ConversationRow group = new ConversationRow(CONVERSATIONS, ConversationRow.Type.GROUP,
                42, 0, "An", "Hi", "12:00", 104);
        assertEquals(direct.key, group.key);
        assertFalse(direct.sameContent(group));
        assertEquals("99+", group.badge());
        assertEquals(104, group.unread);
    }

    @Test
    public void onlyConversationsShowPositiveCountsAndPreserveExactTotals() {
        assertEquals("", row(MESSAGES, 1, 4).badge());
        assertEquals("", row(USERS, 0, 4).badge());
        assertEquals("", row(CONVERSATIONS, 0, -1).badge());
        assertEquals("99", row(CONVERSATIONS, 0, 99).badge());
        ConversationRow many = row(CONVERSATIONS, 0, 101);
        assertEquals("99+", many.badge());
        assertEquals(101, many.unread);
    }
}
