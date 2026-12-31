package com.enterprise.ai.control.mcp.api.protocol;

import com.enterprise.ai.control.mcp.api.protocol.McpProtocolRequestGuard.ProtocolMode;
import com.enterprise.ai.control.mcp.application.employee.AiToolSetupInstructions;
import com.enterprise.ai.control.mcp.application.employee.McpEmployeeProtocolService;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.EmployeeAuditRequest;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.EmployeeCallResult;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.EmployeeSession;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.SystemSession;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformAiManagedCardService;
import com.enterprise.ai.control.mcp.application.platform.McpPlatformProtocolService;
import com.enterprise.ai.control.mcp.application.protocol.McpProtocolApplicationService;
import com.enterprise.ai.control.mcp.application.protocol.McpWorkflowBinding;
import com.enterprise.ai.control.mcp.application.protocol.McpProtocolApplicationService.McpAuthenticatedSession;
import com.enterprise.ai.control.mcp.application.protocol.McpProtocolApplicationService.McpToolCallResult;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import com.enterprise.ai.control.mcp.infrastructure.McpHubProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Dual MCP protocol adapter over the frozen publication application service. */
@RestController
public class McpEndpointController {

    private static final String SERVER_INFO_META = "io.modelcontextprotocol/serverInfo";

    private final McpProtocolRequestGuard guard;
    private final McpProtocolApplicationService service;
    private final McpHubProperties properties;
    private final ObjectMapper objectMapper;
    private final McpAuditPayloadSanitizer auditPayloadSanitizer;
    private final McpEmployeeProtocolService employeeService;
    private final McpPlatformProtocolService platformService;
    private final McpApprovalApp approvalApp;
    private final PlatformAiManagedCardService managedCards;

    public McpEndpointController(McpProtocolRequestGuard guard,
                                 McpProtocolApplicationService service,
                                 McpHubProperties properties,
                                 ObjectMapper objectMapper,
                                 McpAuditPayloadSanitizer auditPayloadSanitizer,
                                 McpEmployeeProtocolService employeeService,
                                 McpPlatformProtocolService platformService,
                                 McpApprovalApp approvalApp,
                                 PlatformAiManagedCardService managedCards) {
        this.guard = guard;
        this.service = service;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.auditPayloadSanitizer = auditPayloadSanitizer;
        this.employeeService = employeeService;
        this.platformService = platformService;
        this.approvalApp = approvalApp;
        this.managedCards = managedCards;
    }

    @GetMapping("/mcp/manifest")
    public ResponseEntity<Map<String, Object>> manifest() {
        if (!properties.isEnabled()) return ResponseEntity.notFound().build();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", properties.getServerName());
        body.put("supportedProtocolVersions", properties.supportedProtocolVersions());
        body.put("transport", Map.of("type", "streamable-http", "url", "/mcp"));
        body.put("capabilities", capabilities(false));
        return ResponseEntity.ok(body);
    }

    /** No resumable SSE stream is offered; POST remains the single endpoint. */
    @GetMapping({"/mcp", AiToolSetupInstructions.EMPLOYEE_ENDPOINT_PATH, "/mcp/platform"})
    public ResponseEntity<Map<String, Object>> streamNotSupported() {
        if (!properties.isEnabled()) return ResponseEntity.notFound().build();
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .header(HttpHeaders.ALLOW, "POST")
                .body(Map.of("code", "MCP_SSE_NOT_SUPPORTED"));
    }

    @PostMapping("/mcp")
    public ResponseEntity<?> jsonRpc(HttpServletRequest httpRequest,
                                     @RequestBody(required = false) Map<String, Object> body) {
        return handle(httpRequest, body, token -> new ClientCaller(service.authenticate(token)),
                new ClientCaller(null));
    }

    /** An employee's personal connection from their own AI tool; same protocol, employee identity. */
    @PostMapping(AiToolSetupInstructions.EMPLOYEE_ENDPOINT_PATH)
    public ResponseEntity<?> employeeJsonRpc(HttpServletRequest httpRequest,
                                             @RequestBody(required = false) Map<String, Object> body) {
        return handle(httpRequest, body, token -> new EmployeeCaller(employeeService.authenticate(token)),
                new EmployeeCaller(null));
    }

    /** Platform-user connections have their own credential domain and tool catalog. */
    @PostMapping("/mcp/platform")
    public ResponseEntity<?> platformJsonRpc(HttpServletRequest httpRequest,
                                             @RequestBody(required = false) Map<String, Object> body) {
        return handle(httpRequest, body, token -> new PlatformCaller(platformService.authenticate(token)),
                new PlatformCaller(null));
    }

