package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpEgressPolicy;
import com.enterprise.ai.runtime.execution.interaction.WorkflowApprovalWebhookPort;
import com.enterprise.ai.runtime.execution.interaction.WorkflowWebhookSignatureSupport;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Signed asynchronous webhook dispatcher for project-driven Workflow lifecycle events and
 * external HITL approval card notifications (Standard JSON / Feishu / DingTalk / WeCom).
 */
@Component
public class RuntimeWorkflowWebhookDispatcher implements WorkflowApprovalWebhookPort {

    private static final Logger log = LoggerFactory.getLogger(RuntimeWorkflowWebhookDispatcher.class);
    public static final Set<String> SUPPORTED_FORMATS = Set.of("standard", "feishu", "dingtalk", "wecom");
    private static final int MAX_ATTEMPTS = 2;

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final boolean allowPrivateHosts;
    private volatile WorkflowHttpEgressPolicy egressPolicy;
    private volatile WorkflowHttpClient workflowHttpClient;
    private volatile String publicBaseUrl;
    private final ExecutorService executor = new ThreadPoolExecutor(
            2,
            8,
            60L,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(256),
            r -> {
                Thread t = new Thread(r, "reachai-wf-webhook");
                t.setDaemon(true);
                return t;
            },
            (task, pool) -> log.warn("Workflow webhook executor queue full; dropping async webhook task"));

    @Autowired
    public RuntimeWorkflowWebhookDispatcher(ObjectMapper objectMapper) {
        this(objectMapper, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build(), false);
        this.workflowHttpClient = new WorkflowHttpClient(objectMapper, WorkflowHttpEgressPolicy.productionDefault(), null);
    }

    public RuntimeWorkflowWebhookDispatcher(ObjectMapper objectMapper, HttpClient httpClient, boolean allowPrivateHosts) {
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.allowPrivateHosts = allowPrivateHosts;
    }

    @Autowired(required = false)
    public void setEgressPolicy(WorkflowHttpEgressPolicy egressPolicy) {
        this.egressPolicy = egressPolicy;
        if (egressPolicy != null && !allowPrivateHosts && this.workflowHttpClient == null) {
            this.workflowHttpClient = new WorkflowHttpClient(objectMapper, egressPolicy, null);
        }
    }

    @Autowired(required = false)
    public void setWorkflowHttpClient(WorkflowHttpClient workflowHttpClient) {
        this.workflowHttpClient = workflowHttpClient;
    }

    @Autowired(required = false)
    public void setPublicBaseUrl(
            @org.springframework.beans.factory.annotation.Value(
                    "${reachai.public-base-url:${REACHAI_MCP_HUB_PUBLIC_BASE_URL:${REACHAI_PUBLIC_URL:}}}")
            String publicBaseUrl) {
        this.publicBaseUrl = normalizePublicBaseUrl(publicBaseUrl);
    }

    public record CallbackConfig(String url, String secret, String format, String projectCode, boolean untrustedExternalCaller) {
        public CallbackConfig(String url, String secret, String format) {
            this(url, secret, format, null, false);
        }

        public CallbackConfig(String url, String secret, String format, String projectCode) {
            this(url, secret, format, projectCode, false);
        }
    }

    public record ApprovalNotification(
            String interactionId,
            String title,
            String message,
            String workflowId,
            String workflowName,
            String projectCode,
            String runnerName,
            String assignees,
            String expiresAt,
            String callbackPath) {
    }

    public static String normalizeFormat(String rawFormat) {
        if (!StringUtils.hasText(rawFormat)) return "standard";
        String lower = rawFormat.trim().toLowerCase(Locale.ROOT);
        if (!SUPPORTED_FORMATS.contains(lower)) {
            throw new RuntimeProjectWorkflowExecutionService.ExecutionException(
                    400, "WORKFLOW_WEBHOOK_FORMAT_INVALID",
                    "webhookFormat must be one of standard, feishu, dingtalk, wecom");
        }
        return lower;
    }

    public void validateCallbackUrl(String rawUrl) {
        validateCallbackUrl(rawUrl, null);
    }

