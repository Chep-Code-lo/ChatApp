package com.example.chatapp.chat.dto;

import com.example.chatapp.chat.dto.ChatMessageDto.Message;
import java.time.Instant;
import java.util.List;

public final class ConversationDto {
    private ConversationDto() {}

    public record Direct(Long userId) {}
    public record Read(long lastReadMessageId) {}
    public record ReadReceipt(String conversationId, String userId, String lastReadMessageId, Instant readAt) {}

    public record Summary(String conversationId, String type, String name, String avatarFileId,
                          Message lastMessage, long unreadCount, Instant updatedAt) {}

    public record Member(String userId, String displayName, String avatarFileId, String lastReadMessageId) {}

    public record Detail(String conversationId, String type, String name, String avatarFileId,
                         Message lastMessage, long unreadCount, Instant updatedAt, List<Member> members,
                         String unreadToken) {
        public Detail(String conversationId, String type, String name, String avatarFileId,
                      Message lastMessage, long unreadCount, Instant updatedAt, List<Member> members) {
            this(conversationId, type, name, avatarFileId, lastMessage, unreadCount, updatedAt, members, null);
        }

        public Detail(Summary view, List<Member> members) {
            this(view, members, null);
        }

        public Detail(Summary view, List<Member> members, String unreadToken) {
            this(view.conversationId(), view.type(), view.name(), view.avatarFileId(), view.lastMessage(),
                    view.unreadCount(), view.updatedAt(), List.copyOf(members), unreadToken);
        }
    }

    public record Opened(Detail conversation, boolean created) {}

    public record History(List<Message> items, String nextCursor, boolean hasMore, String syncCursor) {
        public History {
            items = List.copyOf(items);
            hasMore = nextCursor != null;
        }
    }
}
