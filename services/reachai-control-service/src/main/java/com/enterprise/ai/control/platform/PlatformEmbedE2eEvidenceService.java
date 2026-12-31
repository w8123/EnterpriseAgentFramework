package com.enterprise.ai.control.platform;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Produces server-observed Embed conversation evidence without exposing message
 * content or user identity. This is shared by onboarding/readiness workflows.
 */
@Service
@RequiredArgsConstructor
public class PlatformEmbedE2eEvidenceService {

    private static final int SESSION_LOOKBACK_LIMIT = 20;

    private final PlatformEmbedSessionMapper sessionMapper;
    private final PlatformEmbedChatEventMapper eventMapper;
    private final ObjectMapper objectMapper;

    /** Opaque correlation only. The signed broker request binds the session to the registered SDK instance. */
    static String sdkInstanceBinding(String projectCode, String language, String instanceId) {
        if (!StringUtils.hasText(projectCode) || projectCode.contains("\n")
                || language == null || !language.matches("[a-z][a-z0-9]{0,15}")
                || !StringUtils.hasText(instanceId) || instanceId.length() > 128
                || !instanceId.equals(instanceId.strip()) || instanceId.chars().anyMatch(Character::isISOControl)) {
            return null;
        }
        return InternalServiceHmac.bodySha256Hex(
                (projectCode + "\n" + language + "\n" + instanceId).getBytes(StandardCharsets.UTF_8));
    }

    /** A scoped task must not fall back to project-wide observations, including old unbound sessions. */
    public EmbedConversationEvidence latestSuccessfulSdkConversation(
            String projectCode, LocalDateTime observedAfter, String language, String instanceId) {
        String binding = sdkInstanceBinding(projectCode, language, instanceId);
        if (binding == null || observedAfter == null) {
            return EmbedConversationEvidence.pending("缺少可核对的 SDK 实例或任务观测窗口。");
        }
        var sessions = new HashMap<String, LocalDateTime>();
        for (var session : recentSessions(projectCode, null, observedAfter)) {
            if (projectCode.equals(session.getProjectCode()) && projectCode.equals(session.getAppId())
                    && StringUtils.hasText(session.getSessionId()) && StringUtils.hasText(session.getSdkVersion())
                    && session.getCreatedAt() != null && !session.getCreatedAt().isBefore(observedAfter)) {
                sessions.put(session.getSessionId(), session.getCreatedAt());
            }
        }
        if (sessions.isEmpty()) return EmbedConversationEvidence.pending("本次任务尚未观察到项目助手的新 Embed SDK 会话。");
        var events = eventMapper.selectList(Wrappers.<PlatformEmbedChatEventEntity>lambdaQuery()
                .in(PlatformEmbedChatEventEntity::getSessionId, sessions.keySet())
                .in(PlatformEmbedChatEventEntity::getEventType, PlatformEmbedTurnLeaseService.TRACKING, "MESSAGE")
                .ge(PlatformEmbedChatEventEntity::getCreatedAt, observedAfter)
                .orderByAsc(PlatformEmbedChatEventEntity::getId));
        // A clear can add a later tracking marker. Only the initial, server-created marker attests origin.
        var bound = new HashMap<String, Boolean>();
        var questions = new java.util.HashSet<String>();
        for (var event : defaultList(events)) {
            String sessionId = event.getSessionId();
            LocalDateTime created = sessions.get(sessionId);
            if (created == null || event.getCreatedAt() == null || event.getCreatedAt().isBefore(created)) continue;
            if (PlatformEmbedTurnLeaseService.TRACKING.equals(event.getEventType())) {
                bound.computeIfAbsent(sessionId, ignored -> matchesBroker(event, binding));
                continue;
            }
            if (!"MESSAGE".equals(event.getEventType()) || !Boolean.TRUE.equals(bound.get(sessionId))) continue;
            if ("user".equals(event.getRole())) questions.add(sessionId);
            if ("assistant".equals(event.getRole()) && questions.contains(sessionId)) {
                return EmbedConversationEvidence.passed("已核对当前 SDK 实例的授权会话、用户消息和助手回复。", "SDK_INSTANCE");
            }
        }
        return EmbedConversationEvidence.pending(bound.containsValue(true)
                ? "请在当前 SDK 实例的新会话中发送消息并等待助手回复。"
                : "未观察到与当前 SDK 实例匹配的会话。请确认后端 SDK 在签名换票时提供实例和语言，再新建会话并完成对话。");
    }

    private boolean matchesBroker(PlatformEmbedChatEventEntity event, String expectedBinding) {
        if (!"ACTIVE".equals(event.getRole()) || !StringUtils.hasText(event.getPayloadJson())) return false;
        try {
            JsonNode payload = objectMapper.readTree(event.getPayloadJson());
            return payload != null && expectedBinding.equals(
                    payload.path(PlatformEmbedTurnLeaseService.SDK_INSTANCE_BINDING).textValue());
        } catch (com.fasterxml.jackson.core.JsonProcessingException malformed) {
            return false;
        }
    }

