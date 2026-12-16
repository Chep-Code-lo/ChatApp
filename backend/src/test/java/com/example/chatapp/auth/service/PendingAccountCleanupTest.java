package com.example.chatapp.auth.service;

import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;

import com.example.chatapp.user.repository.UserRepository;

class PendingAccountCleanupTest {
    private final UserRepository users = mock(UserRepository.class);
    private final PendingAccountCleanup cleanup = new PendingAccountCleanup(users);

    @Test
    void stopsAfterOneFullBatchToReleaseLocks() {
        when(users.deleteExpiredPendingBatch(100)).thenReturn(100);
        cleanup.cleanUp();
        verify(users).deleteExpiredPendingBatch(100);
        verifyNoMoreInteractions(users);
    }

    @Test
    void emptyBatchDoesNotPreventNextRun() {
        when(users.deleteExpiredPendingBatch(100)).thenReturn(0, 1);
        cleanup.cleanUp();
        cleanup.cleanUp();
        verify(users, times(2)).deleteExpiredPendingBatch(100);
        verifyNoMoreInteractions(users);
    }
}
