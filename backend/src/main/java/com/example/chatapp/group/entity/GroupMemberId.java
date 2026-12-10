package com.example.chatapp.group.entity;

import java.io.Serializable;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

@Embeddable
public record GroupMemberId(@Column(name = "conversation_id") Long conversationId,
                            @Column(name = "user_id") Long userId) implements Serializable { }
