package com.example.chatapp.group.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import org.hibernate.annotations.CreationTimestamp;

@Entity @Table(name = "messages")
public class GroupMessage {
    public enum Type { TEXT, IMAGE, VIDEO, FILE, VOICE }
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @Column(name = "conversation_id", nullable = false) private Long conversationId;
    @Column(name = "sender_id", nullable = false) private Long senderId;
    @Column(name = "client_message_id", nullable = false, length = 36) private String clientMessageId;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private Type type = Type.TEXT;
    @Column(name = "original_text") private String originalText;
    @CreationTimestamp @Column(name = "created_at", nullable = false, updatable = false) private LocalDateTime createdAt;
    protected GroupMessage() { }
    public GroupMessage(Long conversationId, Long senderId, String clientMessageId, String text) {
        this.conversationId = conversationId; this.senderId = senderId; this.clientMessageId = clientMessageId; this.originalText = text;
    }
    public Long getId() { return id; }
    public Long getConversationId() { return conversationId; }
    public Long getSenderId() { return senderId; }
    public String getClientMessageId() { return clientMessageId; }
    public Type getType() { return type; }
    public String getOriginalText() { return originalText; }
    public LocalDateTime getCreatedAt() { return createdAt; }
}
