package com.enterprise.ai.control.aicoding.application;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import org.springframework.jdbc.core.ConnectionCallback;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProjectOnboardingCreationLockTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ProjectOnboardingCreationLock lock = new ProjectOnboardingCreationLock(jdbc);

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) TransactionSynchronizationManager.clearSynchronization();
    }

    @Test
    void reentrantAdmissionReleasesOnlyOnceAfterTransactionCompletion() {
        TransactionSynchronizationManager.initSynchronization();
        when(jdbc.execute(any(ConnectionCallback.class))).thenReturn(true);
        lock.acquire("My-Project");
        lock.acquire("my-project");
        verify(jdbc, times(1)).execute(any(ConnectionCallback.class));
        TransactionSynchronizationManager.getSynchronizations().forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
        verify(jdbc, times(2)).execute(any(ConnectionCallback.class));
    }

    @Test
    void competingAdmissionReturnsConflict() {
        TransactionSynchronizationManager.initSynchronization();
        when(jdbc.execute(any(ConnectionCallback.class))).thenReturn(false);
        ResponseStatusException failure = assertThrows(ResponseStatusException.class, () -> lock.acquire("project"));
        assertEquals(409, failure.getStatusCode().value());
    }
}
