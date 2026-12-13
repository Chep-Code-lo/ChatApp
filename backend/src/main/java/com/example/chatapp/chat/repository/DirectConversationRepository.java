package com.example.chatapp.chat.repository;

import com.example.chatapp.chat.entity.DirectConversation;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DirectConversationRepository extends JpaRepository<DirectConversation, Long> {
    Optional<DirectConversation> findByUserLowAndUserHigh(long userLow, long userHigh);
}
