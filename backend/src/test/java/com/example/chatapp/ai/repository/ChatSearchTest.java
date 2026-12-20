package com.example.chatapp.ai.repository;

import com.example.chatapp.ai.repository.AiContextRepository.Line;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ChatSearchTest {
    private static final Instant NOW = Instant.parse("2026-12-20T18:00:00Z");

    @Test
    void foldsAccentsPreservesEvidenceMatchesAndDeduplicates() {
        var plan = ChatSearch.parse("Hạn nộp đồ án ngày nào?", NOW);
        var candidate = new Line(1, 1, 2, "An", "Deadline 25/12", NOW, null);
        var latest = new Line(2, 1, 2, "An", "Deadline 25/12", NOW, null);
        var unrelated = new Line(3, 1, 2, "An", "Có ai đi ăn không?", NOW, null);
        assertEquals(List.of(latest), plan.rank(List.of(candidate, latest, unrelated)));
        assertTrue(ChatSearch.parse("sao Hỏa", NOW).rank(List.of(unrelated)).isEmpty());
    }

    @Test
    void localDayIsNotUtcAndPersonalQuestionsSelectViewer() {
        var query = ChatSearch.parse("What did I do yesterday?", NOW);
        assertTrue(query.personal());
        assertEquals(Instant.parse("2026-12-19T17:00:00Z"), query.day());
        assertEquals(query.day(), ChatSearch.parse("Hôm qua tôi làm gì?", NOW).day());
        assertFalse(ChatSearch.parse("Đã chốt gì?", NOW).personal());
        assertTrue(ChatSearch.parse("ai ".repeat(1000), NOW).terms().isEmpty());
    }
}
