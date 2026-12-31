package com.enterprise.ai.control.platform;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.common.page.AssistantPageContract.*;
import com.enterprise.ai.common.agent.AgentCapabilityLoading;
import static com.enterprise.ai.control.platform.AssistantPageDirectory.inScope;
import com.enterprise.ai.common.page.TrustedPageDraftInputContract;
import com.enterprise.ai.control.governance.ControlToolAclDecisionService;
import com.enterprise.ai.control.internalauth.ControlInternalServiceAuthVerifier;
import com.enterprise.ai.control.mcp.application.employee.BusinessHybridSearch;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService;
import com.enterprise.ai.control.pageworkbench.application.PageCatalogApplicationService;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.ActionView;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.PageView;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/control/assistant-pages")
public class AssistantPageController {
    private final ControlInternalServiceAuthVerifier auth;
    private final ObjectMapper mapper;
    private final PlatformEmbedSessionMapper sessions;
    private final EmployeeOperationService employees;
    private final ControlToolAclDecisionService acl;
    private final PageCatalogApplicationService catalog;
    private final AssistantPageDirectory directory;
    private final PageActionEffectReviewService approvals;
    private final BusinessHybridSearch ranking;
    private final PlatformPageBridgeCommandService bridge;

    @PostMapping("/scoped-search")
    public List<Candidate> search(HttpServletRequest request, @RequestBody byte[] body) throws IOException {
        auth.requireRuntime(request, body);
        return search(mapper.readValue(body, Search.class));
    }

    List<Candidate> search(Search search) {
        Caller caller = search.caller();
        var access = requireSession(caller);
        if (!search.catalog() && !StringUtils.hasText(search.query())) return List.of();
        List<BusinessHybridSearch.Document> docs = new ArrayList<>();
        List<Pin> pins = new ArrayList<>();
        List<String> names = new ArrayList<>();
        Map<String, List<AssistantPageDirectory.Row>> byPage = new LinkedHashMap<>();
        var groups = directory.groups(caller, access.projectId());
        for (var row : directory.inventory(caller, access.projectId(), access.roles())) {
            if (!row.visible() || StringUtils.hasText(search.pageKey()) && !search.pageKey().equals(row.page().pageKey())
                    || !inScope(caller, row.page(), row.action(), row.review().getEffect(), search.pagesOnly(), row.pin(), groups)) continue;
            byPage.computeIfAbsent(row.page().pageKey(), ignored -> new ArrayList<>()).add(row);
        }
        for (var rows : byPage.values()) {
            var page = rows.get(0).page();
            String pageInfo = Objects.toString(page.moduleName(), "") + " " + Objects.toString(page.description(), "");
            StringJoiner aliases = new StringJoiner(" ");
            for (var entry : rows) {
                var row = entry.review();
                var action = entry.action();
                if (search.pagesOnly()) {
                    aliases.add(row.getTargetAlias()).add(action.title());
                } else {
                    pins.add(entry.pin());
                    names.add(page.name());
                    docs.add(new BusinessHybridSearch.Document(action.actionKey(), action.title(),
                            page.name() + " " + page.pageKey() + " " + row.getTargetAlias() + " "
                                    + Objects.toString(action.description(), "") + " " + row.getFieldLabelsJson() + " " + pageInfo));
                }
            }
            if (search.pagesOnly()) {
                pins.add(rows.get(0).pin());
                names.add(page.name());
                docs.add(new BusinessHybridSearch.Document(page.pageKey(), page.name(), pageInfo + " " + aliases));
            }
        }
        var options = new BusinessHybridSearch.Options(search.hybrid(), search.embeddingModelInstanceId(),
                search.rerankModelInstanceId());
        var hits = search.catalog() ? java.util.stream.IntStream.range(0, Math.min(pins.size(),
                Math.min(AgentCapabilityLoading.MAX_ITEMS, Math.max(0, search.limit())) + 1)).boxed().toList()
                : ranking.rank(caller.tenantId(), caller.projectCode(), search.pagesOnly() ? "PAGE" : "ACTION",
                search.query(), docs, Math.min(8, Math.max(1, search.limit())), options);
        List<Candidate> result = new ArrayList<>();
        for (int i : hits) {
            var pin = pins.get(i);
            resolve(caller, pin).ifPresent(a -> result.add(new Candidate(pin, names.get(i), a.actionTitle(),
                    a.targetAlias(), a.effect(), a.fieldLabels(), a.inputSchema())));
        }
        return result;
    }

    @PostMapping("/scoped-call")
    public Result call(HttpServletRequest request, @RequestBody byte[] body) throws IOException {
        auth.requireRuntime(request, body);
        return call(mapper.readValue(body, Call.class));
    }

