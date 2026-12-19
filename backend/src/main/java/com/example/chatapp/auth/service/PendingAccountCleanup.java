package com.example.chatapp.auth.service;

import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.example.chatapp.user.repository.UserRepository;

@Component
@EnableScheduling
public class PendingAccountCleanup {
    private static final int BATCH_SIZE = 100;
    private final UserRepository users;

    public PendingAccountCleanup(UserRepository users) {
        this.users = users;
    }

    @Scheduled(fixedDelayString = "${auth.pending.cleanup-delay:PT1M}")
    @Transactional
    public void cleanUp() {
        users.deleteExpiredPendingBatch(BATCH_SIZE);
    }
}