    public void validateCallbackUrl(String rawUrl, String projectCode) {
        if (!StringUtils.hasText(rawUrl)) return;
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (Exception ex) {
            throw new RuntimeProjectWorkflowExecutionService.ExecutionException(
                    400, "WORKFLOW_WEBHOOK_URL_INVALID", "callbackUrl is not a valid URI");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"https".equals(scheme) && !"http".equals(scheme)) {
            throw new RuntimeProjectWorkflowExecutionService.ExecutionException(
                    400, "WORKFLOW_WEBHOOK_URL_INVALID", "callbackUrl must use http or https");
        }
        if (StringUtils.hasText(uri.getUserInfo()) || !StringUtils.hasText(uri.getHost())) {
            throw new RuntimeProjectWorkflowExecutionService.ExecutionException(
                    400, "WORKFLOW_WEBHOOK_URL_INVALID", "callbackUrl must have a valid host without credentials");
        }
        if (!allowPrivateHosts) {
            com.enterprise.ai.runtime.execution.http.WorkflowHttpEgressPolicy policy = this.egressPolicy;
            if (policy != null) {
                try {
                    policy.validateUri(rawUrl, projectCode);
                } catch (com.enterprise.ai.runtime.execution.http.WorkflowHttpEgressPolicy.WorkflowHttpEgressException ex) {
                    throw new RuntimeProjectWorkflowExecutionService.ExecutionException(
                            400, "WORKFLOW_WEBHOOK_URL_BLOCKED", ex.getMessage());
                }
            } else {
                checkPublicHost(uri.getHost());
            }
        }
    }

    public void dispatchAsync(CallbackConfig config,
                              String eventName,
                              RuntimeProjectWorkflowExecutionService.ExecutionView view) {
        if (config == null || !StringUtils.hasText(config.url()) || view == null) {
            return;
        }
        executor.submit(() -> deliverSync(config, eventName, view));
    }

