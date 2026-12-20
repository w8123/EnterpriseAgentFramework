package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.mcp.application.protocol.McpProtocolApplicationService.McpToolCallResult;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Shared tool descriptor, JSON Schema builders, argument validators, and safe error-boundary
 * response mappers for Platform MCP domain handlers.
 */
final class McpPlatformToolSupport {

    static final Set<String> SAFE_OWNER_ERROR_CODES = Set.of("CONSOLE_CAPABILITY_CONFIRMATION_REQUIRED",
            "CONSOLE_CAPABILITY_ACL_DENIED", "CONSOLE_CAPABILITY_NOT_EXECUTABLE",
            "CAPABILITY_PUBLISHED_CONTRACT_CHANGED", "BUSINESS_METHOD_EXECUTION_BINDING_CHANGED",
            "AGENT_DRAFT_CHANGED", "AGENT_DRAFT_INVALID", "WORKFLOW_PUBLICATION_CHANGED", "AGENT_DRAFT_REVISION_REQUIRED",
            "WORKFLOW_NOT_ACTIVE", "WORKFLOW_REPLACEMENT_INVALID", "MODEL_INSTANCE_NOT_ACTIVE", "NO_ACTIVE_LLM",
            "HTTP_API_CONFIRMATION_REQUIRED", "HTTP_API_ACL_DENIED", "HTTP_API_CONTRACT_CHANGED",
            "HTTP_API_CONNECTION_CHANGED", "HTTP_API_CREDENTIAL_CHANGED", "HTTP_API_CREDENTIAL_REVISION_UNAVAILABLE",
            McpPlatformKnowledgeImportService.STATE_CHANGED, McpPlatformSkillGovernanceService.STATE_CHANGED,
            "SKILL_MARKET_REQUEST_INVALID", "SKILL_MARKET_DISABLED", "SKILL_MARKET_SOURCE_UNSUPPORTED", "SKILL_MARKET_UPSTREAM_UNAVAILABLE",
            "SKILL_MARKET_REMOTE_PACKAGE_TOO_LARGE", "SKILL_MARKET_SOURCE_CHANGED", McpPlatformToolAclService.STATE_CHANGED,
            McpPlatformBusinessSystemChangeService.STATE_CHANGED, McpPlatformKnowledgeChunkService.STATE_CHANGED,
            McpPlatformModelChangeService.STATE_CHANGED, McpPlatformModelAccountService.STATE_CHANGED, McpPlatformModelAccountService.IN_USE,
            McpPlatformPublicationService.STATE_CHANGED, McpPlatformAutomationService.STATE_CHANGED, McpPlatformRunOpsService.STATE_CHANGED,
            McpPlatformAccountService.STATE_CHANGED, McpPlatformAccountService.SELF_CHANGE, McpPlatformBusinessIndexService.STATE_CHANGED,
            McpPlatformAgentLifecycleService.STATE_CHANGED, McpPlatformIdentityMappingService.STATE_CHANGED,
            McpPlatformIdentityMappingService.SELF_CHANGE, McpPlatformKnowledgeBaseService.STATE_CHANGED,
            McpPlatformCapabilityReviewService.STATE_CHANGED, McpPlatformEmbedService.STATE_CHANGED,
            McpPlatformWorkflowCredentialService.STATE_CHANGED,
            McpPlatformAgentWorkflowService.STATE_CHANGED, McpPlatformPageWorkflowDeliveryService.STATE_CHANGED,
            McpPlatformPromptGovernanceService.STATE_CHANGED,
            McpPlatformExtendedWorkflowOpsService.PAGE_COPILOT_STATE_CHANGED,
            McpPlatformExtendedWorkflowOpsService.ACTIVITY_INSIGHT_STATE_CHANGED,
            McpPlatformExtendedWorkflowOpsService.BUSINESS_USER_STATE_CHANGED,
            McpPlatformExtendedWorkflowOpsService.WORKFLOW_SDK_PARAM_STATE_CHANGED,
            McpPlatformExtendedWorkflowOpsService.WORKFLOW_EXTERNAL_API_KEY_STATE_CHANGED,
            "CATALOG_ENRICHMENT_CHANGED", "CATALOG_SUBJECT_INVALID", "CATALOG_RESOURCE_INVALID", "AUTOMATION_REVISION_CONFLICT",
            "AUTOMATION_REVISION_REQUIRED", "AUTOMATION_ARCHIVED", "AUTOMATION_OCCURRENCE_NOT_FOUND", "AUTOMATION_SCHEDULE_INVALID",
            "AUTOMATION_TRIGGER_INVALID", "AUTOMATION_TARGET_INVALID", "AUTOMATION_TARGET_REQUIRED", "AUTOMATION_POLICY_INVALID",
            "AUTOMATION_TIME_ZONE_INVALID", "AUTOMATION_PROJECT_MISMATCH", "AUTOMATION_TARGET_VERSION_UNAVAILABLE", "AUTOMATION_REQUEST_INVALID",
            "AUTOMATION_SCHEDULE_REQUIRED", "AUTOMATION_SCHEDULE_EXHAUSTED", "MCP_PUBLICATION_NAME_CONFLICT", "MCP_PUBLICATION_EMPTY",
            "MCP_IRREVERSIBLE_ACKNOWLEDGEMENT_REQUIRED", "MCP_PUBLICATION_ARCHIVED", "MCP_PUBLICATION_ITEM_NOT_FOUND",
            "MCP_PUBLICATION_NOT_FOUND", "MCP_PUBLICATION_NO_REVISION", "MCP_PUBLICATION_ROLLBACK_NOT_ALLOWED",
            "MCP_PUBLICATION_TRANSITION_INVALID", "MCP_REVISION_NOT_FOUND",
            "BUSINESS_SYSTEM_OPERATION_BLOCKED");

