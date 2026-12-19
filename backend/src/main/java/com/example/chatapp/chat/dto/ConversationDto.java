package com.example.chatapp.chat.dto;

<<<<<<< HEAD
import java.time.Instant;
=======
import com.example.chatapp.chat.dto.ChatMessageDto.Message;
import java.time.Instant;
import java.util.List;
>>>>>>> main

public final class ConversationDto {
    private ConversationDto() {}

<<<<<<< HEAD
    public record Direct(Long userId) {}

    public record Summary(String conversationId, String type, String name, String avatarFileId,
                          ChatMessageDto.Message lastMessage, long unreadCount, Instant updatedAt) {}

    public record Opened(Summary conversation, boolean created) {}
=======
    public record Direct(long userId) {}
    public record Read(long lastReadMessageId) {}
    public record ReadReceipt(String conversationId, String userId, String lastReadMessageId, Instant readAt) {}

    public record Summary(String conversationId, String type, String name, String avatarFileId,
                          Message lastMessage, long unreadCount, Instant updatedAt) {}

    public record Member(String userId, String displayName, String avatarFileId, String lastReadMessageId) {}

    public record Detail(String conversationId, String type, String name, String avatarFileId,
                         Message lastMessage, long unreadCount, Instant updatedAt, List<Member> members) {
        public Detail(Summary view, List<Member> members) {
            this(view.conversationId(), view.type(), view.name(), view.avatarFileId(), view.lastMessage(),
                    view.unreadCount(), view.updatedAt(), List.copyOf(members));
        }
    }

    public record Opened(Detail conversation, boolean created) {}

    public record History(List<Message> items, String nextCursor, boolean hasMore, String syncCursor) {
        public History {
            items = List.copyOf(items);
            hasMore = nextCursor != null;
        }
    }
>>>>>>> main
}