    private ResponseEntity<?> handle(HttpServletRequest httpRequest, Map<String, Object> body,
                                     Function<String, Caller> authenticate, Caller anonymous) {
        long startedAt = System.nanoTime();
        String remoteIp = httpRequest.getRemoteAddr();
        Caller caller = anonymous;
        String method = text(body == null ? null : body.get("method"));
        String toolName = bodyToolName(body);
        try {
            guard.open(httpRequest);
            McpProtocolRequestGuard.ValidatedRequest request = guard.validate(httpRequest, body,
                    anonymous instanceof PlatformCaller && approvalApp.enabled());
            caller = authenticate.apply(guard.bearerToken(httpRequest));
            method = request.method();
            toolName = text(request.params().get("name"));
            DispatchResult dispatched = dispatch(caller, request);
            if (dispatched.publishedName() != null) {
                // Preserve the tools/call audit event consumed by usage reports, employee history and Skill capture.
                method = "tools/call";
                toolName = dispatched.publishedName();
            }
            caller.audit(method, toolName, body, dispatched.response(),
                    dispatched.executionSuccess(), dispatched.errorCategory(), dispatched.errorCode(),
                    dispatched.traceId(), dispatched.runId(), startedAt, remoteIp);
            if (dispatched.notification()) {
                return ResponseEntity.accepted()
                        .header(McpProtocolRequestGuard.PROTOCOL_VERSION_HEADER,
                                protocolVersion(request.mode()))
                        .build();
            }
            return ResponseEntity.ok()
                    .header(McpProtocolRequestGuard.PROTOCOL_VERSION_HEADER,
                            protocolVersion(request.mode()))
                    .body(dispatched.response());
        } catch (McpDomainException failure) {
            McpProtocolError category = McpProtocolError.of(failure);
            Map<String, Object> response = error(
                    extractId(body), category.jsonRpcCode(failure.code()), category.safeMessage());
            caller.audit(method, toolName, body, response, false, category.name(), failure.code(),
                    null, null, startedAt, remoteIp);
            return ResponseEntity.status(category.httpStatus()).body(response);
        } catch (RuntimeException unexpected) {
            McpProtocolError category = McpProtocolError.INTERNAL;
            Map<String, Object> response = error(
                    extractId(body), category.jsonRpcCode("MCP_INTERNAL_ERROR"), category.safeMessage());
            caller.audit(method, toolName, body, response, false, category.name(),
                    "MCP_INTERNAL_ERROR", null, null, startedAt, remoteIp);
            return ResponseEntity.status(category.httpStatus()).body(response);
        }
    }

    private DispatchResult dispatch(Caller caller,
                                    McpProtocolRequestGuard.ValidatedRequest request) {
        boolean review = caller instanceof PlatformCaller && approvalApp.enabled();
        return switch (request.method()) {
            case "initialize" -> ok(success(request.id(), initializeResult(caller.instructions(), review)), request);
            case "notifications/initialized" -> DispatchResult.notificationResult();
            case "server/discover" -> ok(success(request.id(), discoveryResult(review)), request);
            case "resources/list", "resources/templates/list", "resources/read" -> {
                if (!review) throw new McpDomainException("MCP_METHOD_NOT_FOUND", "method not found");
                Map<String, Object> result = new LinkedHashMap<>(approvalApp.resourceResult(request.method(), request.params()));
                addModernMeta(result, request.mode());
                yield ok(success(request.id(), result), request);
            }
            case "tools/list" -> {
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("tools", caller.visibleTools());
                addModernMeta(result, request.mode());
                yield ok(success(request.id(), result), request);
            }
            case "tools/call", McpWorkflowBinding.METHOD -> toolsCall(caller, request);
            default -> throw new McpDomainException("MCP_METHOD_NOT_FOUND", "method not found");
        };
    }

