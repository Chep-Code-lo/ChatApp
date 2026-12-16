package com.example.chatapp.auth.service;

import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.chatapp.auth.repository.AuthSessionRepository;
import com.example.chatapp.user.entity.UserStatus;
import com.example.chatapp.user.repository.UserRepository;

@Component
public class DisabledSessionCleanup {
    private final AuthSessionRepository sessions;
    private final UserRepository users;
    private final SessionService service;
    private final TransactionTemplate transaction;

    public DisabledSessionCleanup(AuthSessionRepository sessions, UserRepository users,
                                  SessionService service, PlatformTransactionManager manager) {
        this.sessions = sessions;
        this.users = users;
        this.service = service;
        this.transaction = new TransactionTemplate(manager);
    }

    // Covers status changes made outside the application. One transaction per account.
    @Scheduled(fixedDelayString = "${auth.disabled.cleanup-delay:PT5S}")
    public void cleanUp() {
        for (long id : sessions.disabledOwnersWithSessions(PageRequest.of(0, 100))) {
            transaction.executeWithoutResult(status -> users.findWithLockById(id)
                    .filter(user -> user.getStatus() == UserStatus.DISABLED)
                    .ifPresent(user -> service.revokeAll(id)));
        }
    }
}
