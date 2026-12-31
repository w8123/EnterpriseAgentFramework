package com.enterprise.ai.runtime.execution;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.enterprise.ai.common.agent.HumanInteractionDefaults;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/** Engine-independent waits for missing Agent arguments. No workflow graph or approval grant. */
@Service
public class AgentInputSessionService {
    public static final String PREFIX = "aui_";
    public static final String CATALOG = "https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json";
    public static final String CODE = "AGENT_INPUT_REQUIRED";
    public static final String SOURCE_TYPE = "AGENT_INPUT";
    public static final String RESUME_TIMEOUT = "AGENT_INPUT_RESUME_TIMEOUT";
    public static final String RESUME_TIMEOUT_MESSAGE = "补充信息已提交，处理结果尚未确认，请先核对业务记录。";
    private static final String WAITING = "WAITING_USER";
    private static final String RESUMING = "RESUMING";
    public static final int DEFAULT_TTL_SECONDS = Math.toIntExact(HumanInteractionDefaults.RESPONSE_WINDOW.toSeconds());
    private final RuntimeInteractionSessionMapper sessions;
    private final RuntimeWorkflowInteractionSessionService records;
    private final RuntimeInteractionExpiryProcessor expiry;
    private final TransactionTemplate transaction;
    private final int resumeTimeout;

    public AgentInputSessionService(RuntimeInteractionSessionMapper sessions,
                                    RuntimeWorkflowInteractionSessionService records,
                                    RuntimeInteractionExpiryProcessor expiry,
                                    PlatformTransactionManager transactions,
                                    @Value("${reachai.runtime.interaction-expiry.resume-timeout-seconds:900}") int resumeTimeout) {
        this.sessions = sessions;
        this.records = records;
        this.expiry = expiry;
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        if (resumeTimeout < 1) throw new IllegalArgumentException("Agent input resume timeout must be positive");
        this.resumeTimeout = resumeTimeout;
    }

    public static String newId() {
        return PREFIX + UUID.randomUUID().toString().replace("-", "");
    }

    /** Only use the canonical resolved Agent and the current verified caller, never UI fields. */
    public record Owner(String agentId, Long agentConfigVersionId, String sessionId,
                        WorkflowExecutionIdentity identity, Long projectId, String projectCode) {
        public Owner {
            if (!StringUtils.hasText(agentId) || !StringUtils.hasText(sessionId)
                    || agentConfigVersionId == null || agentConfigVersionId < 1
                    || identity == null || !identity.userTrusted() || !identity.projectTrusted()
                    || !StringUtils.hasText(identity.tenantId()) || !StringUtils.hasText(identity.userId())
                    || (identity.source() != WorkflowExecutionIdentity.Source.AGENT
                    && identity.source() != WorkflowExecutionIdentity.Source.EMBED_SESSION)
                    || (identity.source() == WorkflowExecutionIdentity.Source.EMBED_SESSION
                    && !StringUtils.hasText(identity.projectCode()))
                    || (projectId == null && !StringUtils.hasText(projectCode))
                    || (identity.projectId() != null && !identity.projectId().equals(projectId))
                    || (identity.projectCode() != null && !identity.projectCode().equals(projectCode))) {
                throw forbidden();
            }
        }

        private Map<String, Object> binding() {
            // IDs are strings in this internal snapshot to survive small/large JSON number round-trips.
            return Map.of("source", identity.source().name(), "version", agentConfigVersionId.toString(),
                    "projectId", Objects.toString(projectId, ""), "projectCode", Objects.toString(projectCode, ""),
                    "roles", identity.roles().stream().distinct().sorted().toList());
        }
    }

    public record Reply(boolean cancelled, Map<String, Object> values, Map<String, Object> continuation, String traceId) {}