    private McpPlatformToolSupport() {
    }

    record Tool(String name, String description, String permission, Map<String, Object> properties,
                List<String> required, boolean readOnly) {
        // Only adapt a mandatory, unambiguous project ID. Optional IDs can have platform-wide semantics.
        boolean acceptsProjectReference() {
            return required.contains("projectId") && !properties.containsKey("projectCode");
        }

        List<String> unconditionalFields() {
            return acceptsProjectReference() ? required.stream().filter(key -> !key.equals("projectId")).toList() : required;
        }

        Tool(String name, String description, String permission, Map<String, Object> properties,
             List<String> required) {
            this(name, description, permission, properties, required, true);
        }
    }

    static Map<String, Object> text(String description) {
        return Map.of("type", "string", "description", description);
    }

    static Map<String, Object> integer(String description) {
        return Map.of("type", "integer", "description", description);
    }

    static Map<String, Object> patchProperties() {
        Map<String, Object> operation = new LinkedHashMap<>();
        operation.put("type", "object");
        operation.put("properties", Map.of(
                "op", Map.of("type", "string", "enum", List.of("ADD_NODE", "UPDATE_NODE", "DELETE_NODE",
                        "ADD_EDGE", "UPDATE_EDGE", "DELETE_EDGE", "SET_ENTRY_NODE", "SET_EXIT_NODES",
                        "SET_INPUT_SCHEMA", "SET_ENV", "SET_CONVERSATION_VARIABLES")),
                "node", Map.of("type", "object", "description", "ADD_NODE 的 GraphSpec 节点"), "nodeId", text("节点标识"),
                "patch", Map.of("type", "object", "description", "UPDATE_NODE、UPDATE_EDGE 的合并字段，或 SET_INPUT_SCHEMA / SET_ENV 的完整对象"),
                "edge", Map.of("type", "object"), "edgeId", text("连线标识"),
                "entryNodeId", text("入口节点标识"), "exitNodeIds", Map.of("type", "array", "items", Map.of("type", "string")),
                "conversationVariables", Map.of("type", "array", "items", Map.of("type", "object"), "description", "SET_CONVERSATION_VARIABLES 的会话变量定义列表")));
        operation.put("required", List.of("op"));
        operation.put("additionalProperties", false);
        return Map.of("workflowId", text("Workflow 标识"), "baseRevision", text("读取工作副本得到的 revision"),
                "operations", Map.of("type", "array", "minItems", 1, "maxItems", 128, "items", operation),
                "autoLayout", Map.of("type", "boolean", "description", "是否重新布局；默认保留现有画布布局"),
                "reason", text("变更说明"));
    }

