package com.example.chatapp.translation.repository;

import com.example.chatapp.translation.dto.TranslationDto.Translation;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class TranslationRepository {
    private final JdbcClient jdbc;

    public record Source(String type, String originalText, boolean supported, Translation cached) {}

    public Optional<Source> findVisible(long userId, long messageId, String target) {
        return jdbc.sql("""
                SELECT m.type, m.original_text, l.code, t.source_language, t.translated_text
                FROM messages m
                JOIN conversation_members cm ON cm.conversation_id=m.conversation_id
                    AND cm.user_id=:userId AND cm.left_at IS NULL
                LEFT JOIN languages l ON l.code=:target
                LEFT JOIN message_translations t ON t.message_id=m.id AND t.target_language=l.code
                WHERE m.id=:messageId
                """)
                .param("userId", userId).param("messageId", messageId).param("target", target)
                .query((rs, row) -> {
                    String translated = rs.getString("translated_text");
                    Translation cached = translated == null ? null : new Translation(
                            Long.toString(messageId), target, rs.getString("source_language"), translated);
                    return new Source(rs.getString("type"), rs.getString("original_text"),
                            rs.getString("code") != null, cached);
                }).optional();
    }

    // Recheck membership after the network call. A competing writer must not overwrite the winner.
    public void saveIfVisible(long userId, long messageId, String target, String source,
                              String translated, String provider) {
        jdbc.sql("""
                INSERT INTO message_translations
                    (message_id, target_language, source_language, translated_text, provider)
                SELECT m.id, :target, :source, :translated, :provider
                FROM messages m
                JOIN conversation_members cm ON cm.conversation_id=m.conversation_id
                    AND cm.user_id=:userId AND cm.left_at IS NULL
                WHERE m.id=:messageId AND m.type='TEXT'
                ON DUPLICATE KEY UPDATE id=message_translations.id
                """)
                .param("userId", userId).param("messageId", messageId).param("target", target)
                .param("source", source).param("translated", translated).param("provider", provider)
                .update();
    }
}
