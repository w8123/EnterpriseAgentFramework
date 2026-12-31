package com.enterprise.ai.control.aiassist;

import com.enterprise.ai.common.agent.AgentBusinessSystem;
import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.client.model.ControlModelCatalogClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Control-owned, idempotent project copilot provisioning.
 *
 * <p>The console and project-key AI Coding API deliberately share this service
 * so Agent/Supervisor creation has one implementation and one set of defaults.
 * Browser code and task handoff prompts never receive a project-level key.</p>
 */
@Service
public class ControlProjectAgentProvisioningService {

    static final String DEFAULT_PAGE_COPILOT_DESCRIPTION =
            "这个系统的 AI 助手，帮员工查询和办理系统里的业务。";
    static final String DEFAULT_PAGE_COPILOT_SYSTEM_PROMPT =
            "你是当前项目的页面副驾驶 Supervisor。理解用户请求并制定计划，"
                    + "从允许的 Workflow 中选择一个或多个作为 Tool 执行。"
                    + "用户要求操作页面、在页面上筛选或读取可见行时，优先检索已审核的页面操作并执行。"
                    + "明确要求改变页面时，后台查询不能替代页面操作。只有收到页面成功回执才能说页面已更新。"
                    + "只需业务数据时优先使用已授权的业务接口。需要专属流程时使用已绑定的 Workflow。"
                    + "名称、说明和回复默认使用简体中文；Token、MCP、AI、Agent、"
                    + "Supervisor、Workflow、Tool、API、SDK 等熟知专业术语和技术标识可保留英文。";
    private final CapabilityProjectOnboardingClient capabilityClient;
    private final RuntimeProxyClient runtimeClient;
    private final ControlModelCatalogClient modelCatalogClient;
    private final ControlProjectAgentProvisioningDraftGateway drafts;
    private final ObjectMapper json;

    public ControlProjectAgentProvisioningService(
            CapabilityProjectOnboardingClient capabilityClient,
            RuntimeProxyClient runtimeClient,
            ControlModelCatalogClient modelCatalogClient,
            ControlProjectAgentProvisioningDraftGateway drafts,
            ObjectMapper json) {
        this.capabilityClient = capabilityClient;
        this.runtimeClient = runtimeClient;
        this.modelCatalogClient = modelCatalogClient;
        this.drafts = drafts;
        this.json = json;
    }

