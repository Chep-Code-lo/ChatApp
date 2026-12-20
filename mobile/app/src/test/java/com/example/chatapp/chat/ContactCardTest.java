package com.example.chatapp.chat;

import org.junit.Test;
import static org.junit.Assert.*;

public class ContactCardTest {
    @Test public void contactHasANameAndDoesNotOfferTextTranslation() {
        MessageRow card = new MessageRow(5, false, "Minh", ContactCard.encode(6, "David"), "", false);
        assertEquals("David", card.contact.name);
        assertEquals(6, card.contact.id);
        assertFalse(card.textMessage);
        MessageRow text = new MessageRow(6, true, "Minh", "QALL · David", "", false);
        assertNull(text.contact);
        assertTrue(text.textMessage);
    }

    @Test public void onlyExactInternalCardsCanNavigate() {
        long id = 9007199254740993L;
        assertEquals(id, ContactCard.user(ContactCard.encode(id, "An\nBình")));
        assertEquals(0, ContactCard.user("qall://user/9"));
        assertEquals(0, ContactCard.user("QALL · An\nqall://user/0"));
        assertEquals(0, ContactCard.user("QALL · An\nqall://user/9223372036854775808"));
        assertEquals(0, ContactCard.user("QALL · An\nqall://user/3?url=https://example.invalid"));
    }
}