    static Map<String, Object> businessInvocationProperties() {
        return Map.of("qualifiedName", text("业务方法完整标识"), "invocationId", text("本次调用的 UUID"),
                "expectedContractHash", text("上下文中的 currentContractHash"),
                "expectedExecutionRevision", text("上下文中的 executionRevision"),
                "input", McpPlatformInputSchemas.dynamic("从业务方法调用上下文读取输入契约，按契约提供"));
    }

    static Map<String, Object> httpInvocationProperties() {
        return Map.of("apiId", integer("API 编号"), "invocationId", text("本次调用的 UUID"),
                "expectedContractHash", text("API 的 acceptedContractHash"),
                "expectedSourceSetRevision", text("API 的 sourceSetRevision"),
                "connectionRevision", integer("有效连接的 revision"),
                "expectedCredentialRevision", text("连接的 credentialRevision；有凭据时必填"),
                "pathParams", McpPlatformInputSchemas.dynamic("按已接纳的 HTTP API 契约提供路径变量"),
                "queryParams", McpPlatformInputSchemas.dynamic("按已接纳的 HTTP API 契约提供查询参数"),
                "body", Map.of("description", "按 API 契约提供的请求体"));
    }

    static Map<String, Object> knowledgeSettingsProperties(boolean approval) {
        var properties = new LinkedHashMap<String, Object>();
        properties.put("kbCode", text("知识库编码"));
        properties.put("baseRevision", text("当前设置上下文中的 revision"));
        properties.put("changes", Map.of("type", "object", "minProperties", 1, "additionalProperties", false, "properties", knowledgeSettingsFields()));
        if (approval) properties.put("invocationId", text("本次请求的小写 UUID，用于找回原审批"));
        return properties;
    }

    static Map<String, Object> knowledgeSettingsFields() {
        return Map.ofEntries(
                Map.entry("name", Map.of("type", "string", "minLength", 1, "maxLength", 128)),
                Map.entry("description", Map.of("type", List.of("string", "null"), "maxLength", 512)),
                Map.entry("rerankModelInstanceId", Map.of("type", List.of("string", "null"), "maxLength", 64)),
                Map.entry("splitType", Map.of("type", "string", "enum", List.of("FIXED", "PARAGRAPH", "SEMANTIC"))),
                Map.entry("searchMode", Map.of("type", "string", "enum", List.of("hybrid", "vector", "keyword"))),
                Map.entry("chunkSize", Map.of("type", "integer", "minimum", 100, "maximum", 4000)),
                Map.entry("chunkOverlap", Map.of("type", "integer", "minimum", 0, "maximum", 1000)),
                Map.entry("topK", Map.of("type", "integer", "minimum", 1, "maximum", 20)),
                Map.entry("rerankEnabled", Map.of("type", "boolean")),
                Map.entry("similarityThreshold", Map.of("type", "number", "minimum", 0, "maximum", 1)),
                Map.entry("vectorWeight", Map.of("type", "number", "minimum", 0, "maximum", 1)),
                Map.entry("keywordWeight", Map.of("type", "number", "minimum", 0, "maximum", 1)));
    }

    static ResponseEntity<?> catalogPage(ObjectMapper objectMapper, ResponseEntity<?> response, int offset, int limit) {
        if (response == null || !response.getStatusCode().is2xxSuccessful()) return response;
        var data = objectMapper.valueToTree(response.getBody());
        if (data == null || !data.isArray()) return ResponseEntity.status(502).build();
        var items = objectMapper.createArrayNode();
        for (int index = Math.min(offset, data.size()); index < Math.min((long) offset + limit, data.size()); index++) items.add(data.get(index));
        return ResponseEntity.ok(Map.of("items", items, "offset", offset, "limit", limit, "total", data.size()));
    }

