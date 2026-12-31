package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.agent.HostedAgentAccess;

import com.enterprise.ai.common.agent.AgentBusinessSystem;
import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.internalauth.ControlInternalServiceAuthVerifier;
import com.enterprise.ai.control.mcp.application.employee.AssistantCapabilityService;
import com.enterprise.ai.control.mcp.application.employee.AssistantCapabilityService.*;
import com.enterprise.ai.control.mcp.application.employee.BusinessHybridSearch.Options;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Application;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** Runtime signs the exact actor, application, published scope and operation. Business identities come from Control. */
@RestController
@RequestMapping("/internal/control/assistant-capabilities/application")
@RequiredArgsConstructor
public class PersonalBusinessController {
    private final ControlInternalServiceAuthVerifier auth;
    private final ObjectMapper json;
    private final BusinessApplicationDirectory applications;
    private final PersonalBusinessIdentity identities;
    private final AgentBusinessPublication publication;
    private final AssistantCapabilityService capabilities;
    private final PlatformAuthAuditService audit;
    @org.springframework.beans.factory.annotation.Autowired
    private HostedAgentAccessPort hosted;

    public record PinRequest(String kind, String id, long projectId, String projectCode, AgentCapabilityScope scope) {}
    public record ProjectEntry(String tenantId, String projectCode, String externalUserId, String sessionId) {}
    public record SearchRequest(String kind, String id, String version, long platformUserId, long projectId,
                                String projectCode, AgentCapabilityScope scope, String query, Integer limit,
                                Options options, boolean catalog, List<String> queries, HostedAgentAccess host, ProjectEntry entry) {}
    public record CallRequest(String kind, String id, String version, long platformUserId, long projectId,
                              String projectCode, AgentCapabilityScope scope, String toolName, Map<String,Object> arguments,
                              String revision, String rootKind, String rootId, String rootVersion,
                              String parentKind, String parentId, String parentVersion, HostedAgentAccess host, ProjectEntry entry) {}

    @PostMapping("/pin")
    public AgentBusinessPublication.Fixed pin(HttpServletRequest request, @RequestBody byte[] body) {
        var command = read(request, body, PinRequest.class);
        var app = app(command.kind(), command.id());
        var recipient = applications.requireRecipient(app);
        if (Objects.equals(recipient.get("projectCode"), command.projectCode())
                || recipient.get("projectId") instanceof Number owner && owner.longValue() == command.projectId())
            throw badRequest();
        try {
            return publication.pin(app, new AgentBusinessSystem(command.projectId(), command.projectCode(), command.scope()));
        } catch (IllegalArgumentException invalid) {
            throw badRequest();
        }
    }

    @PostMapping("/search")
    public SearchResult search(HttpServletRequest request, @RequestBody byte[] body) {
        var command = read(request, body, SearchRequest.class);
        var app = app(command.kind(), command.id());
        var user = command.platformUserId();
        var project = command.projectCode();
        try {
            var caller = resolve(app, command.version(), user, command.projectId(), project, command.scope(),
                    null, null, null, null, null, command.host(), command.entry());
            var result = capabilities.search(caller, command.query(), command.queries(), command.limit(),
                    command.options(), command.catalog());
            if (!result.available()) return unavailable("系统内部授权已撤回或来源不可用");
            if (result.total() == 0 && command.catalog()) return unavailable("该员工当前没有可用的已授权只读操作");
            return result;
        } catch (ResponseStatusException denied) {
            return unavailable(denied.getReason());
        } catch (IllegalArgumentException invalid) {
            throw badRequest();
        }
    }

    @PostMapping("/call")
    public CallResult call(HttpServletRequest request, @RequestBody byte[] body) {
        var command = read(request, body, CallRequest.class);
        var app = app(command.kind(), command.id());
        var root = optionalApp(command.rootKind(), command.rootId());
        var parent = optionalApp(command.parentKind(), command.parentId());
        long actorId = command.platformUserId();
        String outcome = "UNAVAILABLE";
        try {
            var caller = resolve(app, command.version(), command.platformUserId(), command.projectId(),
                    command.projectCode(), command.scope(), command.revision(), root, command.rootVersion(),
                    parent, command.parentVersion(), command.host(), command.entry());
            actorId = caller.personal().platformUserId();
            var result = capabilities.call(caller, command.toolName(), command.arguments());
            if (!result.success()) {
                var failure = failure(result.errorCode());
                outcome = failure.errorCode();
                return failure;
            }
            if (result.approvalPending() || !"READ".equals(result.riskLevel())) {
                outcome = "REFUSED";
                return refused("当前操作不符合只读要求");
            }
            outcome = "READ";
            return result;
        } catch (ResponseStatusException denied) {
            outcome = "REFUSED";
            return refused(denied.getReason());
        } finally {
            audit.record(null, "BUSINESS_APPLICATION_READ", app.kind(), app.id(), Map.of(
                    "platformUserId", actorId, "version", Objects.toString(command.version(), ""),
                    "projectId", command.projectId(), "projectCode", Objects.toString(command.projectCode(), ""),
                    "root", root == null ? app : root, "parent", parent == null ? "" : parent,
                    "rootVersion", Objects.toString(root == null ? command.version() : command.rootVersion(), ""),
                    "parentVersion", Objects.toString(command.parentVersion(), ""),
                    "operation", Objects.toString(command.toolName(), ""), "outcome", outcome));
        }
    }