    public EmbedConversationEvidence latestSuccessfulConversation(
            String projectCode,
            LocalDateTime observedAfter) {
        return latestSuccessfulConversation(
                projectCode,
                null,
                observedAfter);
    }

    public EmbedConversationEvidence latestSuccessfulConversation(
            String projectCode,
            String pageKey,
            LocalDateTime observedAfter) {
        if (!StringUtils.hasText(projectCode) || observedAfter == null) {
            return EmbedConversationEvidence.pending(
                    "当前任务缺少可用的 Embed 对话观测窗口。");
        }

        String expectedPageKey = normalizeOptional(pageKey);
        List<PlatformEmbedSessionEntity> sessions = recentSessions(
                projectCode,
                expectedPageKey,
                observedAfter);
        if (sessions.isEmpty()) {
            return EmbedConversationEvidence.pending(
                    expectedPageKey == null
                            ? "在当前任务的观测窗口内，尚未观察到当前项目创建 Embed 会话。"
                            : "在当前任务的观测窗口内，尚未观察到当前页面创建 Embed 会话。");
        }

        List<String> sessionIds = sessions.stream()
                .map(PlatformEmbedSessionEntity::getSessionId)
                .filter(StringUtils::hasText)
                .toList();
        Map<String, MessageCounts> countsBySession = new HashMap<>();
        if (!sessionIds.isEmpty()) {
            List<PlatformEmbedChatEventEntity> events = eventMapper.selectList(
                    Wrappers.<PlatformEmbedChatEventEntity>lambdaQuery()
                            .in(PlatformEmbedChatEventEntity::getSessionId, sessionIds)
                            .eq(PlatformEmbedChatEventEntity::getEventType, "MESSAGE")
                            .in(PlatformEmbedChatEventEntity::getRole, List.of("user", "assistant"))
                            .ge(PlatformEmbedChatEventEntity::getCreatedAt, observedAfter));
            for (PlatformEmbedChatEventEntity event : events == null ? List.<PlatformEmbedChatEventEntity>of() : events) {
                MessageCounts counts = countsBySession.computeIfAbsent(
                        event.getSessionId(),
                        ignored -> new MessageCounts());
                if ("user".equals(event.getRole())) {
                    counts.userMessages++;
                } else if ("assistant".equals(event.getRole())) {
                    counts.assistantMessages++;
                }
            }
        }

        for (PlatformEmbedSessionEntity session : sessions) {
            MessageCounts counts = countsBySession.getOrDefault(
                    session.getSessionId(),
                    new MessageCounts());
            if (StringUtils.hasText(session.getSdkVersion())
                    && counts.userMessages > 0
                    && counts.assistantMessages > 0) {
                return EmbedConversationEvidence.passed(
                        "ReachAI 已在当前任务的观测窗口内观察到授权 SDK/doctor 会话、用户消息和助手回复。",
                        safeEvidence(session, counts));
            }
        }

        PlatformEmbedSessionEntity latest = sessions.get(0);
        MessageCounts latestCounts = countsBySession.getOrDefault(
                latest.getSessionId(),
                new MessageCounts());
        String blocker;
        if (!StringUtils.hasText(latest.getSdkVersion())) {
            blocker = "最近的 Embed 会话没有上报 SDK 版本。";
        } else if (latestCounts.userMessages == 0) {
            blocker = "最近的 Embed 会话尚未观察到用户消息。";
        } else {
            blocker = "最近的 Embed 会话尚未观察到助手回复。";
        }
        return EmbedConversationEvidence.pending(
                blocker + " 请完成真实的入口、会话和消息链路后重新验证。",
                safeEvidence(latest, latestCounts));
    }

