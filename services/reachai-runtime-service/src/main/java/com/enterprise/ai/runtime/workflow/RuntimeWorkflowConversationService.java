package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.context.WorkflowVariableNamespaces;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Persistent multi-turn conversation state (conversation.* variables + bounded turn history)
 * for GraphSpec v2 Workflows across External API, Employee Portal, and Studio Debug.
 */
@Service
public class RuntimeWorkflowConversationService {

    private static final Logger log = LoggerFactory.getLogger(RuntimeWorkflowConversationService.class);
    private static final Pattern CONVERSATION_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._:-]{1,60}$");
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() { };
    private static final TypeReference<List<Map<String, Object>>> LIST_TYPE = new TypeReference<>() { };
    private static final int MAX_TURNS = 40;
    private static final int MAX_MESSAGE_CHARS = 8_000;
    private static final int TTL_DAYS = 7;
    static final int MAX_KEY_CHARS = 96;
    private static final long OPPORTUNISTIC_CLEANUP_INTERVAL_MS = 600_000L;

    private final RuntimeWorkflowConversationMapper mapper;
    private final ObjectMapper objectMapper;
    private final AtomicLong lastCleanupEpochMs = new AtomicLong(0L);

    public RuntimeWorkflowConversationService(RuntimeWorkflowConversationMapper mapper,
                                              ObjectMapper objectMapper) {
        this.mapper = java.util.Objects.requireNonNull(mapper, "conversation mapper");
        this.objectMapper = objectMapper;
    }

    public record ConversationState(
            String conversationId,
            Map<String, Object> variables,
            List<Map<String, Object>> messages,
            int turnCount) {
    }

    public String normalizeOrGenerateId(String rawConversationId) {
        if (!StringUtils.hasText(rawConversationId)) {
            return "conv_" + UUID.randomUUID().toString().replace("-", "").substring(0, 24);
        }
        String trimmed = rawConversationId.trim();
        validateId(trimmed);
        return trimmed;
    }

    static void validateId(String trimmed) {
        if (!CONVERSATION_ID_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("conversationId must match [A-Za-z0-9._:-]{1,60}");
        }
    }

    public ConversationState load(String scopeKey, String workflowId, String rawConversationId) {
        String scope = boundedScope(scopeKey);
        String wfId = boundedId(workflowId);
        String convId = normalizeOrGenerateId(rawConversationId);
        maybeCleanupExpiredOpportunistically();
        RuntimeWorkflowConversationEntity entity = mapper.findByKey(scope, wfId, convId);
        if (entity != null) {
            if (entity.getExpiresAt() == null || entity.getExpiresAt().isAfter(LocalDateTime.now())) {
                return new ConversationState(
                        convId,
                        readMap(entity.getVariablesJson()),
                        readList(entity.getMessagesJson()),
                        entity.getTurnCount() == null ? 0 : entity.getTurnCount());
            }
        }
        return new ConversationState(convId, new LinkedHashMap<>(), new ArrayList<>(), 0);
    }

    public void applyToContext(Map<String, Object> context, ConversationState state) {
        if (context == null || state == null) {
            return;
        }
        context.put("conversationId", state.conversationId());
        context.put(WorkflowVariableNamespaces.CONVERSATION_ROOT, new LinkedHashMap<>(state.variables()));
        context.put("__conversationHistory", new ArrayList<>(state.messages()));
    }

    public ConversationState recordTurn(String scopeKey,
                                        String workflowId,
                                        String conversationId,
                                        Map<String, Object> updatedVariables,
                                        String userMessage,
                                        String assistantAnswer) {
        String scope = boundedScope(scopeKey);
        String wfId = boundedId(workflowId);
        String convId = normalizeOrGenerateId(conversationId);
        ConversationState prior = load(scope, wfId, convId);

        Map<String, Object> nextVars = new LinkedHashMap<>(prior.variables());
        if (updatedVariables != null) {
            nextVars.putAll(updatedVariables);
        }

        List<Map<String, Object>> nextMessages = new ArrayList<>(prior.messages());
        if (StringUtils.hasText(userMessage)) {
            nextMessages.add(Map.of("role", "user", "content", truncate(userMessage.trim(), MAX_MESSAGE_CHARS)));
        }
        if (StringUtils.hasText(assistantAnswer)) {
            nextMessages.add(Map.of("role", "assistant", "content", truncate(assistantAnswer.trim(), MAX_MESSAGE_CHARS)));
        }
        int maxMessages = MAX_TURNS * 2;
        if (nextMessages.size() > maxMessages) {
            nextMessages = new ArrayList<>(nextMessages.subList(nextMessages.size() - maxMessages, nextMessages.size()));
        }
        int nextTurnCount = prior.turnCount() + 1;

        ConversationState nextState = new ConversationState(convId, nextVars, nextMessages, nextTurnCount);
        persist(scope, wfId, convId, nextState);
        maybeCleanupExpiredOpportunistically();
        return nextState;
    }

    @Scheduled(fixedDelayString = "${reachai.runtime.workflow-conversation.cleanup-interval-ms:3600000}")
    public int purgeExpired() {
        return mapper.deleteExpired(LocalDateTime.now());
    }

    private void maybeCleanupExpiredOpportunistically() {
        long nowMs = System.currentTimeMillis();
        long prev = lastCleanupEpochMs.get();
        if (nowMs - prev >= OPPORTUNISTIC_CLEANUP_INTERVAL_MS
                && lastCleanupEpochMs.compareAndSet(prev, nowMs)) {
            try {
                purgeExpired();
            } catch (org.springframework.dao.DataAccessException failure) {
                log.warn("Workflow conversation expiry cleanup failed: {}", failure.getClass().getSimpleName());
            }
        }
    }

    public static Map<String, Object> extractConversationVariables(RuntimeGraphSpecExecutionResult result,
                                                                   Map<String, Object> fallbackContext) {
        Object raw = null;
        if (result != null && result.resumeCheckpoint() != null && !result.resumeCheckpoint().isEmpty()) {
            raw = result.resumeCheckpoint().get(WorkflowVariableNamespaces.CONVERSATION_ROOT);
        }
        if (raw == null && fallbackContext != null) {
            raw = fallbackContext.get(WorkflowVariableNamespaces.CONVERSATION_ROOT);
        }
        if (!(raw instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        map.forEach((k, v) -> {
            if (k != null) {
                copy.put(String.valueOf(k), v);
            }
        });
        return copy;
    }

    private void persist(String scope, String wfId, String convId, ConversationState state) {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime expiresAt = now.plusDays(TTL_DAYS);
        String varsJson = writeJson(state.variables());
        String msgsJson = writeJson(state.messages());
        RuntimeWorkflowConversationEntity existing = mapper.findByKey(scope, wfId, convId);
        if (existing != null) {
            existing.setVariablesJson(varsJson);
            existing.setMessagesJson(msgsJson);
            existing.setTurnCount(state.turnCount());
            existing.setUpdatedAt(now);
            existing.setExpiresAt(expiresAt);
            requireWritten(mapper.updateById(existing));
            return;
        }
        RuntimeWorkflowConversationEntity created = new RuntimeWorkflowConversationEntity();
        created.setScopeKey(scope);
        created.setWorkflowId(wfId);
        created.setConversationId(convId);
        created.setVariablesJson(varsJson);
        created.setMessagesJson(msgsJson);
        created.setTurnCount(state.turnCount());
        created.setCreatedAt(now);
        created.setUpdatedAt(now);
        created.setExpiresAt(expiresAt);
        try {
            requireWritten(mapper.insert(created));
        } catch (DuplicateKeyException raced) {
            RuntimeWorkflowConversationEntity winner = mapper.findByKey(scope, wfId, convId);
            if (winner == null) throw raced;
            winner.setVariablesJson(varsJson);
            winner.setMessagesJson(msgsJson);
            winner.setTurnCount(state.turnCount());
            winner.setUpdatedAt(now);
            winner.setExpiresAt(expiresAt);
            requireWritten(mapper.updateById(winner));
        }
    }

    private static void requireWritten(int rows) {
        if (rows != 1) throw new IllegalStateException("Workflow conversation write was not applied");
    }

    private Map<String, Object> readMap(String raw) {
        if (!StringUtils.hasText(raw)) return new LinkedHashMap<>();
        try {
            Map<String, Object> parsed = objectMapper.readValue(raw, MAP_TYPE);
            return parsed == null ? new LinkedHashMap<>() : new LinkedHashMap<>(parsed);
        } catch (Exception failure) {
            throw new IllegalStateException("Invalid stored workflow conversation variables", failure);
        }
    }

    private List<Map<String, Object>> readList(String raw) {
        if (!StringUtils.hasText(raw)) return new ArrayList<>();
        try {
            List<Map<String, Object>> parsed = objectMapper.readValue(raw, LIST_TYPE);
            return parsed == null ? new ArrayList<>() : new ArrayList<>(parsed);
        } catch (Exception failure) {
            throw new IllegalStateException("Invalid stored workflow conversation messages", failure);
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception failure) {
            throw new IllegalStateException("Cannot encode workflow conversation state", failure);
        }
    }

    static String boundedScope(String scopeKey) {
        return boundedKey(scopeKey, "default");
    }

    static String boundedId(String workflowId) {
        return boundedKey(workflowId, "draft");
    }

    private static String boundedKey(String raw, String fallback) {
        String s = StringUtils.hasText(raw) ? raw.trim() : fallback;
        if (s.length() <= MAX_KEY_CHARS) {
            return s;
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            String hashSuffix = HexFormat.of().formatHex(digest).substring(0, 16);
            return s.substring(0, MAX_KEY_CHARS - 17) + "_" + hashSuffix;
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String truncate(String value, int maxChars) {
        return value.length() <= maxChars ? value : value.substring(0, maxChars);
    }
}