    private Caller resolve(Application app, String version, long user, long projectId, String project,
                           AgentCapabilityScope scope, String revision, Application root, String rootVersion,
                           Application parent, String parentVersion, HostedAgentAccess host, ProjectEntry entry) {
        if (entry != null) {
            if (host != null || root != null || parent != null || rootVersion != null || parentVersion != null
                    || user != 0 || !"AGENT".equals(app.kind()) || !org.springframework.util.StringUtils.hasText(entry.externalUserId())
                    || !"default".equals(entry.tenantId()) || Objects.equals(project,entry.projectCode())) throw badRequest();
            user = applications.projectEmployee(app, version, entry.projectCode(), entry.sessionId(),
                    entry.tenantId(), entry.externalUserId());
        }
        if (user < 1 || projectId < 1 || scope == null || !scope.projectCode().equals(project)
                || scope.pins() == null || scope.pins().isEmpty()
                || scope.pins().entrySet().stream().anyMatch(pin -> pin.getValue().size() != 1
                || !(pin.getKey().startsWith("CAPABILITY:") || pin.getKey().startsWith("HTTP_API:")))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "缺少已发布的只读操作范围");
        }
        if (entry == null) applications.requireExecution(user, app, version, root, rootVersion, parent, parentVersion);
        if ("AGENT".equals(app.kind())) applications.requirePublishedScope(app.id(), version, projectId, project, scope);
        if (host != null) {
            var recipient = root == null ? app : root;
            hosted.requireTarget(host, user, recipient.kind(), recipient.id(), root == null ? version : rootVersion, project);
        }
        var resolution = identities.resolve(user, project);
        if (resolution.problem() != null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, resolution.problem() == PersonalBusinessIdentity.Problem.MISSING
                    ? "员工未关联该业务系统账号或账号已停用" : "目标系统存在多个账号或租户，请先确认唯一身份");
        }
        var target = resolution.target();
        return new Caller(target.tenant(), project, target.account().externalUserId(), true, scope.execution(), revision,
                new PersonalContext(app, version, user, projectId, target));
    }

    private static Application app(String kind, String id) {
        if (!("AGENT".equals(kind) || "WORKFLOW".equals(kind)) || id == null || id.isBlank()) throw badRequest();
        return new Application(kind, id);
    }

    private static Application optionalApp(String kind, String id) {
        return kind == null && id == null ? null : app(kind, id);
    }

    private <T> T read(HttpServletRequest request, byte[] body, Class<T> type) {
        auth.requireRuntime(request, body);
        try {
            T result = json.readerFor(type).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(body);
            if (result != null) return result;
        } catch (java.io.IOException invalid) {
            throw badRequest();
        }
        throw badRequest();
    }

    private static ResponseStatusException badRequest() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "应用操作请求格式无效");
    }

    private static SearchResult unavailable(String reason) {
        return new SearchResult(false, reason, 0, List.of());
    }

    // Only expose a small set of stable distinctions. Never forward provider errors or partial data.
    private static CallResult failure(String code) {
        return switch (Objects.toString(code, "")) {
            case "MCP_CAPABILITY_EXECUTION_TIMED_OUT", "MCP_HTTP_API_EXECUTION_TIMED_OUT", "RUNTIME_HTTP_TIMEOUT" ->
                    new CallResult(false, false, Map.of(), "BUSINESS_READ_TIMEOUT", "目标系统查询超时，未能核实结果", null, null);
            case "RUNTIME_HTTP_EMPLOYEE_LOGIN_REQUIRED", "RUNTIME_HTTP_EMPLOYEE_TOKEN_UNAVAILABLE" ->
                    new CallResult(false, false, Map.of(), "BUSINESS_LOGIN_REQUIRED", "请先在目标系统确认员工登录状态", null, null);
            case "MCP_TOOL_NOT_VISIBLE", "MCP_TOOL_ACL_DENIED", "MCP_TOOL_RISK_REPUBLICATION_REQUIRED",
                 "CAPABILITY_READ_ONLY", "ASSISTANT_CAPABILITIES_UNAVAILABLE" -> refused("当前员工无权使用此操作或授权版本已变更");
            default -> new CallResult(false, false, Map.of(), "BUSINESS_READ_UNAVAILABLE",
                    "目标系统查询失败，未能核实结果", null, null);
        };
    }

    private static CallResult refused(String reason) {
        return new CallResult(false, false, Map.of(), "BUSINESS_READ_DENIED", reason, null, null);
    }
}