    /**
     * Returns causal Runtime trace candidates observed from assistant replies
     * in an exact post-task page session. Message content and user identity are
     * deliberately excluded.
     */
    public List<EmbedTraceCandidate> successfulTraceCandidates(
            String projectCode,
            String pageKey,
            LocalDateTime observedAfter) {
        if (!StringUtils.hasText(projectCode)
                || !StringUtils.hasText(pageKey)
                || observedAfter == null) {
            return List.of();
        }
        String expectedPageKey = pageKey.trim();
        List<PlatformEmbedSessionEntity> sessions = recentSessions(
                projectCode,
                expectedPageKey,
                observedAfter);
        if (sessions.isEmpty()) {
            return List.of();
        }

        Map<String, PlatformEmbedSessionEntity> sessionsById = new HashMap<>();
        for (PlatformEmbedSessionEntity session : sessions) {
            if (StringUtils.hasText(session.getSessionId())
                    && StringUtils.hasText(session.getSdkVersion())) {
                sessionsById.put(session.getSessionId(), session);
            }
        }
        if (sessionsById.isEmpty()) {
            return List.of();
        }

        List<PlatformEmbedChatEventEntity> events = defaultList(
                eventMapper.selectList(
                        Wrappers.<PlatformEmbedChatEventEntity>lambdaQuery()
                                .in(
                                        PlatformEmbedChatEventEntity::getSessionId,
                                        sessionsById.keySet())
                                .eq(
                                        PlatformEmbedChatEventEntity::getEventType,
                                        "MESSAGE")
                                .in(
                                        PlatformEmbedChatEventEntity::getRole,
                                        List.of("user", "assistant"))
                                .ge(
                                        PlatformEmbedChatEventEntity::getCreatedAt,
                                        observedAfter)));
        Map<String, LocalDateTime> firstUserMessageAt = new HashMap<>();
        for (PlatformEmbedChatEventEntity event : events) {
            if ("user".equals(event.getRole())
                    && event.getCreatedAt() != null) {
                firstUserMessageAt.merge(
                        event.getSessionId(),
                        event.getCreatedAt(),
                        (left, right) -> left.isBefore(right) ? left : right);
            }
        }

        return events.stream()
                .filter(event -> "assistant".equals(event.getRole()))
                .filter(event -> StringUtils.hasText(event.getTraceId()))
                .filter(event -> event.getCreatedAt() != null)
                .filter(event -> {
                    LocalDateTime userAt = firstUserMessageAt.get(
                            event.getSessionId());
                    return userAt != null
                            && !event.getCreatedAt().isBefore(userAt);
                })
                .map(event -> {
                    PlatformEmbedSessionEntity session =
                            sessionsById.get(event.getSessionId());
                    UiRequestEvidence uiRequest = uiRequestEvidence(
                            event.getPayloadJson());
                    return session == null
                            ? null
                            : new EmbedTraceCandidate(
                                    session.getProjectCode(),
                                    session.getPageKey(),
                                    session.getSessionId(),
                                    session.getPageInstanceId(),
                                    event.getTraceId().trim(),
                                    event.getCreatedAt(),
                                    uiRequest.observed(),
                                    uiRequest.component());
                })
                .filter(candidate -> candidate != null
                        && expectedPageKey.equals(candidate.pageKey()))
                .sorted(Comparator.comparing(
                        EmbedTraceCandidate::observedAt).reversed())
                .limit(SESSION_LOOKBACK_LIMIT)
                .toList();
    }

    private List<PlatformEmbedSessionEntity> recentSessions(
            String projectCode,
            String expectedPageKey,
            LocalDateTime observedAfter) {
        return defaultList(sessionMapper.selectList(
                Wrappers.<PlatformEmbedSessionEntity>lambdaQuery()
                        .eq(
                                PlatformEmbedSessionEntity::getProjectCode,
                                projectCode.trim())
                        .eq(
                                expectedPageKey != null,
                                PlatformEmbedSessionEntity::getPageKey,
                                expectedPageKey)
                        .ge(
                                PlatformEmbedSessionEntity::getCreatedAt,
                                observedAfter)
                        .orderByDesc(
                                PlatformEmbedSessionEntity::getCreatedAt)
                        .last("LIMIT " + SESSION_LOOKBACK_LIMIT)))
                .stream()
                .filter(session -> expectedPageKey == null
                        || expectedPageKey.equals(session.getPageKey()))
                .toList();
    }

    private static String normalizeOptional(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private UiRequestEvidence uiRequestEvidence(String payloadJson) {
        if (!StringUtils.hasText(payloadJson)) {
            return UiRequestEvidence.none();
        }
        try {
            JsonNode uiRequest = objectMapper.readTree(payloadJson)
                    .path("uiRequest");
            if (!uiRequest.isObject() || uiRequest.isEmpty()) {
                return UiRequestEvidence.none();
            }
            return new UiRequestEvidence(
                    true,
                    normalizeOptional(
                            uiRequest.path("component").asText(null)));
        } catch (Exception ignored) {
            return UiRequestEvidence.none();
        }
    }

    private static String safeEvidence(
            PlatformEmbedSessionEntity session,
            MessageCounts counts) {
        return "sessionId=" + safe(session.getSessionId())
                + "; sdkVersion=" + safe(session.getSdkVersion())
                + "; pageKey=" + safe(session.getPageKey())
                + "; route=" + safe(session.getRoute())
                + "; createdAt=" + safe(session.getCreatedAt())
                + "; userMessages=" + counts.userMessages
                + "; assistantMessages=" + counts.assistantMessages;
    }

    private static String safe(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static <T> List<T> defaultList(List<T> value) {
        return value == null ? List.of() : value;
    }

    public record EmbedConversationEvidence(
            boolean passed,
            String message,
            String evidence) {

        public static EmbedConversationEvidence passed(
                String message,
                String evidence) {
            return new EmbedConversationEvidence(true, message, evidence);
        }

        public static EmbedConversationEvidence pending(String message) {
            return pending(message, null);
        }

        public static EmbedConversationEvidence pending(
                String message,
                String evidence) {
            return new EmbedConversationEvidence(false, message, evidence);
        }
    }

    public record EmbedTraceCandidate(
            String projectCode,
            String pageKey,
            String sessionId,
            String pageInstanceId,
            String traceId,
            LocalDateTime observedAt,
            boolean uiRequestObserved,
            String uiRequestComponent) {
    }

    private record UiRequestEvidence(
            boolean observed,
            String component) {

        private static UiRequestEvidence none() {
            return new UiRequestEvidence(false, null);
        }
    }

    private static final class MessageCounts {
        private long userMessages;
        private long assistantMessages;
    }
}
