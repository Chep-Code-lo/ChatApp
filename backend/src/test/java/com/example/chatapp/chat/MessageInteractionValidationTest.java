package com.example.chatapp.chat;

import com.example.chatapp.chat.dto.MessageInteractionDto.ForwardRequest;
import com.example.chatapp.chat.dto.MessageInteractionDto.ReactionRequest;
import com.example.chatapp.common.exception.ApiException;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MessageInteractionValidationTest {
    @Test
    void acceptsExactlyOneEmojiIncludingComposedSequences() {
        for (String emoji : List.of("👍", "❤️", "👍🏽", "👨‍👩‍👧‍👦", "🏳️‍🌈", "🇻🇳", "1️⃣", "👩🏽‍💻")) {
            assertThat(new ReactionRequest(emoji).emoji()).isEqualTo(emoji);
        }
        for (String value : Arrays.asList(null, "", " ", "A", "#", "3", "🇻", "🏽", "👍👍", "❤a",
                "🍑🏽", "👍‍", "👍🏻🏻", "😄\n", "❤️".repeat(33))) {
            assertThatThrownBy(() -> new ReactionRequest(value)).as("invalid emoji %s", value)
                    .isInstanceOf(ApiException.class);
        }
    }

    @Test
    void rejectsMissingDuplicateOrUnsafeDestinationIdsAndMoreThanFiveTargets() {
        UUID key = UUID.randomUUID();
        assertThat(new ForwardRequest(key, List.of("5", "4", "3", "2", "1")).conversationIds()).hasSize(5);
        assertThatThrownBy(() -> new ForwardRequest(null, List.of("1"))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> new ForwardRequest(key, null)).isInstanceOf(ApiException.class);
        for (List<String> targets : List.of(List.<String>of(), Arrays.asList("1", null),
                List.of("1", "2", "3", "4", "5", "6"), List.of("1", "1"), List.of("00"), List.of("0"),
                List.of("-1"), List.of("1.0"), List.of("9223372036854775808"))) {
            assertThatThrownBy(() -> new ForwardRequest(key, targets)).isInstanceOf(ApiException.class);
        }
    }
}
