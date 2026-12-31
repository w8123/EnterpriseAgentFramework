package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.PlatformPermissions;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.enterprise.ai.control.runtime.ControlRuntimeGovernanceSupport.*;

/** Project and operator come from the authenticated console. No free text becomes an engine instruction. */
final class SopExperienceAccess {
    private SopExperienceAccess() {}

    static ResponseEntity<Object> list(ControlRuntimePublicController c, String project) {
        var scope = resolveOverviewProjects(c, PlatformPermissions.AGENT_READ, project);
        var response = c.runtimeProxyClient.listSopExperience(scope == null
                ? Map.of("global", true) : Map.of("projects", scope));
        if (response.getStatusCode().is2xxSuccessful() && scope != null
                && (!(response.getBody() instanceof Map<?,?> body)
                || !(body.get("items") instanceof List<?> rows)
                || rows.stream().anyMatch(row -> !(row instanceof Map<?,?> item)
                        || !(item.get("projectCode") instanceof String code) || !scope.contains(code)))) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "执行经验的项目与授权范围不一致");
        }
        return response;
    }

    static ResponseEntity<Object> propose(ControlRuntimePublicController c, Map<String,Object> input) {
        var command = command(c, input, PlatformPermissions.AGENT_WRITE);
        for (var key : List.of("agentId", "workflowId", "workflowVersionId", "toolName", "nodeId", "action", "days")) {
            command.put(key, input.get(key));
        }
        return c.runtimeProxyClient.proposeSopExperience(command);
    }

    static ResponseEntity<Object> review(ControlRuntimePublicController c, String id, Map<String,Object> input) {
        var command = command(c, input, PlatformPermissions.AGENT_PUBLISH);
        command.put("id", id);
        command.put("version", input.get("version"));
        command.put("decision", input.get("decision"));
        return c.runtimeProxyClient.reviewSopExperience(command);
    }

    private static Map<String,Object> command(ControlRuntimePublicController c, Map<String,Object> input, String permission) {
        if (!(input.get("projectCode") instanceof String code) || !code.matches("[a-zA-Z0-9_.-]{1,96}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择业务系统");
        }
        requireRuntimeProject(c, PlatformPermissions.AGENT_READ, null, code);
        var session = requireRuntimeProject(c, permission, null, code);
        if (session == null || session.user() == null || session.user().getId() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
        }
        var command = new LinkedHashMap<String,Object>();
        command.put("projectCode", code);
        command.put("actor", session.user().getId().toString());
        return command;
    }
}
