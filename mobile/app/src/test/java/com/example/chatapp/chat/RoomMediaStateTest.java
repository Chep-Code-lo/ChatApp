package com.example.chatapp.chat;

import static org.junit.Assert.*;
import org.junit.Test;

public class RoomMediaStateTest {
    @Test public void lossOfLastLinkStartsGracePeriodAndRecoveryCancelsIt() {
        RoomMediaState links = new RoomMediaState();
        links.connected(2);
        links.connected(3);
        assertTrue(links.failed(2));
        assertFalse(links.failed(2));
        assertFalse(links.lostAll());
        assertTrue(links.failed(3));
        assertTrue(links.lostAll());
        links.connected(2);
        assertFalse(links.lostAll());
        links.remove(2);
        assertTrue(links.lostAll());
        links.remove(3);
        assertFalse(links.lostAll());
    }
}