    private DispatchResult toolsCall(Caller caller,
                                     McpProtocolRequestGuard.ValidatedRequest request) {
        Map<String, Object> input = arguments(request.params().get("arguments"));
        McpToolCallResult result;
        if (McpWorkflowBinding.METHOD.equals(request.method())) {
            try {
                result = caller.callWorkflow(McpWorkflowBinding.from(request.params()), input);
            } catch (McpDomainException denied) {
                if (!denied.code().startsWith("MCP_WORKFLOW_BINDING_")) throw denied;
                result = new McpToolCallResult(false, Map.of(), null, null, denied.code());
            }
        } else {
            result = caller.callTool(text(request.params().get("name")), input);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        if (result.success()) {
            payload.put("content", List.of(Map.of("type", "text", "text", toJson(result.output()))));
            payload.put("structuredContent", result.output());
            payload.put("isError", false);
        } else {
            String code = result.errorCode() == null ? "MCP_TOOL_EXECUTION_FAILED" : result.errorCode();
            // Only approval, memory, AI Coding task and Platform gateway schema hints carry messages written by ReachAI; runtime output stays private.
            Object message = (code.startsWith("MCP_APPROVAL_") || code.startsWith("MCP_MEMORY_")
                    || code.startsWith("MCP_AI_CODING_") || code.startsWith("MCP_GATEWAY_")) && result.output() != null
                    ? result.output().get("message") : null;
            Map<String, Object> structured = new LinkedHashMap<>();
            structured.put("errorCode", code);
            if (message != null) structured.put("message", message);
            if (!(caller instanceof PlatformCaller)
                    && com.enterprise.ai.common.capability.CapabilityInvocationResponse.BUSINESS_REFUSED.equals(code)
                    && result.output() != null && result.output().size() == 1
                    && result.output().get("publicMessage") instanceof String refusal && !refusal.isBlank() && refusal.length() <= 240) {
                structured.put("publicMessage", refusal);
                message = refusal;
            }
            String effectiveToolName = result.publishedName() != null
                    ? result.publishedName() : text(request.params().get("name"));
            if (caller instanceof PlatformCaller && "reachai_workflow_trial_read_only".equals(effectiveToolName)
                    && McpPlatformProtocolService.isSafeWorkflowTrialError(code)
                    && result.output() != null && !result.output().isEmpty()) {
                structured.put("details", result.output());
            }
            boolean structuredText = false;
            if (caller instanceof PlatformCaller && code.startsWith("MCP_GATEWAY_") && result.output() != null) {
                for (String safeKey : List.of("tool", "expectedExecutor", "expectedStage",
                        "detail", "required", "inputSchema", "permissionsOutdated")) {
                    if (result.output().containsKey(safeKey)) structured.put(safeKey, result.output().get(safeKey));
                }
                structuredText = true;
            }
            payload.put("content", List.of(Map.of("type", "text",
                    "text", structuredText ? toJson(structured) : (message == null ? code : code + ": " + message))));
            payload.put("structuredContent", structured);
            payload.put("isError", true);
        }
        Map<String, Object> meta = new LinkedHashMap<>();
        putIfPresent(meta, "reachai/runId", result.runId());
        putIfPresent(meta, "reachai/traceId", result.traceId());
        if (request.mode() == ProtocolMode.MODERN) meta.put(SERVER_INFO_META, serverInfo());
        if (!meta.isEmpty()) payload.put("_meta", meta);
        String errorCategory = result.success() ? null
                : (result.errorCode() != null && (result.errorCode().startsWith("MCP_WORKFLOW_BINDING_")
                        || "MCP_GATEWAY_EXECUTOR_MISMATCH".equals(result.errorCode()))
                ? McpProtocolError.POLICY.name()
                : (result.errorCode() != null && result.errorCode().startsWith("MCP_GATEWAY_")
                        ? McpProtocolError.PROTOCOL.name() : McpProtocolError.RUNTIME.name()));
        return new DispatchResult(success(request.id(), payload), false, result.success(),
                errorCategory, result.errorCode(),
                result.traceId(), result.runId(), result.publishedName());
    }

    private Map<String, Object> initializeResult(String instructions, boolean review) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("protocolVersion", properties.getLegacyProtocolVersion());
        result.put("capabilities", capabilities(review));
        result.put("serverInfo", serverInfo());
        if (instructions != null && !instructions.isBlank()) result.put("instructions", instructions);
        return result;
    }

