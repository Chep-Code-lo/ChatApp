package com.example.chatapp.chat.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "direct_conversations")
public class DirectConversation {
    @Id
    @Column(name = "conversation_id")
    private Long id;

    @Column(name = "user_low", nullable = false, updatable = false)
    private Long userLow;

    @Column(name = "user_high", nullable = false, updatable = false)
    private Long userHigh;

    protected DirectConversation() {}

    public Long getId() {
        return id;
    }
}