    public void create(Owner owner, String traceId, Map<String, Object> uiRequest, Map<String, Object> continuation) {
        if (owner == null || !StringUtils.hasText(traceId) || uiRequest == null || continuation == null) throw invalid();
        if (!(uiRequest.get("interactionId") instanceof String id) || !validId(id)) throw invalid();
        AgentInputAction.components(uiRequest);
        int ttl = uiRequest.get("ttlSeconds") instanceof Number raw ? raw.intValue() : DEFAULT_TTL_SECONDS;
        if (ttl < 1 || ttl > 86400) throw invalid();
        LocalDateTime now = LocalDateTime.now();
        RuntimeInteractionSessionEntity row = new RuntimeInteractionSessionEntity();
        row.setId(id);
        row.setAgentId(owner.agentId());
        row.setTraceId(traceId);
        row.setTenantId(owner.identity().tenantId());
        row.setUserId(owner.identity().userId());
        row.setSessionId(owner.sessionId());
        row.setAppId(owner.projectCode());
        row.setNodeId("agent.input");
        row.setSourceType(SOURCE_TYPE);
        row.setCheckpointSchemaVersion(1);
        row.setExecutionEngineVersion("AGENT_INPUT");
        row.setInteractionType("COLLECT_INPUT");
        row.setUiRequestJson(records.writeJson(uiRequest));
        row.setContinuationJson(records.writeJson(Map.of("binding", owner.binding(), "state", continuation)));
        row.setStatus(WAITING);
        row.setRevision(0);
        row.setCreateTime(now);
        row.setUpdateTime(now);
        row.setExpiresAt(now.plusSeconds(ttl));
        transaction.executeWithoutResult(tx -> {
            if (sessions.insert(row) != 1) throw conflict();
            records.writeEvent(id, "REQUESTED", Map.of("component", "a2ui"), row.getUserId());
        });
    }

    /** A history read cannot reconstruct controls from arbitrary historical assistant text. */
    public Map<String, Object> activeUiRequest(Owner owner, String interactionId) {
        RuntimeInteractionSessionEntity row;
        try {
            row = owned(owner, interactionId);
            if (WAITING.equals(row.getStatus()) && row.getExpiresAt() != null) {
                LocalDateTime now = LocalDateTime.now();
                if (row.getExpiresAt().isAfter(now)) return surface(row);
                // A concurrent submission can win the claim. Only the persisted outcome is authoritative.
                expiry.expireOne(row, now);
                row = owned(owner, interactionId);
            }
        } catch (IllegalArgumentException ex) {
            return Map.of();
        }
        if ("EXPIRED".equals(row.getStatus()) && row.getResumeDeadlineAt() == null) throw expired();
        return Map.of();
    }

    private record Attempt(RuntimeInteractionSessionEntity row, AgentInputAction action,
                           String key, Map<String, Object> payload) {}

    /** This endpoint cannot claim a waiting input or execute any tool. */
    public Map<String, Object> receipt(Owner owner, String interactionId, Map<String, Object> submission) {
        var attempt = attempt(owner, interactionId, submission);
        if (!Set.of("COMPLETED", "FAILED", "CANCELLED").contains(attempt.row().getStatus())) throw conflict();
        try {
            return replay(attempt.row(), attempt.key(), attempt.payload());
        } catch (InputException terminal) {
            if (!"AGENT_INPUT_RESUME_FAILED".equals(terminal.code())) throw terminal;
            return Map.of("success",false,"metadata",Map.of("code",terminal.code(),"retryable",false));
        }
    }

    private Attempt attempt(Owner owner, String interactionId, Map<String, Object> submission) {
        RuntimeInteractionSessionEntity row = owned(owner, interactionId);
        if (submission.containsKey("sessionId") && !Objects.equals(owner.sessionId(), submission.get("sessionId"))) {
            throw forbidden();
        }
        if (submission.containsKey("interactionId") && !interactionId.equals(submission.get("interactionId"))) throw invalid();
        AgentInputAction action = AgentInputAction.read(surface(row), object(submission.get("uiSubmit")));
        Object rawKey = submission.getOrDefault("idempotencyKey", interactionId + ":" + action.name());
        if (!(rawKey instanceof String key) || key.isBlank() || key.length() > 128) throw invalid();
        Map<String, Object> payload = Map.of("action", action.name(), "source", action.source(), "values", action.values());
        return new Attempt(row, action, key, payload);
    }

