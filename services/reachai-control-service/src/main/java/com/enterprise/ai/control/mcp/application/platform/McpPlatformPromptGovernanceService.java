package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.identity.PlatformAiApprovalService;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.mcp.application.port.McpPlatformProjectStorePort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformPromptRegistryPort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformPromptRegistryPort.Operation;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Coordinates Prompt Registry read/render/owner-approved publication & label promotion,
 * plus read-only inspection of project-isolated entity stores ({@code ReachStore}).
 */
@Service
@RequiredArgsConstructor
public class McpPlatformPromptGovernanceService {

    public static final String STATE_CHANGED = "PROMPT_REGISTRY_CHANGED";
    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {
    };

    private final McpPlatformPromptRegistryPort prompts;
    private final McpPlatformProjectStorePort projectStores;
    private final PlatformAiApprovalService approvals;
    private final ObjectMapper json;

    public ResponseEntity<?> callPromptRead(ConnectionIdentity actor,
                                            Operation operation,
                                            String projectCode,
                                            String promptKey,
                                            Map<String, Object> arguments) {
        return prompts.call(actor.session(), operation, projectCode, promptKey, arguments);
    }

    public ResponseEntity<?> callStoreRead(ConnectionIdentity actor,
                                           McpPlatformProjectStorePort.Operation operation,
                                           String projectCode,
                                           Map<String, Object> arguments) {
        return projectStores.call(actor.session(), operation, projectCode, arguments);
    }

    public ResponseEntity<?> requestPromptChange(ConnectionIdentity actor,
                                                 String operation,
                                                 String projectCode,
                                                 String promptKey,
                                                 String label,
                                                 Integer version,
                                                 Map<String, Object> fields,
                                                 String invocationId) {
        Map<String, Object> frozen;
        try {
            frozen = snapshot(actor, operation, projectCode, promptKey, label, version, fields);
        } catch (RuntimeException refused) {
            return refusal(refused);
        }
        frozen.put("invocationId", invocationId);
        return ResponseEntity.ok(approvals.prepare(
                actor,
                PlatformAiApprovalService.PROMPT_REGISTRY_CHANGE,
                "PROMPT:" + projectCode + ":" + promptKey,
                frozen));
    }

    public ResponseEntity<?> executeApprovedPromptChange(ConnectionIdentity actor, String approvalId) {
        var claim = approvals.claim(actor, approvalId, PlatformAiApprovalService.PROMPT_REGISTRY_CHANGE);
        var frozen = claim.arguments();
        String op;
        String projectCode;
        String promptKey;
        Map<String, Object> command;
        try {
            op = (String) frozen.get("operation");
            projectCode = (String) frozen.get("projectCode");
            promptKey = (String) frozen.get("promptKey");
            if (!("PROMPT:" + projectCode + ":" + promptKey).equals(claim.subject())) {
                throw changed();
            }
            command = json.convertValue(frozen.get("command"), MAP);
            String label = (String) command.get("label");
            Integer ver = command.get("version") instanceof Number n ? n.intValue() : null;
            @SuppressWarnings("unchecked")
            Map<String, Object> fields = command.get("fields") instanceof Map<?, ?> m
                    ? (Map<String, Object>) m : null;
            var latest = snapshot(actor, op, projectCode, promptKey, label, ver, fields);
            latest.put("invocationId", frozen.get("invocationId"));
            if (!json.valueToTree(latest).equals(json.valueToTree(frozen))) {
                throw changed();
            }
        } catch (RuntimeException denied) {
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_PRE_DISPATCH_FAILED");
            return refusal(denied);
        }

        ResponseEntity<?> response;
        try {
            if ("PUBLISH_VERSION".equals(op)) {
                @SuppressWarnings("unchecked")
                Map<String, Object> fields = command.get("fields") instanceof Map<?, ?> m
                        ? (Map<String, Object>) m : Map.of();
                response = prompts.call(actor.session(), Operation.PUBLISH_VERSION, projectCode, promptKey, fields);
            } else if ("ASSIGN_LABEL".equals(op)) {
                response = prompts.call(actor.session(), Operation.ASSIGN_LABEL, projectCode, promptKey,
                        Map.of("label", command.get("label"), "version", command.get("version")));
            } else {
                throw new IllegalArgumentException("unsupported prompt operation");
            }
        } catch (ResponseStatusException rejected) {
            if (!rejected.getStatusCode().is4xxClientError()) {
                return unknown(actor, approvalId, projectCode, promptKey);
            }
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_PROMPT_CHANGE_REJECTED");
            return ResponseEntity.status(rejected.getStatusCode()).build();
        } catch (IllegalArgumentException rejected) {
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_PROMPT_CHANGE_REJECTED");
            return ResponseEntity.badRequest().build();
        } catch (RuntimeException uncertain) {
            return unknown(actor, approvalId, projectCode, promptKey);
        }
        if (response != null && response.getStatusCode().is4xxClientError()) {
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_PROMPT_CHANGE_REJECTED");
            return ResponseEntity.status(response.getStatusCode()).build();
        }
        if (response == null || !response.getStatusCode().is2xxSuccessful()) {
            return unknown(actor, approvalId, projectCode, promptKey);
        }
        approvals.finish(actor, approvalId, "SUCCEEDED", null);
        return response;
    }