    static McpToolCallResult fromResponse(ResponseEntity<?> response) {
        if (response == null) return failed(502);
        if (!response.getStatusCode().is2xxSuccessful()) {
            if (response.getBody() instanceof Map<?, ?> body && body.get("code") instanceof String code
                    && code.startsWith("MCP_AI_CODING_")) {
                Map<String, Object> output = new LinkedHashMap<>();
                if (body.get("message") instanceof String message) output.put("message", message);
                return new McpToolCallResult(false, output, null, null, code);
            }
            if (response.getBody() instanceof Map<?, ?> body && body.get("code") instanceof String code
                    && SAFE_OWNER_ERROR_CODES.contains(code)) {
                return new McpToolCallResult(false, Map.of(), null, null, code);
            }
            return failed(response.getStatusCode().value());
        }
        if (response.getBody() instanceof Map<?, ?> body
                && body.get("code") instanceof Number code
                && code.intValue() >= 400
                && body.get("data") == null) {
            return failed(code.intValue());
        }
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("data", response.getBody());
        return new McpToolCallResult(true, output, null, null, null);
    }

    /** Only bounded, user-facing trial diagnostics may cross the protocol error boundary. */
    static McpToolCallResult fromWorkflowTrialResponse(ResponseEntity<?> response) {
        if (response == null) return failed(502);
        if (response.getStatusCode().is2xxSuccessful()) {
            Map<String, Object> output = new LinkedHashMap<>();
            output.put("data", response.getBody());
            String trace = response.getBody() instanceof Map<?, ?> body && body.get("traceId") instanceof String value
                    && value.matches("mcp-trial-[0-9a-f]{32}") ? value : null;
            return new McpToolCallResult(true, output, trace, trace, null);
        }
        if (!(response.getBody() instanceof Map<?, ?> body) || !(body.get("errorCode") instanceof String code)
                || !isSafeWorkflowTrialError(code)) return failed(response.getStatusCode().value());
        Map<String, Object> safe = new LinkedHashMap<>();
        copyTrialText(safe, "message", body.get("errorMessage"), 600);
        copyTrialText(safe, "failedNodeId", body.get("failedNodeId"), 128);
        copyTrialText(safe, "failedNodeName", body.get("failedNodeName"), 200);
        if (body.get("blockedNodes") instanceof List<?> nodes) {
            List<Map<String, Object>> bounded = new ArrayList<>();
            for (Object node : nodes) {
                if (bounded.size() == 20) break;
                if (!(node instanceof Map<?, ?> fields)) continue;
                Map<String, Object> item = new LinkedHashMap<>();
                for (String field : List.of("nodeId", "nodeName", "nodeType", "reason")) {
                    copyTrialText(item, field, fields.get(field), 200);
                }
                bounded.add(item);
            }
            safe.put("blockedNodes", bounded);
        }
        return new McpToolCallResult(false, safe, null, null, code);
    }

    static boolean isSafeWorkflowTrialError(String code) {
        return code != null && code.matches("(?:WORKFLOW_TRIAL|BUSINESS_METHOD_TRIAL|HTTP_API_TRIAL)_[A-Z0-9_]{1,70}");
    }