    public Map<String, Object> provision(
            Long projectId,
            Map<String, ?> request) {
        Map<String, Object> project =
                capabilityClient.getOnboardingProjectById(projectId);
        if (project == null) throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_GATEWAY, "Project lookup is unavailable");
        String projectCode = stringValue(project.get("projectCode"));
        if (projectId == null || projectId < 1 || !Objects.equals(projectId, nullableLongValue(project.get("id")))
                || !StringUtils.hasText(projectCode)) throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_GATEWAY, "Project lookup returned an incomplete or different project");
        var access = drafts.open(projectId, projectCode);
        String keySlug = pageCopilotKeySlug(projectCode, projectId);
        String modelInstanceId = resolveSupervisorModelInstanceId(
                stringValue(request == null ? null : request.get("modelInstanceId")));
        RuntimeObject agent = findOrCreateAgent(
                projectId,
                projectCode,
                keySlug,
                stringValue(project.get("name")));
        RuntimeObject supervisorConfig = ensureActiveSupervisorConfig(
                agent.id(),
                modelInstanceId,
                access,
                request != null && Boolean.TRUE.equals(request.get("embeddedChatOnly")));

        Map<String, Object> provisionedAgent =
                new LinkedHashMap<>(agent.body());
        provisionedAgent.put(
                "activeConfigVersionId",
                supervisorConfig.body().get("id"));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("schema", "agent-provisioning.v2");
        body.put("agent", provisionedAgent);
        body.put("supervisorConfig", supervisorConfig.body());
        body.put(
                "workflowTools",
                listValue(supervisorConfig.body().get("tools")));
        body.put("createdAgent", agent.created());
        body.put(
                "createdSupervisorConfig",
                supervisorConfig.created());
        describeScope(projectCode, supervisorConfig.body(), body);
        return body;
    }

    // A successfully provisioned Agent can still have no direct tools. Never republish it on retry.
    private void describeScope(String projectCode, Map<String, Object> active, Map<String, Object> result) {
        if (!"PROJECT_CAPABILITIES".equals(active.get("toolCatalogMode"))) return;
        var config = stringValue(active.get("configJson"));
        try {
            var root = json.readTree(StringUtils.hasText(config) ? config : "{}");
            var discovery = root.path("businessDiscovery");
            if (!root.isObject() || !discovery.isMissingNode() && !discovery.isObject()) {
                result.put("businessScopeStatus", "UNKNOWN");
                return;
            }
            var scope = AgentCapabilityScope.selection(discovery, projectCode);
            var pins = AgentBusinessSystem.ownerEnabled(discovery) ? scope.pins() : null;
            int size = pins == null ? 0 : pins.size();
            result.put("businessScopeStatus", size == 0 ? "EMPTY" : "PINNED");
            result.put("businessScopeSize", size);
            if (size == 0) {
                result.put("businessScopeNotice", "助手已创建，当前未固定任何本项目业务工具。请在「业务能力 → 更多 → 内部应用工具」中勾选「允许内部应用使用」和「授权本系统助手」，"
                        + "保存所需范围，按需审核页面操作，再到 Agent 能力管理按当前目录重新选择，保存草稿并发布。");
            }
        } catch (JsonProcessingException | IllegalArgumentException malformed) {
            result.put("businessScopeStatus", "UNKNOWN");
        }
    }

    public static String pageCopilotKeySlug(
            String projectCode,
            Long projectId) {
        String source = StringUtils.hasText(projectCode)
                ? projectCode.trim()
                : "project-" + projectId;
        return source.toLowerCase()
                .replaceAll("[^a-z0-9_-]+", "-")
                .replaceAll("-+", "-")
                .replaceAll("^-|-$", "") + "-page-copilot";
    }

    private RuntimeObject findOrCreateAgent(
            Long projectId,
            String projectCode,
            String keySlug,
            String projectName) {
        List<Map<String, Object>> agents =
                responseList(runtimeClient.listAgents(projectId, projectCode));
        Map<String, Object> existing = agents.stream()
                .filter(item -> Objects.equals(
                        keySlug,
                        stringValue(item.get("keySlug"))))
                .findFirst()
                .orElse(null);
        if (existing != null) {
            requireAgentProject(existing, projectId, projectCode);
            return new RuntimeObject(false, existing);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("projectId", projectId);
        body.put("projectCode", projectCode);
        body.put("keySlug", keySlug);
        body.put(
                "name",
                pageCopilotDisplayName(projectName, projectCode));
        body.put(
                "description",
                DEFAULT_PAGE_COPILOT_DESCRIPTION);
        body.put("visibility", "PROJECT");
        body.put("enabled", true);
        Map<String, Object> created = responseMap(runtimeClient.createAgent(body));
        requireAgentProject(created, projectId, projectCode);
        return new RuntimeObject(true, created);
    }

    private RuntimeObject ensureActiveSupervisorConfig(
            String agentId,
            String modelInstanceId,
            ControlProjectAgentProvisioningDraftGateway.Drafts access,
            boolean embeddedChatOnly) {
        if (!StringUtils.hasText(agentId)) {
            throw new IllegalArgumentException(
                    "Runtime did not return an Agent id");
        }
        Map<String, Object> context = access.context(agentId);
        Map<String, Object> base = context.get("base") instanceof Map<?, ?> map ? stringMap(map) : null;
        if (base != null && "ACTIVE".equals(base.get("status"))) return new RuntimeObject(false, base);
        List<Map<String, Object>> versions = base == null ? List.of()
                : responseList(ResponseEntity.ok(access.versions(agentId).get("versions")));
        Map<String, Object> active = versions.stream()
                .filter(item -> "ACTIVE".equalsIgnoreCase(
                        stringValue(item.get("status"))))
                .findFirst()
                .orElse(null);
        if (active != null) {
            if (!agentId.equals(active.get("agentId"))) throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_GATEWAY, "Runtime returned another Agent's active config");
            return new RuntimeObject(false, active);
        }
        if (base != null) throw new IllegalArgumentException(
                "Agent already has an unpublished draft; read and review it before saving or publishing. Provisioning never overwrites it.");

        Map<String, Object> draftRequest = new LinkedHashMap<>();
        draftRequest.put(
                "systemPrompt",
                DEFAULT_PAGE_COPILOT_SYSTEM_PROMPT);
        draftRequest.put("modelInstanceId", modelInstanceId);
        draftRequest.put("policyProfile", "STANDARD");
        // An initial chat integration must not pin the project's existing resources.
        draftRequest.put("toolCatalogMode", embeddedChatOnly ? "ALLOW_LIST" : "PROJECT_CAPABILITIES");
        draftRequest.put(
                "configJson",
                embeddedChatOnly ? "{\"source\":\"project-onboarding\",\"purpose\":\"page-copilot\"}"
                        : "{\"source\":\"project-onboarding\",\"purpose\":\"page-copilot\",\"routing\":\"supervisor-workflow-tools\",\"businessDiscovery\":{\"interfaces\":true,\"pages\":true,\"actions\":true,\"strategy\":\"AUTO\",\"threshold\":12}}");
        Map<String, Object> saved = access.save(agentId, stringValue(context.get("revision")), draftRequest);
        Map<String, Object> draft = stringMap((Map<?, ?>) saved.get("base"));
        Long configVersionId = nullableLongValue(draft.get("id"));
        if (configVersionId == null) {
            throw new IllegalArgumentException(
                    "Runtime did not return an Agent Supervisor config version id");
        }
        Map<String, Object> publishedContext = access.publish(agentId, stringValue(saved.get("revision")), configVersionId);
        Map<String, Object> published = stringMap((Map<?, ?>) publishedContext.get("base"));
        if (!"ACTIVE".equalsIgnoreCase(
                stringValue(published.get("status")))) {
            throw new IllegalArgumentException(
                    "Agent Supervisor config was not activated");
        }
        return new RuntimeObject(true, published);
    }

    private static Map<String, Object> stringMap(Map<?, ?> value) {
        Map<String, Object> result = new LinkedHashMap<>();
        value.forEach((key, item) -> result.put(String.valueOf(key), item));
        return result;
    }

    private static void requireAgentProject(Map<String, Object> agent, Long projectId, String code) {
        if (!StringUtils.hasText(stringValue(agent.get("id"))) || !Objects.equals(projectId, nullableLongValue(agent.get("projectId")))
                || !Objects.equals(code, agent.get("projectCode"))) throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_GATEWAY, "Runtime returned an Agent from an incomplete or different project");
    }

    private static String pageCopilotDisplayName(
            String projectName,
            String projectCode) {
        return firstText(projectName, projectCode, "项目")
                + " 助手";
    }

    public String resolveSupervisorModelInstanceId(
            String requestedModelInstanceId) {
        List<Map<String, Object>> activeModels =
                modelDataList(modelCatalogClient.list(null, "LLM", null))
                        .stream()
                        .filter(item -> "ACTIVE".equalsIgnoreCase(
                                stringValue(item.get("status"))))
                        .toList();
        if (StringUtils.hasText(requestedModelInstanceId)) {
            return activeModels.stream()
                    .filter(item -> requestedModelInstanceId.trim().equals(
                            stringValue(item.get("id"))))
                    .map(item -> requestedModelInstanceId.trim())
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Requested Agent Supervisor model is not an ACTIVE LLM instance: "
                                    + requestedModelInstanceId.trim()));
        }
        List<Map<String, Object>> preferred = activeModels.stream()
                .filter(item -> !isMockOrTestStubModel(item))
                .toList();
        List<Map<String, Object>> candidates = preferred.isEmpty() ? activeModels : preferred;
        List<String> ids = candidates.stream()
                .map(item -> stringValue(item.get("id")))
                .filter(StringUtils::hasText)
                .toList();
        if (ids.isEmpty()) throw new IllegalArgumentException(
                "No ACTIVE LLM model instance is available for the Agent Supervisor");
        String cheapest = cheapestPriced(ids);
        return cheapest != null ? cheapest : ids.get(0);
    }

    private static boolean isMockOrTestStubModel(Map<String, Object> item) {
        String name = stringValue(item.get("name"));
        String modelName = stringValue(item.get("modelName"));
        String lowerName = name == null ? "" : name.toLowerCase(java.util.Locale.ROOT);
        String lowerModel = modelName == null ? "" : modelName.toLowerCase(java.util.Locale.ROOT);
        return lowerName.startsWith("[wftest]") || lowerName.contains("mock") || lowerModel.startsWith("mock-");
    }

    /**
     * Without an explicit choice a new assistant takes the cheapest model the admin has priced, so
     * connecting a system never quietly starts on the most expensive one. Unpriced models are skipped.
     */
    private String cheapestPriced(List<String> activeIds) {
        List<Map<String, Object>> prices;
        try {
            prices = modelDataList(modelCatalogClient.prices());
        } catch (RuntimeException unavailable) {
            return null;
        }
        String best = null;
        java.math.BigDecimal bestCost = null;
        for (Map<String, Object> price : prices) {
            String id = stringValue(price.get("modelInstanceId"));
            java.math.BigDecimal input = decimal(price.get("inputPricePerMillion"));
            java.math.BigDecimal output = decimal(price.get("outputPricePerMillion"));
            if (!activeIds.contains(id) || input == null || output == null) continue;
            java.math.BigDecimal cost = input.add(output);
            if (bestCost == null || cost.compareTo(bestCost) < 0) {
                best = id;
                bestCost = cost;
            }
        }
        return best;
    }

    private static java.math.BigDecimal decimal(Object value) {
        if (value == null) return null;
        try {
            return new java.math.BigDecimal(String.valueOf(value));
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> responseList(
            ResponseEntity<Object> response) {
        Object body = response == null ? null : response.getBody();
        if (response == null || !response.getStatusCode().is2xxSuccessful() || !(body instanceof Collection<?> collection))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_GATEWAY, "Runtime Agent list is unavailable");
        if (collection.stream().anyMatch(item -> !(item instanceof Map<?, ?>)))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_GATEWAY, "Runtime returned a malformed Agent list");
        return collection.stream().map(item -> (Map<String, Object>) item).toList();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> modelDataList(
            ResponseEntity<Map<String, Object>> response) {
        Object body = response == null ? null : response.getBody();
        if (response == null || !response.getStatusCode().is2xxSuccessful() || !(body instanceof Map<?, ?> map))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_GATEWAY, "Model catalog is unavailable");
        Object data = map.get("data");
        if (data instanceof Collection<?> collection) {
            return collection.stream()
                    .filter(Map.class::isInstance)
                    .map(item -> (Map<String, Object>) item)
                    .toList();
        }
        return List.of();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> responseMap(
            ResponseEntity<Object> response) {
        Object body = response == null ? null : response.getBody();
        if (response == null || !response.getStatusCode().is2xxSuccessful() || !(body instanceof Map<?, ?>))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_GATEWAY, "Runtime Agent result is unconfirmed; read current state before retrying");
        return (Map<String, Object>) body;
    }

    private static List<?> listValue(Object value) {
        return value instanceof List<?> list ? list : List.of();
    }

    private static Long nullableLongValue(Object value) {
        if (value instanceof Number number) {
            try { return new java.math.BigDecimal(number.toString()).longValueExact(); }
            catch (ArithmeticException | NumberFormatException malformed) { return null; }
        }
        if (value instanceof String text && StringUtils.hasText(text)) {
            return Long.valueOf(text.trim());
        }
        return null;
    }

    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String firstText(String... values) {
        if (values != null) {
            for (String value : values) {
                if (StringUtils.hasText(value)) {
                    return value.trim();
                }
            }
        }
        return null;
    }

    private record RuntimeObject(
            boolean created,
            Map<String, Object> body) {
        String id() {
            return body == null ? null : stringValue(body.get("id"));
        }
    }
}
