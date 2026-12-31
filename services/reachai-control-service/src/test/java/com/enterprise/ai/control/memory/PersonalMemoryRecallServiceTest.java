package com.enterprise.ai.control.memory;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PersonalMemoryRecallServiceTest {
    private final PersonalMemoryIdentityResolver.PersonalMemoryPrincipal owner =
            new PersonalMemoryIdentityResolver.PersonalMemoryPrincipal("default", "42", 42L, "reader", "s1");
    private final PersonalMemorySharedQueryService sharedQuery = mock(PersonalMemorySharedQueryService.class);


    @Test
    void buildsBoundedPayloadFromCanonicalQuery() {
        PersonalMemoryService memoryService = mock(PersonalMemoryService.class);
        when(sharedQuery.query(org.mockito.ArgumentMatchers.eq(owner), any()))
                .thenReturn(new PersonalMemorySharedQueryService.SharedResult(
                List.of(new PersonalMemorySharedQueryService.SharedHit(owner, null,
                        new PersonalMemoryService.QueryHit(1L, "PREFERENCE", "语言",
                        "默认使用中文", 4.25, LocalDateTime.now(), null, "r1", null))),
                6, false, false));
        PersonalMemoryRecallService recall = new PersonalMemoryRecallService(memoryService, sharedQuery, 8, 6000);

        Map<String, Object> payload = recall.recall(owner,
                Map.of("agentId", "a1", "sessionId", "s1", "message", "用什么语言回答"));

        assertEquals("reachai-personal-memory-context-v1", payload.get("schema"));
        assertEquals(1, ((List<?>) payload.get("memories")).size());
        assertEquals("默认使用中文", ((Map<?, ?>) ((List<?>) payload.get("memories")).get(0)).get("content"));
    }

    @Test
    void degradesOnRecallFailure() {
        PersonalMemoryService memoryService = mock(PersonalMemoryService.class);
        PersonalMemoryRecallService recall = new PersonalMemoryRecallService(memoryService, sharedQuery, 8, 6000);

        when(sharedQuery.query(any(), any())).thenThrow(new IllegalStateException("sharing unavailable"));
        when(memoryService.query(any(), any())).thenThrow(new IllegalStateException("db unavailable"));
        assertTrue(recall.recall(owner, Map.of("message", "hello")).isEmpty());
    }

    @Test
    void ignoresMissingOwnerAndObsoleteMessageFields() {
        PersonalMemoryService memoryService = mock(PersonalMemoryService.class);
        PersonalMemoryRecallService recall = new PersonalMemoryRecallService(memoryService, sharedQuery, 8, 6000);

        assertFalse(recall.recall(owner, Map.of()).containsKey("memories"));
        assertTrue(recall.recall(null, Map.of("message", "x")).isEmpty());
        assertTrue(recall.recall(owner, Map.of("input", "x", "userInput", "x")).isEmpty());
        org.mockito.Mockito.verifyNoInteractions(memoryService, sharedQuery);
    }

    @Test
    void sharedRecallFailureFallsBackToOnlyTheAuthenticatedOwnersMemory() {
        var memoryService = mock(PersonalMemoryService.class);
        var shared = mock(PersonalMemorySharedQueryService.class);
        var owner = PersonalMemoryIdentityResolver.PersonalMemoryPrincipal.business("tenant", "42", "erp");
        when(shared.query(any(), any())).thenThrow(new IllegalStateException("unavailable"));
        when(memoryService.query(any(), any())).thenReturn(new PersonalMemoryService.QueryResult(
                List.of(new PersonalMemoryService.QueryHit(1L, "NOTE", null, "本人记忆", 1, null, null, "r1", null)),
                1, 4, 6000, false));
        var recall = new PersonalMemoryRecallService(memoryService, shared, 8, 6000);
        assertTrue(recall.recall(owner, Map.of("message", "记忆")).toString().contains("本人记忆"));
        verify(memoryService).query(org.mockito.ArgumentMatchers.eq(owner), any());
    }
}