    /** Commit the claim before calling the engine. A disconnect or a late receipt can never re-dispatch it. */
    public Map<String, Object> resume(Owner owner, String interactionId, Map<String, Object> submission,
                                      Function<Reply, Map<String, Object>> callback) {
        if (submission == null || callback == null) throw invalid();
        var attempt = attempt(owner, interactionId, submission);
        var row = attempt.row();
        var key = attempt.key();
        var action = attempt.action();
        var payload = attempt.payload();
        if (!WAITING.equals(row.getStatus())) return replay(row, key, payload);
        Map<String, Object> continuation = object(records.readMap(row.getContinuationJson()).get("state"));
        boolean cancelled = "cancel".equals(action.name());
        if (!cancelled) {
            if (!(continuation.get("binding") instanceof Map<?, ?> binding)) throw invalid();
            try {
                com.enterprise.ai.runtime.execution.interaction.ReadArguments.resolve(binding, action.values(),
                        String.valueOf(continuation.get("kind")));
            } catch (IllegalArgumentException rejected) {
                throw invalid();
            }
        }
        LocalDateTime now = LocalDateTime.now();
        if (row.getExpiresAt() == null || !row.getExpiresAt().isAfter(now)) {
            expiry.expireOne(row, now);
            throw expired();
        }
        boolean claimed = Boolean.TRUE.equals(transaction.execute(tx -> {
            int count = sessions.update(null, transition(row, WAITING, RESUMING, now)
                    .gt("expires_at", now).set("resume_deadline_at", now.plusSeconds(resumeTimeout))
                    .set("idempotency_key", key).set("submitted_payload_json", records.writeJson(payload)));
            if (count != 1) return false;
            records.writeEvent(interactionId, RESUMING, Map.of("action", action.name()), row.getUserId());
            return true;
        }));
        if (!claimed) return replay(owned(owner, interactionId), key, payload);

        row.setRevision(row.getRevision() + 1);
        Map<String, Object> receipt;
        try {
            receipt = publicReceipt(callback.apply(new Reply(cancelled, action.values(), continuation, row.getTraceId())));
        } catch (RuntimeException ex) {
            finish(row, key, "FAILED", Map.of("success", false, "code", "AGENT_INPUT_RESUME_FAILED"));
            throw failed();
        }
        boolean stopped = cancelled || (receipt.get("metadata") instanceof Map<?, ?> meta
                && "AGENT_INPUT_CANCELLED".equals(meta.get("code")));
        String outcome = stopped ? "CANCELLED" : Boolean.FALSE.equals(receipt.get("success")) ? "FAILED" : "COMPLETED";
        if (!finish(row, key, outcome, receipt)) {
            return replay(owned(owner, interactionId), key, payload);
        }
        return receipt;
    }

    private boolean finish(RuntimeInteractionSessionEntity row, String key, String status, Map<String, Object> receipt) {
        return Boolean.TRUE.equals(transaction.execute(tx -> {
            LocalDateTime now = LocalDateTime.now();
            int count = sessions.update(null, transition(row, RESUMING, status, now)
                    .eq("idempotency_key", key).gt("resume_deadline_at", now)
                    .set("result_json", records.writeJson(receipt)));
            if (count != 1) return false;
            records.writeEvent(row.getId(), status, Map.of("source", SOURCE_TYPE), row.getUserId());
            return true;
        }));
    }

    private UpdateWrapper<RuntimeInteractionSessionEntity> transition(RuntimeInteractionSessionEntity row,
                                                                      String from, String to, LocalDateTime now) {
        return new UpdateWrapper<RuntimeInteractionSessionEntity>()
                .eq("id", row.getId()).eq("source_type", SOURCE_TYPE).eq("interaction_type", "COLLECT_INPUT")
                .eq("agent_id", row.getAgentId()).eq("session_id", row.getSessionId())
                .eq("tenant_id", row.getTenantId()).eq("user_id", row.getUserId())
                .eq("revision", row.getRevision()).eq("status", from)
                .set("revision", row.getRevision() + 1).set("status", to).set("update_time", now);
    }

    private RuntimeInteractionSessionEntity owned(Owner owner, String id) {
        if (owner == null || !validId(id)) throw forbidden();
        RuntimeInteractionSessionEntity row = sessions.selectById(id);
        if (row == null || !id.equals(row.getId()) || !SOURCE_TYPE.equals(row.getSourceType())
                || !"COLLECT_INPUT".equals(row.getInteractionType()) || !owner.agentId().equals(row.getAgentId())
                || !owner.identity().tenantId().equals(row.getTenantId()) || !owner.sessionId().equals(row.getSessionId())
                || !owner.identity().userId().equals(row.getUserId()) || !Objects.equals(owner.projectCode(), row.getAppId())
                || !owner.binding().equals(records.readMap(row.getContinuationJson()).get("binding"))) throw forbidden();
        return row;
    }

