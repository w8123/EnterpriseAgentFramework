package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Application;

/** The employee catalog and run API only expose the published application's public text. */
@RestController
@RequestMapping("/api/me/apps")
@RequiredArgsConstructor
public class PersonalApplicationController {
    static final String WORKFLOW_RUN = "/internal/runtime/workflows/personal/run";
    private final PlatformRequestAuthorization authorization;
    private final ResourceAccessService access;
    private final RuntimeProxyClient runtime;
    private final RuntimeTrustedAgentExecutionGateway agents;
    private final InternalServiceAuthSigner signer;
    private final ObjectMapper json;
    private final BusinessApplicationDirectory applications;

    public record App(String kind,String id,String name,String description) {}
    public record Result(String output) {}

    @GetMapping
    public List<App> list(HttpServletRequest request) {
        var session = authorization.requireAuthenticated(request);
        var apps = new ArrayList<App>();
        for (String kind : List.of("AGENT","WORKFLOW")) {
            var ids = access.allowedIds(session,kind,"USE");
            if (ids.isEmpty()) continue;
            var response = "AGENT".equals(kind) ? runtime.listAgents(null,null)
                    : runtime.listWorkflows(null,null,null,null,"ACTIVE");
            if (!response.getStatusCode().is2xxSuccessful() || !(response.getBody() instanceof List<?> rows)) {
                throw unavailable();
            }
            for (Object item : rows) {
                if (item instanceof Map<?,?> row && row.get("id") instanceof String id
                        && ids.contains(id) && published(kind,row)) {
                    apps.add(new App(kind,id,row.get("name") instanceof String name ? name : id,
                            row.get("description") instanceof String description ? description : null));
                }
            }
        }
        return apps;
    }

    static boolean published(String kind, Map<?,?> row) {
        if (row.get("projectId") != null || row.get("projectCode") != null) return false;
        return "AGENT".equals(kind)
                ? Boolean.TRUE.equals(row.get("enabled"))
                    && row.get("activeConfigVersionId") instanceof Number version && version.longValue() > 0
                : "WORKFLOW".equals(kind) && "ACTIVE".equals(row.get("status"));
    }

    @PostMapping("/{kind}/{id}/run")
    public Result run(HttpServletRequest request, @PathVariable String kind, @PathVariable String id,
                      @RequestBody Map<String,Object> command) {
        var session = authorization.requireAuthenticated(request);
        boolean agent = "AGENT".equals(kind);
        if ((!agent && !"WORKFLOW".equals(kind)) || !access.allows(session, kind, id, "USE")) throw denied();
        if (command == null || command.size() != 1) throw invalid();
        boolean message = command.get("message") instanceof String text && !text.isBlank() && text.length() <= 16000;
        if (!message && (agent || !(command.get("input") instanceof Map<?,?> inputs)
                || !safeInput(inputs,0))) throw invalid();
        var current = agent ? runtime.getAgent(id) : runtime.getWorkflow(id);
        if (!current.getStatusCode().is2xxSuccessful() || !(current.getBody() instanceof Map<?,?> row)
                || !id.equals(row.get("id")) || !published(kind,row)) throw denied();
        String actor = "platform-user:" + session.user().getId();
        ResponseEntity<?> result;
        if (agent) {
            Map<String,Object> body = Map.of("agentId",id,"message",command.get("message"),"entryType","PERSONAL_APP",
                    "userId",actor,"tenantId","default","roles",List.of(),
                    "agentConfigVersionId",row.get("activeConfigVersionId"));
            result = agents.executeTrusted(body,"PERSONAL_APP","default",actor);
        } else {
            Map<String,Object> body = new LinkedHashMap<>(command);
            body.put("workflowId",id);
            byte[] exact;
            try {
                exact = json.writeValueAsBytes(body);
            } catch (JsonProcessingException invalidInput) {
                throw invalid();
            }
            if (exact.length > 65536) throw invalid();
            var headers = signer.sign("POST",WORKFLOW_RUN,InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                    "default",actor,exact);
            result = runtime.runPersonalWorkflow(headers,exact);
        }
        if (result == null || !result.getStatusCode().is2xxSuccessful()
                || !(result.getBody() instanceof Map<?,?> data) || !Boolean.TRUE.equals(data.get("success"))
                || Boolean.TRUE.equals(data.get("waiting"))) throw unavailable();
        // Only the signed Runtime call can report which published Workflow produced this text.
        if (!agent && !id.equals(data.get("workflowId"))) throw denied();
        var version = agent ? row.get("activeConfigVersionId") : data.get("versionId");
        if (!(version instanceof Number)) throw denied();
        applications.requirePersonalDelivery(session.user().getId(), new Application(kind, id), version.toString());
        if (!(data.get("answer") instanceof String answer) || answer.isBlank()) {
            return new Result("已执行完成，应用未返回文字内容。");
        }
        return new Result(answer);
    }

    private static final Set<String> RESERVED = Set.of("sys","user","identity","trustedidentity","userid","roles",
            "metadata","tenantid","projectid","projectcode","agentid","workflowid","workflowversionid","versionid",
            "actorid","modelinstanceid","runid","traceid","sessionid","conversationid","interactionid","context",
            "workflowexecutionidentity","credentials","callbackurl","callbacksecret");

    static boolean safeInput(Object value, int depth) {
        if (depth > 8) return false;
        if (value instanceof Map<?,?> fields) {
            if (fields.size() > 100) return false;
            for (var entry : fields.entrySet()) {
                if (!(entry.getKey() instanceof String name) || !name.matches("[\\p{L}][\\p{L}0-9_-]{0,95}")
                        || RESERVED.contains(name.replace("_","").toLowerCase(Locale.ROOT))
                        || !safeInput(entry.getValue(),depth+1)) return false;
            }
        } else if (value instanceof List<?> list) {
            if (list.size() > 100) return false;
            for (var item : list) if (!safeInput(item,depth+1)) return false;
        }
        return true;
    }

    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN,"应用不可用或使用授权已撤销");
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,"请输入消息或流程所需的业务字段");
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY,"应用未返回可用结果，请联系应用负责人核对运行状态");
    }
}
