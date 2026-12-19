package com.example.chatapp.group;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

public class GroupNameEditorTest {
    @Test public void rejectsBlankNames() {
        assertFalse(GroupNameEditor.valid(""));
        assertFalse(GroupNameEditor.valid(" \t "));
        assertTrue(GroupNameEditor.valid("Nhóm học tập"));
    }

    @Test public void usesBackendStringLengthLimit() {
        assertTrue(GroupNameEditor.valid("a".repeat(100)));
        assertFalse(GroupNameEditor.valid("a".repeat(101)));
        assertTrue(GroupNameEditor.valid("a".repeat(98) + "🌱"));
        assertFalse(GroupNameEditor.valid("a".repeat(99) + "🌱"));
    }
}
