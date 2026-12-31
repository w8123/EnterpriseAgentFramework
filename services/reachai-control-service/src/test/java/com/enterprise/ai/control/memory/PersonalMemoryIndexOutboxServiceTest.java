package com.enterprise.ai.control.memory;

import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class PersonalMemoryIndexOutboxServiceTest {

    @BeforeAll
    static void metadata() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new Configuration(), "pm-outbox"),
                PersonalMemoryOutboxEntity.class);
    }

    @Test
    void replacesPlaceholderWithDatabaseGeneratedMonotonicVersion() throws Exception {
        PersonalMemoryOutboxMapper mapper = mock(PersonalMemoryOutboxMapper.class);
        doAnswer(invocation -> {
            PersonalMemoryOutboxEntity row = invocation.getArgument(0);
            row.setId(42L);
            return 1;
        }).when(mapper).insert(any(PersonalMemoryOutboxEntity.class));
        PersonalMemoryIndexOutboxService service = new PersonalMemoryIndexOutboxService(mapper, new ObjectMapper(), true);
        PersonalMemoryEntity item = item("长期偏好内容");

        service.enqueueUpsert(principal(), item);

        ArgumentCaptor<PersonalMemoryOutboxEntity> updated =
                ArgumentCaptor.forClass(PersonalMemoryOutboxEntity.class);
        verify(mapper).updateById(updated.capture());
        JsonNode payload = new ObjectMapper().readTree(updated.getValue().getPayloadJson());
        assertEquals(42L, payload.path("sourceVersion").asLong());
        assertEquals("personal", payload.path("scopeKey").asText());
        assertEquals(item.getRevisionKey(), payload.path("revisionKey").asText());
        assertEquals("user-1", payload.path("runtimeUserId").asText());
        assertEquals("PLATFORM", payload.path("ownerDomain").asText());
        assertEquals("长期偏好内容", payload.path("content").asText());
    }

    @Test
    void rejectsProjectionWithoutScopeOrRevisionBeforeInsert() {
        var mapper = mock(PersonalMemoryOutboxMapper.class);
        var service = new PersonalMemoryIndexOutboxService(mapper, new ObjectMapper(), true);
        var missingScope = item("内容");
        missingScope.setScopeKey(null);
        var missingRevision = item("内容");
        missingRevision.setRevisionKey(" ");
        assertThrows(IllegalArgumentException.class, () -> service.enqueueUpsert(principal(), missingScope));
        assertThrows(IllegalArgumentException.class, () -> service.enqueueUpsert(principal(), missingRevision));
        org.mockito.Mockito.verifyNoInteractions(mapper);
    }

    @Test
    void businessMemoryEventsCarryTheirVerifiedOwnerDomain() throws Exception {
        var mapper = mock(PersonalMemoryOutboxMapper.class);
        doAnswer(invocation -> { invocation.<PersonalMemoryOutboxEntity>getArgument(0).setId(42L); return 1; })
                .when(mapper).insert(any(PersonalMemoryOutboxEntity.class));
        var service = new PersonalMemoryIndexOutboxService(mapper, new ObjectMapper(), true);
        service.enqueueUpsert(PersonalMemoryPrincipal.business("default", "user-1", "erp-a"), item("内容"));
        var saved = ArgumentCaptor.forClass(PersonalMemoryOutboxEntity.class);
        verify(mapper).updateById(saved.capture());
        assertEquals("BUSINESS:erp-a", new ObjectMapper().readTree(saved.getValue().getPayloadJson()).path("ownerDomain").asText());
    }

    @Test
    void deleteEventContainsOnlyProjectionRoutingAndNeverForgottenContentOrHash() throws Exception {
        PersonalMemoryOutboxMapper mapper = mock(PersonalMemoryOutboxMapper.class);
        doAnswer(invocation -> {
            PersonalMemoryOutboxEntity row = invocation.getArgument(0);
            row.setId(43L);
            return 1;
        }).when(mapper).insert(any(PersonalMemoryOutboxEntity.class));
        PersonalMemoryIndexOutboxService service = new PersonalMemoryIndexOutboxService(mapper, new ObjectMapper(), true);

        service.enqueueDelete(principal(), 9L, null);

        ArgumentCaptor<PersonalMemoryOutboxEntity> updated =
                ArgumentCaptor.forClass(PersonalMemoryOutboxEntity.class);
        ArgumentCaptor<String> historicalReceipt = ArgumentCaptor.forClass(String.class);
        verify(mapper).updateById(updated.capture());
        verify(mapper).scrubAndSupersedePersonalMemory(
                eq("9"), historicalReceipt.capture(), any(java.time.LocalDateTime.class));
        JsonNode payload = new ObjectMapper().readTree(updated.getValue().getPayloadJson());
        assertEquals(9L, payload.path("memoryId").asLong());
        assertEquals("default", payload.path("tenantId").asText());
        assertEquals("user-1", payload.path("runtimeUserId").asText());
        assertEquals("PLATFORM", payload.path("ownerDomain").asText());
        assertEquals(43L, payload.path("sourceVersion").asLong());
        assertFalse(payload.has("deletedContentSha256"));
        assertFalse(payload.has("content"));
        assertFalse(updated.getValue().getPayloadJson().contains("原始私密内容"));

        JsonNode receipt = new ObjectMapper().readTree(historicalReceipt.getValue());
        assertEquals("reachai-personal-memory-index-erasure-receipt-v1", receipt.path("schema").asText());
        assertTrue(receipt.path("deleted").asBoolean());
        assertFalse(historicalReceipt.getValue().contains("default"));
        assertFalse(historicalReceipt.getValue().contains("user-1"));
        assertFalse(historicalReceipt.getValue().contains("9"));
        assertFalse(historicalReceipt.getValue().contains("abc123"));
        assertFalse(historicalReceipt.getValue().contains("原始私密内容"));
    }

    @Test
    void disabledUpsertsStillScrubAndDeliverDeletesOnlyForHistoricalProjections() {
        PersonalMemoryOutboxMapper mapper = mock(PersonalMemoryOutboxMapper.class);
        var service = new PersonalMemoryIndexOutboxService(mapper, new ObjectMapper(), false);
        doAnswer(call -> 1).when(mapper).scrubAndSupersedePersonalMemory(eq("9"), any(), any());
        doAnswer(call -> {
            call.<PersonalMemoryOutboxEntity>getArgument(0).setId(101L);
            return 1;
        }).when(mapper).insert(any(PersonalMemoryOutboxEntity.class));
        service.enqueueUpsert(principal(), item("仅本地"));
        assertEquals(0L, service.enqueueDelete(principal(), 8L, null));
        assertEquals(101L, service.enqueueDelete(principal(), 9L, null));
        var captured = ArgumentCaptor.forClass(PersonalMemoryOutboxEntity.class);
        verify(mapper).insert(captured.capture());
        assertEquals("PERSONAL_MEMORY_DELETE", captured.getValue().getEventType());
    }

    @Test
    void historicalErasureReceiptContainsNoOwnerMemoryOrContentIdentifiers() throws Exception {
        String receiptJson = PersonalMemoryIndexOutboxService.erasureReceipt(new ObjectMapper());
        JsonNode receipt = new ObjectMapper().readTree(receiptJson);

        assertEquals("reachai-personal-memory-index-erasure-receipt-v1", receipt.path("schema").asText());
        assertTrue(receipt.path("deleted").asBoolean());
        assertFalse(receipt.has("tenantId"));
        assertFalse(receipt.has("runtimeUserId"));
        assertFalse(receipt.has("memoryId"));
        assertFalse(receipt.has("deletedContentSha256"));
        assertFalse(receipt.has("content"));
        assertFalse(receiptJson.contains("default"));
        assertFalse(receiptJson.contains("user-1"));
        assertFalse(receiptJson.contains("abc123"));
        assertFalse(receiptJson.contains("原始私密内容"));
    }

    @Test
    void correlatedDeletePersistsOnlyBoundedMachineCorrelationId() {
        PersonalMemoryOutboxMapper mapper = mock(PersonalMemoryOutboxMapper.class);
        doAnswer(invocation -> {
            PersonalMemoryOutboxEntity row = invocation.getArgument(0);
            row.setId(44L);
            return 1;
        }).when(mapper).insert(any(PersonalMemoryOutboxEntity.class));
        PersonalMemoryIndexOutboxService service =
                new PersonalMemoryIndexOutboxService(mapper, new ObjectMapper(), true);

        long outboxId = service.enqueueDelete(principal(), 9L, "erase-request-42");

        ArgumentCaptor<PersonalMemoryOutboxEntity> inserted =
                ArgumentCaptor.forClass(PersonalMemoryOutboxEntity.class);
        verify(mapper).insert(inserted.capture());
        assertEquals(44L, outboxId);
        assertEquals("erase-request-42", inserted.getValue().getCorrelationId());
        assertFalse(inserted.getValue().getPayloadJson().contains("erase-request-42"));
    }

    @Test
    void invalidCorrelationIsRejectedBeforeOutboxInsert() {
        PersonalMemoryOutboxMapper mapper = mock(PersonalMemoryOutboxMapper.class);
        PersonalMemoryIndexOutboxService service =
                new PersonalMemoryIndexOutboxService(mapper, new ObjectMapper(), true);

        assertThrows(IllegalArgumentException.class,
                () -> service.enqueueDelete(principal(), 9L, "bad owner value"));

        verify(mapper, never()).insert(any(PersonalMemoryOutboxEntity.class));
    }

    private static PersonalMemoryEntity item(String content) {
        PersonalMemoryEntity item = new PersonalMemoryEntity();
        item.setId(9L);
        item.setScopeKey("personal");
        item.setRevisionKey(java.util.UUID.randomUUID().toString());
        item.setMemoryType("PREFERENCE");
        item.setContent(content);
        return item;
    }

    private static PersonalMemoryPrincipal principal() {
        return new PersonalMemoryPrincipal("default", "user-1", 1L, "alice", "session-1");
    }
}