    private Map<String, Object> discoveryResult(boolean review) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("resultType", "complete");
        result.put("supportedVersions", List.of(properties.getModernProtocolVersion()));
        result.put("capabilities", capabilities(review));
        result.put("ttlMs", 300_000);
        result.put("cacheScope", "private");
        result.put("_meta", Map.of(SERVER_INFO_META, serverInfo()));
        return result;
    }

    private Map<String, Object> capabilities(boolean review) {
        var tools = Map.of("listChanged", false);
        return review ? Map.of("tools", tools, "resources", Map.of("subscribe", false, "listChanged", false))
                : Map.of("tools", tools);
    }

    private Map<String, Object> serverInfo() {
        return Map.of("name", properties.getServerName(), "version", properties.getServerVersion());
    }

    private void addModernMeta(Map<String, Object> result, ProtocolMode mode) {
        if (mode == ProtocolMode.MODERN) result.put("_meta", Map.of(SERVER_INFO_META, serverInfo()));
    }

    private DispatchResult ok(Map<String, Object> response,
                              McpProtocolRequestGuard.ValidatedRequest request) {
        return new DispatchResult(response, request.notification(), true, null, null, null, null, null);
    }

    /** The authenticated party behind one JSON-RPC exchange: an API-key client or an employee. */
    private interface Caller {
        List<Map<String, Object>> visibleTools();

        /** Text for the initialize result, if this credential domain provides handshake guidance. */
        default String instructions() {
            return null;
        }

        McpToolCallResult callTool(String toolName, Map<String, Object> arguments);

        default McpToolCallResult callWorkflow(McpWorkflowBinding binding, Map<String, Object> arguments) {
            throw new McpDomainException("MCP_METHOD_NOT_FOUND", "method not found");
        }

        void audit(String method, String toolName, Object requestBody, Object responseBody,
                   boolean success, String errorCategory, String errorCode, String traceId,
                   String runId, long startedAt, String remoteIp);
    }

    private final class ClientCaller implements Caller {
        private final McpAuthenticatedSession session;

        private ClientCaller(McpAuthenticatedSession session) {
            this.session = session;
        }

        @Override
        public List<Map<String, Object>> visibleTools() {
            return service.visibleTools(session);
        }

        @Override
        public String instructions() {
            return service.instructions(session);
        }

        @Override
        public McpToolCallResult callTool(String toolName, Map<String, Object> arguments) {
            return service.callTool(session, toolName, arguments);
        }

        @Override
        public McpToolCallResult callWorkflow(McpWorkflowBinding binding, Map<String, Object> arguments) {
            return service.callWorkflow(session, binding, arguments);
        }

        @Override
        public void audit(String method, String toolName, Object requestBody, Object responseBody,
                          boolean success, String errorCategory, String errorCode, String traceId,
                          String runId, long startedAt, String remoteIp) {
            service.audit(new McpProtocolApplicationService.McpAuditRequest(
                    session, method, toolName, success,
                    (System.nanoTime() - startedAt) / 1_000_000L,
                    errorCategory,
                    auditPayloadSanitizer.capture(requestBody),
                    auditPayloadSanitizer.capture(responseBody),
                    errorCode, traceId, runId, remoteIp));
        }
    }

    private final class EmployeeCaller implements Caller {
        private final EmployeeSession session;
        private SystemSession lastSystem;
        private Long lastProjectId;
        private String lastProjectCode;

        private EmployeeCaller(EmployeeSession session) {
            this.session = session;
        }

        @Override
        public List<Map<String, Object>> visibleTools() {
            return employeeService.visibleTools(session);
        }

        @Override
        public String instructions() {
            try {
                return employeeService.instructions(session);
            } catch (RuntimeException degraded) {
                // Memory is a convenience; the handshake must not fail because of it.
                return null;
            }
        }

        @Override
        public McpToolCallResult callTool(String toolName, Map<String, Object> arguments) {
            return employeeResult(employeeService.callTool(session, toolName, arguments));
        }

        @Override
        public McpToolCallResult callWorkflow(McpWorkflowBinding binding, Map<String, Object> arguments) {
            return employeeResult(employeeService.callWorkflow(session, binding, arguments));
        }

        private McpToolCallResult employeeResult(EmployeeCallResult called) {
            lastSystem = called.system();
            lastProjectId = called.overrideProjectId();
            lastProjectCode = called.overrideProjectCode();
            return called.result();
        }

        @Override
        public void audit(String method, String toolName, Object requestBody, Object responseBody,
                          boolean success, String errorCategory, String errorCode, String traceId,
                          String runId, long startedAt, String remoteIp) {
            SystemSession system = lastSystem;
            if (system == null && session != null && toolName != null
                    && session.exposed().get(toolName) != null) {
                system = session.exposed().get(toolName).system();
            }
            employeeService.audit(new EmployeeAuditRequest(
                    session, system, method, toolName, success,
                    (System.nanoTime() - startedAt) / 1_000_000L,
                    errorCategory,
                    auditPayloadSanitizer.capture(requestBody),
                    auditPayloadSanitizer.capture(responseBody),
                    errorCode, traceId, runId, remoteIp,
                    lastProjectId, lastProjectCode));
        }
    }

    private final class PlatformCaller implements Caller {
        private final ConnectionIdentity identity;
        private String attemptId;
        private String effectiveToolName;

        private PlatformCaller(ConnectionIdentity identity) {
            this.identity = identity;
        }

        @Override
        public List<Map<String, Object>> visibleTools() {
            var gateways = platformService.protocolTools(identity);
            if (!approvalApp.enabled()) return gateways;
            var tools = new ArrayList<>(gateways);
            tools.add(approvalApp.descriptor());
            tools.add(approvalApp.managedDescriptor());
            return tools;
        }

        @Override
        public String instructions() {
            String base = platformService.instructions(identity);
            if (!approvalApp.enabled()) return base;
            return (base == null ? "" : base + "\n") +
                    "客户端支持 MCP Apps 且有 decision.card 时，用独立只读工具 reachai_review 传 approvalIds 展示审批卡片。"
                    + "只能传原申请编号，不能提交决定、代点或索要登录凭据。卡片不可用时交给本人打开 decision.reviewPath。"
                    + "按原连接回读实际状态，仅在已批准后按 approvedTool 执行。\n"
                    + "本人发起的托管任务用 reachai_managed_review 传 taskId 展示卡片并回读进度。"
                    + "托管命令由原执行器接收决定后处理。不要代签、代执行或重新启动任务。";
        }

        @Override
        public McpToolCallResult callTool(String toolName, Map<String, Object> arguments) {
            if (approvalApp.enabled() && McpApprovalApp.MANAGED_TOOL.equals(toolName)) {
                effectiveToolName = toolName;
                String taskId = approvalApp.managedTaskId(arguments);
                try {
                    return approvalApp.managedResult(identity.connectionId(), taskId, managedCards.status(identity, taskId));
                } catch (ResponseStatusException unavailable) {
                    return new McpToolCallResult(false, Map.of("message", "无法查看此托管执行。请由发起人在工作台核对原任务和权限。"),
                            null, null, "MCP_AI_CODING_MANAGED_REVIEW_UNAVAILABLE");
                }
            }
            boolean openingCard = approvalApp.enabled() && McpApprovalApp.TOOL.equals(toolName);
            if (openingCard) {
                arguments = approvalApp.readArguments(arguments);
                toolName = "reachai_read";
            }
            effectiveToolName = platformService.effectiveAuditToolName(toolName, arguments);
            attemptId = platformService.recordWriteIntent(identity, effectiveToolName);
            return approvalApp.present(platformService.callTool(identity, toolName, arguments), openingCard);
        }

        @Override
        public void audit(String method, String toolName, Object requestBody, Object responseBody,
                          boolean success, String errorCategory, String errorCode, String traceId,
                          String runId, long startedAt, String remoteIp) {
            String auditedTool = effectiveToolName != null ? effectiveToolName : toolName;
            platformService.audit(identity, method, auditedTool, success, errorCategory, errorCode,
                    (System.nanoTime() - startedAt) / 1_000_000L, attemptId);
        }
    }

    private Map<String, Object> success(Object id, Object result) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", "2.0");
        response.put("id", id);
        response.put("result", result);
        return response;
    }

    private Map<String, Object> error(Object id, int code, String message) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", "2.0");
        response.put("id", id);
        response.put("error", Map.of("code", code, "message", message));
        return response;
    }

    private Map<String, Object> arguments(Object value) {
        if (value == null) return Map.of();
        if (!(value instanceof Map<?, ?> raw)) {
            throw new McpDomainException("MCP_PARAMS_INVALID",
                    "tools/call params.arguments must be an object");
        }
        Map<String, Object> arguments = new LinkedHashMap<>();
        raw.forEach((key, item) -> {
            if (key != null) arguments.put(String.valueOf(key), item);
        });
        return arguments;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (JsonProcessingException failure) {
            return "{}";
        }
    }

    private String protocolVersion(ProtocolMode mode) {
        return mode == ProtocolMode.MODERN
                ? properties.getModernProtocolVersion() : properties.getLegacyProtocolVersion();
    }

    private static Object extractId(Map<String, Object> body) {
        return body == null ? null : body.get("id");
    }

    private static String bodyToolName(Map<String, Object> body) {
        if (body == null || !(body.get("params") instanceof Map<?, ?> params)) return null;
        return text(params.get("name"));
    }

    private static void putIfPresent(Map<String, Object> target, String key, Object value) {
        if (value != null) target.put(key, value);
    }

    private static String text(Object value) {
        if (value == null) return null;
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private record DispatchResult(Map<String, Object> response, boolean notification,
                                  boolean executionSuccess, String errorCategory, String errorCode,
                                  String traceId, String runId, String publishedName) {
        private static DispatchResult notificationResult() {
            return new DispatchResult(null, true, true, null, null, null, null, null);
        }
    }
}
