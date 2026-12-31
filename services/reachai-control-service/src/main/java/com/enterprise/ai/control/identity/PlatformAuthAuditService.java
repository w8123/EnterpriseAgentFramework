package com.enterprise.ai.control.identity;

import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Writes auditable metadata only; callers must never pass credentials or raw provider configuration. */
@Service
@RequiredArgsConstructor
public class PlatformAuthAuditService {

    // MySQL TEXT counts bytes. A JSON fragment may double in size when its quotes and slashes are escaped.
    private static final int TEXT_BYTES = 65_535;
    private static final int FRAGMENT_BYTES = 30 * 1024;
    private static final String PART_EVENT = "AUDIT_DETAILS_PART";

    private final PlatformAuthAuditEventMapper auditEventMapper;
    private final ObjectMapper objectMapper;

    @Transactional
    public void record(
            PlatformAuthenticatedSession actor,
            String eventType,
            String targetType,
            String targetId,
            Map<String, ?> details) {
        var at = LocalDateTime.now();
        String json = toJson(details);
        byte[] bytes = json.getBytes(UTF_8);
        if (bytes.length <= TEXT_BYTES) {
            auditEventMapper.insert(event(actor, eventType, targetType, targetId, at, json));
            return;
        }

        // Concatenate the decoded fragment strings by partNumber (1-based) to recover the exact original JSON.
        String groupId = UUID.randomUUID().toString();
        var parts = new ArrayList<String>();
        for (int start = 0; start < bytes.length; ) {
            int end = start + Math.min(FRAGMENT_BYTES, bytes.length - start);
            while (end < bytes.length && (bytes[end] & 0xc0) == 0x80) end--;
            parts.add(new String(bytes, start, end - start, UTF_8));
            start = end;
        }
        for (int i = 0; i < parts.size(); i++) {
            String part = toJson(Map.of("groupId", groupId, "eventType", eventType,
                    "partNumber", i + 1, "partCount", parts.size(), "fragment", parts.get(i)));
            insertPart(event(actor, PART_EVENT, targetType, targetId, at, part));
        }
        // The audit list is newest first. Keep one event of the original type for filters and activity counts.
        var summary = new LinkedHashMap<String, Object>();
        var counts = new LinkedHashMap<String, Integer>();
        details.forEach((key, value) -> {
            if (key.length() > 64 || summary.size() + counts.size() >= 24) return;
            if (value instanceof Collection<?> items) counts.put(key, items.size());
            else if (value instanceof Map<?, ?> fields) counts.put(key, fields.size());
            else if (value instanceof Boolean || value instanceof Integer || value instanceof Long
                    || value instanceof String text && text.length() <= 256) summary.put(key, value);
        });
        summary.put("_auditParts", Map.of("groupId", groupId, "eventType", PART_EVENT,
                "partCount", parts.size(), "utf8Bytes", bytes.length, "counts", counts,
                "sha256", InternalServiceHmac.bodySha256Hex(bytes)));
        insertPart(event(actor, eventType, targetType, targetId, at, toJson(summary)));
    }

    private static PlatformAuthAuditEventEntity event(PlatformAuthenticatedSession actor, String eventType,
            String targetType, String targetId, LocalDateTime at, String json) {
        PlatformAuthAuditEventEntity event = new PlatformAuthAuditEventEntity();
        event.setEventType(eventType);
        event.setActorUserId(actor == null || actor.user() == null ? null : actor.user().getId());
        event.setActorSessionId(actor == null ? null : actor.sessionId());
        event.setTargetType(targetType);
        event.setTargetId(targetId);
        event.setDetailsJson(json);
        event.setCreatedAt(at);
        return event;
    }

    private void insertPart(PlatformAuthAuditEventEntity event) {
        if (event.getDetailsJson().getBytes(UTF_8).length > TEXT_BYTES) {
            throw new IllegalStateException("platform auth audit record exceeds TEXT size");
        }
        if (auditEventMapper.insert(event) != 1) {
            throw new IllegalStateException("platform auth audit event was not recorded");
        }
    }

    private String toJson(Map<String, ?> details) {
        try {
            return objectMapper.writeValueAsString(details == null ? Map.of() : details);
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("platform auth audit details must be serializable", exception);
        }
    }
}