    Result call(Call call) {
        var caller = call.caller();
        var access = requireSession(caller);
        var session = access.session();
        var pin = call.pin();
        var approval = resolve(caller, pin).orElse(null);
        if (approval == null) return new Result(false, "PAGE_APPROVAL_CHANGED", null);
        var action = catalog.findAction(caller.projectCode(), pin.pageKey(), pin.actionKey()).orElse(null);
        var page = action == null ? null : catalog.findPageForAction(action.id()).orElse(null);
        if (!AssistantPageDirectory.allowed(caller, page, action, approval.effect())
                || !inScope(caller, page, action, approval.effect(), call.navigationOnly(), pin, directory.groups(caller, access.projectId()))
                || !pin.catalogHash().equals(PageActionContractFingerprint.of(action, page, mapper)))
            return new Result(false, "PAGE_ACTION_FORBIDDEN", null);
        var permissions = StringUtils.hasText(action.permissionKey())
                ? List.of(new ControlToolAclDecisionService.Target("TOOL", action.permissionKey().trim()))
                : List.<ControlToolAclDecisionService.Target>of();
        if (!access.permits(page, action, acl.decideAll(access.roles(), access.projectId(), caller.projectCode(), permissions),
                catalog.findSubmitPoliciesByActionId(caller.projectCode())))
            return new Result(false, "PAGE_ACTION_FORBIDDEN", null);
        if (call.arguments() == null || (call.navigationOnly() ? !call.arguments().isEmpty()
                : !validArgs(approval.inputSchema(), call.arguments(), "PAGE_LOCAL_DRAFT".equals(approval.effect()))))
            return new Result(false, "PAGE_ARGUMENTS_INVALID", null);
        var command = new PlatformPageBridgeCommandService.PageBridgeExecutionRequest(
                caller.sessionId(), caller.projectCode(), caller.agentId(), session.getPageKey(), pin.pageKey(),
                approval.routePattern(), pin.actionKey(), call.arguments(), true, 45000, 15000, "EMBED_SESSION",
                caller.tenantId(), caller.externalUserId(), call.traceId(), null, null,
                pin.approvalId(), pin.revision(), pin.catalogHash());
        var response = bridge.execute(command, call.navigationOnly());
        boolean completed = response.success() && "SUCCESS".equals(response.status());
        return new Result(completed, response.code(), response.success() ? response.data() : null);
    }

    private Optional<PageActionEffectReviewService.ActiveApproval> resolve(Caller caller, Pin pin) {
        if (pin == null || pin.approvalId() == null || !StringUtils.hasText(pin.catalogHash())) return Optional.empty();
        return approvals.resolveApproved(caller.projectCode(), pin.pageKey(), pin.actionKey())
                .filter(a -> a.active() && pin.approvalId().equals(a.approvalId()) && pin.revision() == a.revision()
                        && pin.catalogHash().equals(a.catalogHash()));
    }

    private record Access(PlatformEmbedSessionEntity session, Long projectId, List<String> roles) {
        boolean permits(PageView page, ActionView action, Map<String, String> decisions, Map<Long, String> policies) {
            return (projectId == null || projectId.equals(page.projectId()))
                    && !"DRAFT_APPROVAL".equalsIgnoreCase(Objects.toString(policies.get(action.id()), "").trim())
                    && (!StringUtils.hasText(action.permissionKey()) || ControlToolAclDecisionService.DECISION_ALLOW
                            .equals(decisions.get(action.permissionKey().trim())));
        }
    }

    private Access requireSession(Caller caller) {
        if (caller == null || !StringUtils.hasText(caller.sessionId()) || !StringUtils.hasText(caller.projectCode())
                || !StringUtils.hasText(caller.externalUserId()) || !StringUtils.hasText(caller.agentId())
                || !StringUtils.hasText(caller.tenantId())) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        var session = sessions.selectOne(Wrappers.<PlatformEmbedSessionEntity>lambdaQuery()
                .eq(PlatformEmbedSessionEntity::getSessionId, caller.sessionId())
                .eq(PlatformEmbedSessionEntity::getStatus, "ACTIVE").last("LIMIT 1"));
        if (session == null || !"ACTIVE".equals(session.getStatus()) || !StringUtils.hasText(session.getPageKey())
                || !caller.sessionId().equals(session.getSessionId()) || !caller.agentId().equals(session.getAgentId())
                || !caller.projectCode().equals(session.getProjectCode()) || !caller.tenantId().equals(session.getTenantId())
                || !caller.externalUserId().equals(session.getExternalUserId())
                || session.getExpiresAt() == null || !session.getExpiresAt().isAfter(LocalDateTime.now()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        var system = employees.assistantSession(caller.tenantId(), caller.projectCode(), caller.externalUserId())
                .flatMap(s -> s.systems().stream().filter(t -> t.pagesEnabled() && caller.projectCode().equals(t.access().projectCode())
                        && caller.externalUserId().equals(t.account().externalUserId())).findFirst())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
        return new Access(session, system.access().projectId(), system.account().roles());
    }

    static boolean validArgs(JsonNode schema, Map<String, Object> args, boolean draft) {
        if (schema == null || (draft && args.isEmpty()) || args.size() < schema.path("minProperties").asInt(0)
                || args.size() > schema.path("maxProperties").asInt(100)) return false;
        for (var key : schema.path("required")) if (!args.containsKey(key.asText())) return false;
        for (var item : args.entrySet()) {
            var field = schema.path("properties").path(item.getKey());
            var value = item.getValue();
            boolean valid = switch (field.path("type").asText()) {
                case "string" -> value instanceof String s && TrustedPageDraftInputContract.literal(s)
                        && s.codePointCount(0, s.length()) >= field.path("minLength").asInt(0)
                        && s.codePointCount(0, s.length()) <= Math.min(4096, field.path("maxLength").asInt(4096));
                case "integer" -> value instanceof Integer || value instanceof Long;
                case "number" -> value instanceof Number n && Double.isFinite(n.doubleValue());
                case "boolean" -> value instanceof Boolean;
                default -> false;
            };
            if (!valid || (!draft && !com.enterprise.ai.common.page.ReviewedPageReadInput.permits(field, value))) return false;
        }
        return true;
    }
}
