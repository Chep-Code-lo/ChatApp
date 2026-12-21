package com.example.chatapp.core.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

public class FriendPhoneTest {
    @Test public void acceptsLocalAndInternationalFormats() {
        for (String phone : List.of("0901234567", "090 123 4567", "+84901234567", "+84 (90) 123-4567",
                "024.1234.5678", "+1 202 555 0123")) {
            assertTrue(phone, FriendPhone.isComplete(phone));
        }
    }

    @Test public void rejectsNamesMixedTextAndPartialNumbers() {
        assertFalse(FriendPhone.isComplete(null));
        for (String input : List.of("", "Lan", "Lan 0901234567", "09012", "0901234567%", "0000000000",
                "0901234567@user", "+840", "++84901234567", "+1234567890123456")) {
            assertFalse(input, FriendPhone.isComplete(input));
        }
    }
}
