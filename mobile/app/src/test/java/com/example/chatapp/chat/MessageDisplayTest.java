package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;

import java.time.ZoneId;
import java.util.List;
import org.junit.Test;

public class MessageDisplayTest {
    @Test public void messageDayUsesLocalMidnightAndSkipsInvalidDates() {
        ZoneId local = ZoneId.of("Asia/Ho_Chi_Minh");
        assertEquals("2026-12-21", MessageDisplay.day("2026-12-20T17:00:00Z", local));
        assertEquals("2026-12-20", MessageDisplay.day("2026-12-20T16:59:59", local));
        assertEquals("", MessageDisplay.day("invalid", local));
        assertEquals("", MessageDisplay.day(null, local));
    }

    @Test public void missingVoiceDurationDoesNotInventZeroSeconds() {
        for (Object raw : new Object[]{null, 0, -1L, "1000", 1.75, new Object()}) {
            assertEquals("Voice", MessageDisplay.voice("Voice", raw));
        }
        assertEquals("0:00", MessageDisplay.duration(0));
    }

    @Test public void validDurationsIncludeSubsecondClips() {
        assertEquals("Voice · < 0:01", MessageDisplay.voice("Voice", 820));
        assertEquals("Voice · 1:02", MessageDisplay.voice("Voice", 62_120L));
        assertEquals("Voice · 5:00", MessageDisplay.voice("Voice", 300_000));
    }

    @Test public void missedAndUnfinishedCallsHaveNoDuration() {
        assertEquals("", MessageDisplay.callDuration(0, false, true));
        assertEquals("", MessageDisplay.callDuration(0, true, false));
        assertEquals("", MessageDisplay.callDuration(null, true, true));
        assertEquals("", MessageDisplay.callDuration(-1L, true, true));
        assertEquals("0:00", MessageDisplay.callDuration(0, true, true));
        assertEquals("2:03", MessageDisplay.callDuration(123L, true, true));
    }

    @Test public void fileNamesRespectOrderAndKeepCaption() {
        var names = List.of("one.pdf", "two.pdf");
        assertEquals("Docs\none.pdf\ntwo.pdf", MessageDisplay.media("Docs", "File", names, false));
        assertEquals("Docs", MessageDisplay.media("Docs", "File", names, true));
        assertEquals("one.pdf, two.pdf", MessageDisplay.media("", "File", names, true));
        assertEquals("one.pdf", MessageDisplay.media("one.pdf", "File", List.of("one.pdf"), false));
    }

    @Test public void unknownNamesFallBackToCaptionOrKind() {
        assertEquals("Image", MessageDisplay.media("", "Image", List.of(), true));
        assertEquals("Photo", MessageDisplay.media("Photo", "Image", List.of(), false));
    }

    @Test public void directAndSharedTimestampsRepresentTheSameInstant() {
        ZoneId zone = ZoneId.of("Asia/Bangkok");
        assertEquals("01:15", MessageDisplay.time("2026-12-17T18:15:45.123", zone));
        assertEquals("01:15", MessageDisplay.time("2026-12-17T18:15:45Z", zone));
        assertEquals("01:15", MessageDisplay.time("2026-12-18T01:15:45+07:00", zone));
        assertEquals("18:15", MessageDisplay.time("2026-12-18T01:15:45+07:00", ZoneId.of("UTC")));
        assertEquals("2026-12-18 01:15:45", MessageDisplay.dateTime("2026-12-17T18:15:45.123", zone));
    }

    @Test public void missingOrInvalidTimeIsHidden() {
        for (String raw : new String[]{null, "", "null", "2026-13-11T10:51:02Z", "invalid date and time"}) {
            assertEquals("", MessageDisplay.time(raw, ZoneId.of("UTC")));
        }
    }
}
