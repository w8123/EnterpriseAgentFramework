package com.enterprise.ai.control.memory;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Transactional outbox writer for the Knowledge-owned, fully rebuildable search projection. */
@Service
public class PersonalMemoryIndexOutboxService {

    public static final String UPSERT = "PERSONAL_MEMORY_UPSERT";
    public static final String DELETE = "PERSONAL_MEMORY_DELETE";

    private final PersonalMemoryOutboxMapper mapper;
    private final ObjectMapper objectMapper;
    private final boolean outboxEnabled;

    @Value("${reachai.context.personal-memory.outbox-projects:}")
    private String outboxProjects;

    boolean acceptsProject(String project) {
        if (!outboxEnabled) return false;
        if (outboxProjects == null || outboxProjects.isBlank()) return true;
        return project != null && java.util.Arrays.stream(outboxProjects.split(","))
                .map(String::trim).anyMatch(project::equals);
    }

    static String projectionProject(PersonalMemoryPrincipal principal, PersonalMemoryEntity memory) {
        if (memory.getProjectCode() != null) return memory.getProjectCode();
        return principal.ownerDomain().startsWith("BUSINESS:")
                ? principal.ownerDomain().substring("BUSINESS:".length()) : null;
    }

    public PersonalMemoryIndexOutboxService(
            PersonalMemoryOutboxMapper mapper,
            ObjectMapper objectMapper,
            @Value("${reachai.context.personal-memory.outbox-enabled:false}") boolean outboxEnabled) {
        this.mapper = mapper;
        this.objectMapper = objectMapper;
        this.outboxEnabled = outboxEnabled;
    }

    /** Delivery state of the delete events one cross-domain erasure request enqueued. */
    public PersonalMemoryErasureOutboxStatusRow erasureDeliveryStatus(String correlationId) {
        return mapper.selectErasureDeliveryStatus(correlationId);
    }

    public void enqueueUpsert(PersonalMemoryPrincipal principal, PersonalMemoryEntity memory) {
        if (!acceptsProject(projectionProject(principal, memory))) {
            return;
        }
        Map<String, Object> payload = base(principal, memory.getId());
        if (memory.getRevisionKey() == null || memory.getRevisionKey().isBlank()
                || memory.getScopeKey() == null || memory.getScopeKey().isBlank()) {
            throw new IllegalArgumentException("memory projection requires scope and revision");
        }
        payload.put("scopeKey", memory.getScopeKey());
        payload.put("revisionKey", memory.getRevisionKey());
        payload.put("type", memory.getMemoryType());
        payload.put("title", memory.getTitle());
        payload.put("content", memory.getContent());
        // Every stored memory was confirmed by its owner.
        payload.put("trustLevel", "VERIFIED");
        payload.put("expiresAt", memory.getExpiresAt());
        payload.values().removeIf(java.util.Objects::isNull);
        enqueue(memory.getId(), UPSERT, payload, null);
    }

    public long enqueueDelete(PersonalMemoryPrincipal principal, Long memoryId, String correlationId) {
        // Pausing new projection writes cannot strand previously delivered or in-flight content.
        int historical = scrubHistoricalPayloads(memoryId);
        if (!outboxEnabled && historical == 0) return 0L;
        return enqueue(memoryId, DELETE, base(principal, memoryId), correlationId);
    }

    private int scrubHistoricalPayloads(Long memoryId) {
        if (memoryId == null) return 0;
        LocalDateTime now = LocalDateTime.now();
        String payload = erasureReceipt(objectMapper);
        // PENDING/PUBLISHING/DEAD copies are no longer deliverable once the canonical item is
        // erased. SUPERSEDED prevents a scrubbed receipt from being retried as an index event.
        // A copy already in memory may still finish on the wire; the new DELETE event receives a
        // larger sourceVersion and remains authoritative in Knowledge.
        return mapper.scrubAndSupersedePersonalMemory(String.valueOf(memoryId), payload, now);
    }

    static String erasureReceipt(ObjectMapper objectMapper) {
        Map<String, Object> receipt = new LinkedHashMap<>();
        receipt.put("schema", "reachai-personal-memory-index-erasure-receipt-v1");
        receipt.put("deleted", true);
        try {
            return objectMapper.writeValueAsString(receipt);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("failed to serialize personal-memory erasure receipt", failure);
        }
    }

    private Map<String, Object> base(PersonalMemoryPrincipal principal, Long memoryId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("schema", "reachai-personal-memory-index-event-v1");
        payload.put("memoryId", memoryId);
        payload.put("tenantId", principal.tenantId());
        payload.put("runtimeUserId", principal.runtimeUserId());
        payload.put("ownerDomain", principal.ownerDomain());
        return payload;
    }

    private long enqueue(Long memoryId,
                         String eventType,
                         Map<String, Object> payload,
                         String correlationId) {
        LocalDateTime now = LocalDateTime.now();
        PersonalMemoryOutboxEntity outbox = new PersonalMemoryOutboxEntity();
        outbox.setEventId(UUID.randomUUID().toString());
        outbox.setAggregateType("PERSONAL_MEMORY");
        outbox.setAggregateId(String.valueOf(memoryId));
        outbox.setEventType(eventType);
        outbox.setCorrelationId(normalizedCorrelationId(correlationId));
        // The DB-generated outbox id is the globally monotonic aggregate version.
        // Publish cannot observe this row before the surrounding transaction commits.
        payload.put("sourceVersion", 0L);
        outbox.setPayloadJson(json(payload));
        outbox.setStatus("PENDING");
        outbox.setAttemptCount(0);
        outbox.setNextAttemptAt(now);
        outbox.setCreatedAt(now);
        outbox.setUpdatedAt(now);
        mapper.insert(outbox);
        payload.put("sourceVersion", outbox.getId());
        outbox.setPayloadJson(json(payload));
        outbox.setUpdatedAt(LocalDateTime.now());
        mapper.updateById(outbox);
        return outbox.getId();
    }

    private static String normalizedCorrelationId(String value) {
        if (value == null || value.isBlank()) return null;
        String normalized = value.trim();
        if (normalized.length() > 64
                || !normalized.matches("[A-Za-z0-9][A-Za-z0-9._:-]*")) {
            throw new IllegalArgumentException(
                    "personal memory outbox correlation id is invalid");
        }
        return normalized;
    }

    private String json(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("failed to serialize personal memory index event", ex);
        }
    }

}