    private Map<String, Object> snapshot(ConnectionIdentity actor,
                                         String rawOperation,
                                         String projectCode,
                                         String promptKey,
                                         String label,
                                         Integer version,
                                         Map<String, Object> fields) {
        if (!StringUtils.hasText(projectCode) || !projectCode.matches("[a-z0-9][a-z0-9_-]{0,95}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid projectCode");
        }
        if (!StringUtils.hasText(promptKey) || !promptKey.matches("[a-z][a-z0-9_.-]{1,95}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid promptKey");
        }
        String op = rawOperation == null ? "" : rawOperation.trim().toUpperCase(Locale.ROOT);
        if (!List.of("PUBLISH_VERSION", "ASSIGN_LABEL").contains(op)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "operation must be PUBLISH_VERSION or ASSIGN_LABEL");
        }

        ResponseEntity<?> listRes = prompts.call(actor.session(), Operation.LIST, projectCode, null, Map.of());
        JsonNode templatesNode = unwrapApiResultData(listRes);
        int currentLatestVersion = 0;
        Map<String, Object> currentLabels = Map.of();
        if (!templatesNode.isArray()) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        for (JsonNode tpl : templatesNode) {
            if (!tpl.path("promptKey").isTextual() || tpl.path("promptKey").textValue().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
            }
            if (!promptKey.equals(tpl.path("promptKey").textValue())) continue;
            JsonNode latest = tpl.path("latestVersion");
            if (currentLatestVersion != 0 || !latest.isIntegralNumber() || !latest.canConvertToInt()
                    || latest.intValue() < 1 || !tpl.path("labels").isObject()) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
            }
            currentLatestVersion = latest.intValue();
            currentLabels = json.convertValue(tpl.get("labels"), MAP);
        }

        Map<String, Object> command = new LinkedHashMap<>();
        if ("PUBLISH_VERSION".equals(op)) {
            if (fields == null || fields.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "fields are required for PUBLISH_VERSION");
            }
            command.put("fields", fields);
        } else {
            if (!StringUtils.hasText(label) || !label.trim().matches("[a-z][a-z0-9_-]{1,31}")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "valid label is required for ASSIGN_LABEL");
            }
            if (version == null || version < 1 || version > currentLatestVersion) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "target version does not exist in prompt template");
            }
            command.put("label", label.trim());
            command.put("version", version);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("contractVersion", 1);
        result.put("operation", op);
        result.put("projectCode", projectCode);
        result.put("promptKey", promptKey);
        result.put("expectedLatestVersion", currentLatestVersion);
        result.put("expectedLabels", currentLabels);
        result.put("command", command);
        try {
            return json.readValue(json.writeValueAsBytes(result), MAP);
        } catch (Exception invalid) {
            throw changed();
        }
    }

    private JsonNode unwrapApiResultData(ResponseEntity<?> response) {
        if (response == null || !response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
            throw new ResponseStatusException(
                    response == null ? HttpStatus.SERVICE_UNAVAILABLE
                    : response.getStatusCode().is2xxSuccessful() ? HttpStatus.BAD_GATEWAY : response.getStatusCode());
        }
        Object body = response.getBody();
        if (body instanceof ApiResult<?> api) {
            if (api.getCode() != 200) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, api.getMessage());
            }
            return json.valueToTree(api.getData());
        }
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
    }

    private static ResponseStatusException changed() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Prompt template state changed");
    }

    private static ResponseEntity<?> refusal(RuntimeException failure) {
        int status = failure instanceof ResponseStatusException denied ? denied.getStatusCode().value()
                : failure instanceof FeignException remote && remote.status() > 0 ? remote.status()
                : failure instanceof IllegalArgumentException ? 400 : 503;
        return status == 409
                ? ResponseEntity.status(409).body(Map.of("code", STATE_CHANGED))
                : ResponseEntity.status(status).build();
    }

    private ResponseEntity<?> unknown(ConnectionIdentity actor,
                                      String approvalId,
                                      String projectCode,
                                      String promptKey) {
        approvals.finish(actor, approvalId, "UNKNOWN", "PLATFORM_APPROVAL_EXECUTION_UNKNOWN");
        return ResponseEntity.accepted().body(Map.of(
                "status", "UNKNOWN",
                "approvalId", approvalId,
                "projectCode", projectCode,
                "promptKey", promptKey,
                "message", "提示词变更执行结果未确认，请先用 reachai_prompt_versions 查询版本与标签，不要直接新建申请重试。"));
    }
}