    private Map<String, Object> surface(RuntimeInteractionSessionEntity row) {
        Map<String, Object> ui = records.readMap(row.getUiRequestJson());
        if (!row.getId().equals(ui.get("interactionId"))) throw forbidden();
        AgentInputAction.components(ui);
        return ui;
    }

    private Map<String, Object> replay(RuntimeInteractionSessionEntity row, String key, Map<String, Object> payload) {
        LocalDateTime now = LocalDateTime.now();
        if (RESUMING.equals(row.getStatus()) && row.getResumeDeadlineAt() != null
                && !row.getResumeDeadlineAt().isAfter(now)) {
            expiry.expireOne(row, now);
            throw timeout();
        }
        if ("EXPIRED".equals(row.getStatus())) {
            if (row.getResumeDeadlineAt() != null) throw timeout();
            throw expired();
        }
        if (!key.equals(row.getIdempotencyKey()) || !payload.equals(records.readMap(row.getSubmittedPayloadJson()))) {
            throw conflict();
        }
        if ("FAILED".equals(row.getStatus())) {
            var result = records.readMap(row.getResultJson());
            if (!Boolean.FALSE.equals(result.get("success")) || "AGENT_INPUT_RESUME_FAILED".equals(result.get("code"))) throw failed();
            return publicReceipt(result);
        }
        if (!Set.of("COMPLETED", "CANCELLED").contains(row.getStatus()) || !StringUtils.hasText(row.getResultJson())) {
            throw conflict();
        }
        return publicReceipt(records.readMap(row.getResultJson()));
    }

    /** Keep tool payloads, checkpoints and debug internals out of both replay and the UI. */
    private static Map<String, Object> publicReceipt(Map<String, Object> response) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (String key : Set.of("success", "answer", "sessionId", "intentType", "uiRequest", "waiting")) {
            if (response.containsKey(key)) result.put(key, response.get(key));
        }
        if (response.get("metadata") instanceof Map<?, ?> metadata) {
            Map<String, Object> safe = new LinkedHashMap<>();
            for (String key : Set.of("code", "traceId", "runId", "agentId", "agentKey", "agentConfigVersionId", "runtimeType",
                    "interactionId", "interactionPending", "waiting", "presentationMode", "contentStreamed",
                    "outcome", "retryable", "reconciliationRequired", "surfaceDelta")) {
                if (metadata.containsKey(key)) safe.put(key, metadata.get(key));
            }
            result.put("metadata", safe);
        }
        return result;
    }

    private static boolean validId(String id) {
        return id != null && id.matches("aui_[0-9a-f]{32}");
    }

    public static Object scalar(String type, String value) {
        if (value == null || value.isBlank() || value.length() > 500) throw invalid();
        String text = value.strip();
        try {
            return switch (type) {
                case "string" -> text;
                case "integer" -> Long.valueOf(text);
                case "number" -> {
                    if (!text.matches("-?[0-9]{1,30}([.][0-9]{1,15})?")) throw invalid();
                    yield new BigDecimal(text);
                }
                default -> throw invalid();
            };
        } catch (NumberFormatException ex) {
            throw invalid();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value) {
        if (!(value instanceof Map<?, ?> map)) throw invalid();
        return (Map<String, Object>) map;
    }

    public static final class InputException extends IllegalArgumentException {
        private final String code;
        private InputException(String code, String message) {
            super(message);
            this.code = code;
        }
        public String code() { return code; }
    }

    static InputException invalid() {
        return new InputException("AGENT_INPUT_INVALID", "请核对选项或补全每项内容，每项最多 500 字。");
    }

    private static InputException forbidden() {
        return new InputException("AGENT_INPUT_FORBIDDEN", "当前会话无法操作这条请求。");
    }

    private static InputException conflict() {
        return new InputException("AGENT_INPUT_CONFLICT", "这条请求已提交，请勿重复操作。");
    }

    private static InputException expired() {
        return new InputException("AGENT_INPUT_EXPIRED", "这条请求已过期，请重新提问。");
    }

    private static InputException timeout() { return new InputException(RESUME_TIMEOUT, RESUME_TIMEOUT_MESSAGE); }

    private static InputException failed() {
        return new InputException("AGENT_INPUT_RESUME_FAILED", "补充信息后未能完成处理，请先核对业务记录。");
    }
}