    public boolean deliverSync(CallbackConfig config,
                               String eventName,
                               RuntimeProjectWorkflowExecutionService.ExecutionView view) {
        if (config == null || !StringUtils.hasText(config.url()) || view == null) {
            return false;
        }
        try {
            String callerProjectCode = config.untrustedExternalCaller()
                    ? null
                    : (StringUtils.hasText(config.projectCode()) ? config.projectCode() : view.projectCode());
            validateCallbackUrl(config.url(), callerProjectCode);
            String format = normalizeFormat(config.format());
            Map<String, Object> payload = buildPayload(format, eventName, view);
            String body = objectMapper.writeValueAsString(payload);
            String timestamp = String.valueOf(Instant.now().getEpochSecond());

            for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
                Map<String, String> headers = new LinkedHashMap<>();
                headers.put("Content-Type", "application/json; charset=utf-8");
                headers.put("X-ReachAI-Webhook-Event", eventName);
                headers.put("X-ReachAI-Webhook-Timestamp", timestamp);
                headers.put("X-ReachAI-Execution-Id", view.executionId());
                if (StringUtils.hasText(config.secret())) {
                    headers.put("X-ReachAI-Webhook-Signature",
                            "sha256=" + signHmacSha256(config.secret(), timestamp + "\n" + body));
                }
                try {
                    int status = sendWebhookPost(config.url().trim(), headers, body, callerProjectCode);
                    if (status >= 200 && status < 300) {
                        return true;
                    }
                    if (status >= 400 && status < 500) {
                        log.warn("Workflow webhook rejected with HTTP {} for executionId={}", status, view.executionId());
                        return false;
                    }
                } catch (Exception ex) {
                    if (attempt == MAX_ATTEMPTS) {
                        log.warn("Workflow webhook delivery failed for executionId={}: {}", view.executionId(), ex.getMessage());
                        return false;
                    }
                }
                try {
                    Thread.sleep(250L * attempt);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        } catch (Exception ex) {
            log.warn("Workflow webhook skipped for executionId={}: {}", view.executionId(), ex.getMessage());
        }
        return false;
    }

    public static Map<String, Object> buildPayload(String format,
                                                   String eventName,
                                                   RuntimeProjectWorkflowExecutionService.ExecutionView view) {
        String normalized = StringUtils.hasText(format) ? format.trim().toLowerCase(Locale.ROOT) : "standard";
        return switch (normalized) {
            case "feishu" -> buildFeishuCard(eventName, view);
            case "dingtalk" -> buildDingTalkCard(eventName, view);
            case "wecom" -> buildWeComMarkdown(eventName, view);
            default -> buildStandardEnvelope(eventName, view);
        };
    }

    @Override
    public void dispatchApprovalNotificationAsync(WorkflowApprovalWebhookPort.CallbackConfig config,
                                                  WorkflowApprovalWebhookPort.ApprovalNotification notification) {
        if (config == null || notification == null) {
            return;
        }
        dispatchApprovalNotificationAsync(
                new CallbackConfig(config.url(), config.secret(), config.format(), config.projectCode(), false),
                new ApprovalNotification(
                        notification.interactionId(),
                        notification.title(),
                        notification.message(),
                        notification.workflowId(),
                        notification.workflowName(),
                        notification.projectCode(),
                        notification.runnerName(),
                        notification.assignees(),
                        notification.expiresAt(),
                        notification.callbackPath()));
    }

    public void dispatchApprovalNotificationAsync(CallbackConfig config, ApprovalNotification notification) {
        if (config == null || !StringUtils.hasText(config.url()) || notification == null) {
            return;
        }
        executor.submit(() -> deliverApprovalNotificationSync(config, notification));
    }

    public boolean deliverApprovalNotificationSync(CallbackConfig config, ApprovalNotification notification) {
        if (config == null || !StringUtils.hasText(config.url()) || notification == null) {
            return false;
        }
        try {
            String callerProjectCode = config.untrustedExternalCaller()
                    ? null
                    : (StringUtils.hasText(config.projectCode()) ? config.projectCode() : notification.projectCode());
            validateCallbackUrl(config.url(), callerProjectCode);
            String format = normalizeFormat(config.format());
            Map<String, Object> payload = buildApprovalCardPayload(format, notification, this.publicBaseUrl);
            String body = objectMapper.writeValueAsString(payload);
            String timestamp = String.valueOf(Instant.now().getEpochSecond());
            for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
                Map<String, String> headers = new LinkedHashMap<>();
                headers.put("Content-Type", "application/json; charset=utf-8");
                headers.put("X-ReachAI-Webhook-Event", "workflow.approval.pending");
                headers.put("X-ReachAI-Webhook-Timestamp", timestamp);
                headers.put("X-ReachAI-Interaction-Id", notification.interactionId());
                if (StringUtils.hasText(config.secret())) {
                    headers.put("X-ReachAI-Webhook-Signature",
                            "sha256=" + signHmacSha256(config.secret(), timestamp + "\n" + body));
                }
                try {
                    int status = sendWebhookPost(config.url().trim(), headers, body, callerProjectCode);
                    if (status >= 200 && status < 300) return true;
                    if (status >= 400 && status < 500) {
                        log.warn("Approval notification webhook rejected with HTTP {} for interactionId={}",
                                status, notification.interactionId());
                        return false;
                    }
                } catch (Exception ex) {
                    if (attempt == MAX_ATTEMPTS) {
                        log.warn("Approval notification webhook failed for interactionId={}: {}",
                                notification.interactionId(), ex.getMessage());
                        return false;
                    }
                }
                try {
                    Thread.sleep(250L * attempt);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        } catch (Exception ex) {
            log.warn("Approval notification webhook skipped for interactionId={}: {}",
                    notification.interactionId(), ex.getMessage());
        }
        return false;
    }

    private int sendWebhookPost(String url, Map<String, String> headers, String body, String callerProjectCode)
            throws Exception {
        WorkflowHttpClient pinnedClient = this.workflowHttpClient;
        if (pinnedClient == null && !allowPrivateHosts) {
            WorkflowHttpEgressPolicy policy = this.egressPolicy != null
                    ? this.egressPolicy : WorkflowHttpEgressPolicy.productionDefault();
            pinnedClient = new WorkflowHttpClient(objectMapper, policy, null);
        }
        if (pinnedClient != null) {
            WorkflowExecutionIdentity callerIdentity = StringUtils.hasText(callerProjectCode)
                    ? WorkflowExecutionIdentity.fromProjectWorkflowApi(
                            callerProjectCode.trim(), null, callerProjectCode.trim(), "webhook:" + callerProjectCode.trim())
                    : WorkflowExecutionIdentity.untrustedDebug();
            WorkflowHttpClient.HttpExecutionResult res = pinnedClient.execute(
                    new WorkflowHttpClient.HttpExecutionRequest(
                            "POST", url, Map.of(), headers, "json", body, 10_000, null, callerIdentity, null, false));
            if (res.statusCode() <= 0) {
                throw new IllegalStateException("Webhook delivery transport failed: " + res.code());
            }
            return res.statusCode();
        }
        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        headers.forEach(reqBuilder::header);
        HttpResponse<String> response = httpClient.send(
                reqBuilder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return response.statusCode();
    }

    public static Map<String, Object> buildApprovalCardPayload(String format, ApprovalNotification n) {
        return buildApprovalCardPayload(format, n, null);
    }

    public static Map<String, Object> buildApprovalCardPayload(
            String format, ApprovalNotification n, String publicBaseUrl) {
        String normalized = StringUtils.hasText(format) ? format.trim().toLowerCase(Locale.ROOT) : "standard";
        String approvalUrl = buildApprovalPageUrl(publicBaseUrl, n.interactionId());
        Map<String, Object> envelope = buildApprovalStandardEnvelope(n, approvalUrl);
        String heading = "[ReachAI 待审批] " + (StringUtils.hasText(n.title()) ? n.title() : "人工确认");
        String md = approvalCardMarkdown(n, approvalUrl);
        return switch (normalized) {
            case "feishu" -> {
                Map<String, Object> card = new LinkedHashMap<>();
                card.put("config", Map.of("wide_screen_mode", true));
                card.put("header", Map.of(
                        "title", Map.of("tag", "plain_text", "content", heading),
                        "template", "orange"));
                List<Map<String, Object>> elements = new java.util.ArrayList<>();
                elements.add(Map.of("tag", "markdown", "content", md));
                if (StringUtils.hasText(approvalUrl)) {
                    elements.add(Map.of("tag", "action", "actions", List.of(
                            Map.of(
                                    "tag", "button",
                                    "text", Map.of("tag", "plain_text", "content", "在手机端 / 控制台打开审批"),
                                    "type", "primary",
                                    "url", approvalUrl))));
                }
                elements.add(Map.of("tag", "note", "elements", List.of(
                        Map.of("tag", "plain_text",
                                "content", "签名回调接口: POST " + n.callbackPath()))));
                card.put("elements", List.copyOf(elements));
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("msg_type", "interactive");
                payload.put("card", card);
                payload.put("reachai", envelope);
                yield payload;
            }
            case "dingtalk" -> {
                Map<String, Object> actionCard = new LinkedHashMap<>();
                actionCard.put("title", heading);
                actionCard.put("text", "### " + heading + "\n\n" + md);
                if (StringUtils.hasText(approvalUrl)) {
                    actionCard.put("singleTitle", "打开 ReachAI 处理审批");
                    actionCard.put("singleURL", approvalUrl);
                }
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("msgtype", "actionCard");
                payload.put("actionCard", actionCard);
                payload.put("reachai", envelope);
                yield payload;
            }
            case "wecom" -> {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("msgtype", "markdown");
                payload.put("markdown", Map.of("content", "### " + heading + "\n" + md));
                payload.put("reachai", envelope);
                yield payload;
            }
            default -> envelope;
        };
    }

    private static Map<String, Object> buildApprovalStandardEnvelope(ApprovalNotification n, String approvalUrl) {
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("event", "workflow.approval.pending");
        env.put("timestamp", Instant.now().toString());
        env.put("interactionId", n.interactionId());
        env.put("title", n.title());
        env.put("message", n.message());
        if (StringUtils.hasText(n.workflowId())) env.put("workflowId", n.workflowId());
        if (StringUtils.hasText(n.workflowName())) env.put("workflowName", n.workflowName());
        if (StringUtils.hasText(n.projectCode())) env.put("projectCode", n.projectCode());
        if (StringUtils.hasText(n.runnerName())) env.put("runnerName", n.runnerName());
        if (StringUtils.hasText(n.assignees())) env.put("assignees", n.assignees());
        if (StringUtils.hasText(n.expiresAt())) env.put("expiresAt", n.expiresAt());
        env.put("callbackPath", n.callbackPath());
        if (StringUtils.hasText(approvalUrl)) env.put("approvalUrl", approvalUrl);
        return env;
    }

    private static String approvalCardMarkdown(ApprovalNotification n, String approvalUrl) {
        StringBuilder sb = new StringBuilder();
        if (StringUtils.hasText(n.workflowName())) sb.append("- **工作流**: ").append(n.workflowName()).append('\n');
        if (StringUtils.hasText(n.runnerName())) sb.append("- **发起人**: ").append(n.runnerName()).append('\n');
        if (StringUtils.hasText(n.assignees())) sb.append("- **指派审批人**: ").append(n.assignees()).append('\n');
        if (StringUtils.hasText(n.expiresAt())) sb.append("- **截止时间**: ").append(n.expiresAt()).append('\n');
        sb.append("- **审批编号**: `").append(n.interactionId()).append("`\n");
        if (StringUtils.hasText(n.message())) {
            String summary = n.message().length() > 1000 ? n.message().substring(0, 1000) + "..." : n.message();
            sb.append("\n").append(summary).append('\n');
        }
        if (StringUtils.hasText(approvalUrl)) {
            sb.append("\n[打开 ReachAI 处理此项审批](").append(approvalUrl).append(")\n");
        }
        sb.append("\n回调接口: `POST ").append(n.callbackPath()).append("`（支持 `approve` / `reject`）");
        return sb.toString().trim();
    }

    static String buildApprovalPageUrl(String publicBaseUrl, String interactionId) {
        String normalizedBase = normalizePublicBaseUrl(publicBaseUrl);
        if (!StringUtils.hasText(normalizedBase) || !StringUtils.hasText(interactionId)) {
            return null;
        }
        return normalizedBase + "/me/ai-approvals?tab=workflows&interactionId="
                + java.net.URLEncoder.encode(interactionId.trim(), StandardCharsets.UTF_8);
    }

    private static String normalizePublicBaseUrl(String raw) {
        if (!StringUtils.hasText(raw)) return null;
        String trimmed = raw.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if ((!"http".equals(scheme) && !"https".equals(scheme)) || !StringUtils.hasText(uri.getHost())) {
                return null;
            }
            return trimmed;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    public static String signHmacSha256(String secret, String message) {
        return WorkflowWebhookSignatureSupport.signHmacSha256(secret, message);
    }

    public static String eventNameForStatus(RuntimeProjectWorkflowExecutionService.ExecutionView view) {
        if (view == null || view.status() == null) return "workflow.updated";
        return switch (view.status()) {
            case "WAITING_INPUT" -> "HUMAN_APPROVAL".equals(view.nodeType())
                    ? "workflow.waiting_approval" : "workflow.waiting_input";
            case "COMPLETED" -> "workflow.completed";
            case "CANCELLED" -> "workflow.cancelled";
            case "FAILED" -> "workflow.failed";
            default -> "workflow.updated";
        };
    }

    private static Map<String, Object> buildStandardEnvelope(
            String eventName, RuntimeProjectWorkflowExecutionService.ExecutionView view) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("event", eventName);
        envelope.put("timestamp", Instant.now().toString());
        envelope.put("executionId", view.executionId());
        envelope.put("traceId", view.traceId());
        envelope.put("projectCode", view.projectCode());
        envelope.put("workflowId", view.workflowId());
        envelope.put("workflowCode", view.workflowCode());
        envelope.put("versionId", view.versionId());
        envelope.put("status", view.status());
        envelope.put("success", view.success());
        envelope.put("waiting", view.waiting());
        envelope.put("code", view.code());
        if (view.businessKey() != null) envelope.put("businessKey", view.businessKey());
        if (view.idempotencyKey() != null) envelope.put("idempotencyKey", view.idempotencyKey());
        if (view.nodeId() != null) envelope.put("nodeId", view.nodeId());
        if (view.nodeType() != null) envelope.put("nodeType", view.nodeType());
        if (view.interactionId() != null) envelope.put("interactionId", view.interactionId());
        if (view.answer() != null) envelope.put("answer", view.answer());
        if (view.structuredOutput() != null) envelope.put("structuredOutput", view.structuredOutput());
        if (view.uiRequest() != null) envelope.put("uiRequest", view.uiRequest());
        if (view.errorMessage() != null) envelope.put("errorMessage", view.errorMessage());
        return envelope;
    }

    private static Map<String, Object> buildFeishuCard(
            String eventName, RuntimeProjectWorkflowExecutionService.ExecutionView view) {
        String title = cardTitle(eventName, view);
        String template = "WAITING_INPUT".equals(view.status()) ? "orange"
                : ("COMPLETED".equals(view.status()) ? "green" : "red");
        Map<String, Object> header = Map.of(
                "title", Map.of("tag", "plain_text", "content", title),
                "template", template);
        Map<String, Object> body = Map.of(
                "tag", "markdown",
                "content", cardMarkdownSummary(eventName, view));
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("config", Map.of("wide_screen_mode", true));
        card.put("header", header);
        card.put("elements", List.of(body));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("msg_type", "interactive");
        payload.put("card", card);
        payload.put("reachai", buildStandardEnvelope(eventName, view));
        return payload;
    }

    private static Map<String, Object> buildDingTalkCard(
            String eventName, RuntimeProjectWorkflowExecutionService.ExecutionView view) {
        String title = cardTitle(eventName, view);
        Map<String, Object> actionCard = new LinkedHashMap<>();
        actionCard.put("title", title);
        actionCard.put("text", "### " + title + "\n\n" + cardMarkdownSummary(eventName, view));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("msgtype", "actionCard");
        payload.put("actionCard", actionCard);
        payload.put("reachai", buildStandardEnvelope(eventName, view));
        return payload;
    }

    private static Map<String, Object> buildWeComMarkdown(
            String eventName, RuntimeProjectWorkflowExecutionService.ExecutionView view) {
        String title = cardTitle(eventName, view);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("msgtype", "markdown");
        payload.put("markdown", Map.of("content", "### " + title + "\n" + cardMarkdownSummary(eventName, view)));
        payload.put("reachai", buildStandardEnvelope(eventName, view));
        return payload;
    }

    private static String cardTitle(String eventName, RuntimeProjectWorkflowExecutionService.ExecutionView view) {
        String wf = StringUtils.hasText(view.workflowCode()) ? view.workflowCode() : view.workflowId();
        return switch (eventName) {
            case "workflow.waiting_approval" -> "[ReachAI 待审批] " + wf;
            case "workflow.waiting_input" -> "[ReachAI 待补充输入] " + wf;
            case "workflow.completed" -> "[ReachAI 流程已完成] " + wf;
            case "workflow.cancelled" -> "[ReachAI 流程已取消] " + wf;
            default -> "[ReachAI 流程状态更新] " + wf;
        };
    }

    private static String cardMarkdownSummary(String eventName, RuntimeProjectWorkflowExecutionService.ExecutionView view) {
        StringBuilder sb = new StringBuilder();
        sb.append("- **状态**: ").append(view.status()).append('\n');
        sb.append("- **执行编号**: `").append(view.executionId()).append("`\n");
        if (StringUtils.hasText(view.businessKey())) {
            sb.append("- **业务单号**: `").append(view.businessKey()).append("`\n");
        }
        if (StringUtils.hasText(view.interactionId())) {
            sb.append("- **交互/审批编号**: `").append(view.interactionId()).append("`\n");
        }
        if (StringUtils.hasText(view.answer())) {
            String snippet = view.answer().length() > 300 ? view.answer().substring(0, 300) + "..." : view.answer();
            sb.append("- **摘要**: ").append(snippet).append('\n');
        }
        if (StringUtils.hasText(view.errorMessage())) {
            sb.append("- **错误**: ").append(view.errorMessage()).append('\n');
        }
        if ("workflow.waiting_approval".equals(eventName) || "workflow.waiting_input".equals(eventName)) {
            sb.append("\n可调用 `POST /api/project-workflows/")
                    .append(view.projectCode()).append("/executions/")
                    .append(view.executionId()).append("/signal` 推动流程继续。");
        }
        return sb.toString().trim();
    }

    private static void checkPublicHost(String host) {
        String lower = host.toLowerCase(Locale.ROOT);
        if ("localhost".equals(lower) || lower.endsWith(".local") || lower.endsWith(".internal")
                || "169.254.169.254".equals(lower) || "metadata.google.internal".equals(lower)) {
            throw new RuntimeProjectWorkflowExecutionService.ExecutionException(
                    400, "WORKFLOW_WEBHOOK_URL_BLOCKED", "callbackUrl target host is not allowed");
        }
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            for (InetAddress addr : addresses) {
                if (addr.isAnyLocalAddress() || addr.isLoopbackAddress()
                        || addr.isLinkLocalAddress() || addr.isSiteLocalAddress()
                        || addr.isMulticastAddress()) {
                    throw new RuntimeProjectWorkflowExecutionService.ExecutionException(
                            400, "WORKFLOW_WEBHOOK_URL_BLOCKED", "callbackUrl must not resolve to a private or local address");
                }
            }
        } catch (RuntimeProjectWorkflowExecutionService.ExecutionException blocked) {
            throw blocked;
        } catch (Exception ignored) {
            // Unresolvable hostnames fail safely at delivery time rather than crashing validation if DNS is restricted.
        }
    }
}