    private static void copyTrialText(Map<String, Object> target, String key, Object raw, int limit) {
        if (!(raw instanceof String value)) return;
        String clean = value.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "");
        target.put(key, clean.length() > limit ? clean.substring(0, limit) : clean);
    }

    static McpToolCallResult failed(int status) {
        return new McpToolCallResult(false, Map.of(), null, null, "MCP_TOOL_EXECUTION_HTTP_" + status);
    }

    static String requiredText(Map<String, Object> args, String name) {
        String value = optionalText(args, name);
        if (value == null) throw new McpDomainException("MCP_PARAMS_INVALID", name + " is required");
        return value;
    }

    /** Only the declared text fields reach the console request. */
    static Map<String, String> texts(Map<String, Object> args, String... names) {
        Map<String, String> values = new LinkedHashMap<>();
        for (String name : names) {
            String value = optionalText(args, name);
            if (value != null && value.length() > 2000) throw new McpDomainException("MCP_PARAMS_INVALID", name + " is too long");
            if (value != null) values.put(name, value);
        }
        return values;
    }

    static List<String> stringList(Map<String, Object> args, String name, int max) {
        if (!(args.get(name) instanceof List<?> values) || values.size() > max) throw new McpDomainException("MCP_PARAMS_INVALID", name + " must be a short list");
        List<String> result = new ArrayList<>();
        for (Object value : values) {
            if (!(value instanceof String text) || text.isBlank() || text.length() > 64) throw new McpDomainException("MCP_PARAMS_INVALID", name + " contains an invalid value");
            result.add(text.trim());
        }
        return result;
    }

    static List<Long> longList(Map<String, Object> args, String name) {
        Object raw = args.get(name);
        if (raw == null) return null;
        if (!(raw instanceof List<?> values) || values.size() > 50) throw new McpDomainException("MCP_PARAMS_INVALID", name + " must be a list of at most 50 ids");
        List<Long> result = new ArrayList<>();
        for (Object value : values) {
            if (!(value instanceof Number number) || number.longValue() < 1) throw new McpDomainException("MCP_PARAMS_INVALID", name + " must contain positive integers");
            result.add(number.longValue());
        }
        return result;
    }

    static List<Long> longList(Map<String, Object> arguments, String name, int max) {
        Object value = arguments.get(name);
        if (value == null) return List.of();
        if (!(value instanceof List<?> items) || items.size() > max) throw new IllegalArgumentException(name + " is invalid");
        List<Long> result = new ArrayList<>();
        for (Object item : items) {
            if (!(item instanceof Number number) || number.longValue() <= 0 || number.doubleValue() != number.longValue()) {
                throw new IllegalArgumentException(name + " is invalid");
            }
            result.add(number.longValue());
        }
        return result;
    }

    static Map<String, Object> requiredObject(Map<String, Object> args, String name) {
        Map<String, Object> value = objectArgument(args, name);
        if (value == null) throw new McpDomainException("MCP_PARAMS_INVALID", name + " is required");
        return value;
    }

    static Map<String, Object> objectArgument(Map<String, Object> args, String name) {
        Object rule = args.get(name);
        if (rule == null) return null;
        if (!(rule instanceof Map<?, ?> values)) throw new McpDomainException("MCP_PARAMS_INVALID", name + " must be an object");
        Map<String, Object> result = new LinkedHashMap<>();
        values.forEach((key, value) -> result.put(String.valueOf(key), value));
        return result;
    }

    static String enumText(Map<String, Object> args, String name, Set<String> allowed) {
        String value = requiredText(args, name);
        if (!allowed.contains(value)) throw new McpDomainException("MCP_PARAMS_INVALID", name + " is not supported");
        return value;
    }

    static String trialId(Map<String, Object> args) {
        String id = requiredText(args, "trialId");
        try {
            if (!UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException();
            return id;
        } catch (IllegalArgumentException invalid) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "trialId must be a canonical UUID");
        }
    }

    static String invocationId(Map<String, Object> args) {
        String id = requiredText(args, "invocationId");
        try {
            if (!UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException();
            return id;
        } catch (IllegalArgumentException invalid) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "invocationId must be a canonical UUID");
        }
    }

    static String utf8Text(Map<String, Object> args,
                           String name,
                           int maxBytes,
                           boolean allowEmpty) {
        Object raw = args.get(name);
        if (!(raw instanceof String value)) {
            throw new McpDomainException("MCP_PARAMS_INVALID", name + " is required");
        }
        if (!allowEmpty && value.isBlank()) {
            throw new McpDomainException("MCP_PARAMS_INVALID", name + " must not be blank");
        }
        if (value.getBytes(StandardCharsets.UTF_8).length > maxBytes) {
            throw new McpDomainException("MCP_PARAMS_INVALID", name + " exceeds maximum UTF-8 byte size");
        }
        return value;
    }

    static String optionalText(Map<String, Object> args, String name) {
        Object raw = args.get(name);
        if (raw == null) return null;
        if (!(raw instanceof String value) || value.isBlank() || value.length() > 256) {
            throw new McpDomainException("MCP_PARAMS_INVALID", name + " must be a non-empty string");
        }
        return value.trim();
    }

    static Long optionalLong(Map<String, Object> args, String name) {
        Object raw = args.get(name);
        if (raw == null) return null;
        if (!(raw instanceof Number)) throw new McpDomainException("MCP_PARAMS_INVALID", name + " must be an integer");
        try {
            long value = Long.parseLong(raw.toString());
            if (value > 0) return value;
        } catch (NumberFormatException ignored) {
            // Numeric values outside the signed long range and decimals are invalid.
        }
        throw new McpDomainException("MCP_PARAMS_INVALID", name + " must be a positive integer");
    }

    static int boundedInt(Map<String, Object> args, String name, int defaultValue, int maximum) {
        Long value = optionalLong(args, name);
        if (value == null) return defaultValue;
        if (value > maximum) throw new McpDomainException("MCP_PARAMS_INVALID", name + " exceeds its limit");
        return value.intValue();
    }

    static long requiredLong(Map<String, Object> args, String name) {
        Long value = optionalLong(args, name);
        if (value == null) throw new McpDomainException("MCP_PARAMS_INVALID", name + " is required");
        return value;
    }

    static long positiveLong(Map<String, Object> arguments, String name) {
        long value = requiredLong(arguments, name);
        if (value <= 0) throw new IllegalArgumentException(name + " is invalid");
        return value;
    }

    static Boolean optionalBoolean(Map<String, Object> args, String name) {
        Object raw = args.get(name);
        if (raw == null) return null;
        if (raw instanceof Boolean value) return value;
        throw new McpDomainException("MCP_PARAMS_INVALID", name + " must be boolean");
    }

    static int nonNegativeInt(Map<String, Object> args, String name, int defaultValue) {
        Object raw = args.get(name);
        if (raw == null) return defaultValue;
        if (!(raw instanceof Number)) throw new McpDomainException("MCP_PARAMS_INVALID", name + " must be an integer");
        try {
            long value = Long.parseLong(raw.toString());
            if (value >= 0 && value <= Integer.MAX_VALUE) return (int) value;
        } catch (NumberFormatException ignored) {
            // Decimals and out-of-range numbers are invalid.
        }
        throw new McpDomainException("MCP_PARAMS_INVALID", name + " must be a non-negative integer");
    }

    static String optionalRevision(Map<String, Object> args) {
        String revision = optionalText(args, "baseRevision");
        if (revision != null && !revision.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("invalid revision");
        return revision;
    }

    static String agentDraftRevision(Map<String, Object> args) {
        String revision = requiredText(args, "baseRevision");
        if (!revision.matches("[a-f0-9]{64}")) throw new McpDomainException("MCP_PARAMS_INVALID", "invalid Agent draft revision");
        return revision;
    }

    static Map<String, Object> credentialSecret(Map<String, Object> arguments, boolean required) {
        Object value = arguments.get("secret");
        if (value == null && !required) return null;
        if (!(value instanceof Map<?, ?> map) || map.isEmpty() || map.size() > 50) throw new IllegalArgumentException("secret is invalid");
        Map<String, Object> secret = new LinkedHashMap<>();
        map.forEach((key, item) -> secret.put(String.valueOf(key), item));
        return secret;
    }

    static long projectIdForCode(McpPlatformProtocolService ctx, PlatformAuthenticatedSession actor,
                                 Map<String, Object> args, String code) {
        if (args.containsKey("projectId")) return requiredLong(args, "projectId");
        return ctx.projects.resolveProjectId(actor, code).orElseThrow(() ->
                new McpDomainException("MCP_PARAMS_INVALID",
                        "找不到唯一可见的项目。请核对 projectCode 和项目权限，不要移除项目范围后重试。"));
    }

    static String projectCode(Map<String, Object> arguments) {
        String code = requiredText(arguments, "projectCode").trim();
        if (!code.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")) throw new IllegalArgumentException("projectCode is invalid");
        return code;
    }
}
