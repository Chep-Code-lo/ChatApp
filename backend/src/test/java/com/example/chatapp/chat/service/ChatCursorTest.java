package com.example.chatapp.chat.service;

import com.example.chatapp.chat.service.ChatCursor.Direction;
import com.example.chatapp.chat.service.ChatCursor.Position;
import com.example.chatapp.chat.service.ChatCursor.Scope;
import com.example.chatapp.common.exception.ApiException;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChatCursorTest {
    private final ChatCursor codec = new ChatCursor("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");

    @Test
    void onlyTheOriginalQueryCanResumeAtTheSignedPosition() {
        var original = new Scope(123, 10, Direction.SEARCH, "chào bạn");
        String cursor = codec.encode(original, 76, 456);
        assertThat(codec.decode(original, cursor)).isEqualTo(new Position(76, 456));
        assertThat(codec.decode(original, null)).isNull();
        for (var changed : List.of(new Scope(120, 10, Direction.SEARCH, "chào bạn"),
                new Scope(123, 11, Direction.SEARCH, "chào bạn"),
                new Scope(123, 10, Direction.AFTER, "chào bạn"),
                new Scope(123, 10, Direction.SEARCH, "chào"))) {
            assertThatThrownBy(() -> codec.decode(changed, cursor)).isInstanceOf(ApiException.class);
        }
        for (String invalid : List.of("", "abc", "B" + cursor.substring(1), "?".repeat(64), "=".repeat(64))) {
            assertThatThrownBy(() -> codec.decode(original, invalid)).isInstanceOf(ApiException.class);
        }
    }
}
