package com.enterprise.ai.control.platform;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.common.page.AssistantPageContract.*;
import com.enterprise.ai.common.page.TrustedPageDraftInputContract;
import com.enterprise.ai.control.governance.ControlToolAclDecisionService;
import com.enterprise.ai.control.internalauth.ControlInternalServiceAuthVerifier;
import com.enterprise.ai.control.mcp.application.employee.BusinessHybridSearch;
import com.enterprise.ai.control.mcp.application.employee.McpEmployeeProtocolService;
import com.enterprise.ai.control.pageworkbench.application.PageActionEffectReviewStore;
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
@RequestMapping("/internal/control/assistant-pages")
@RequiredArgsConstructor
public class AssistantPageController {
    private final ControlInternalServiceAuthVerifier auth;
    private final ObjectMapper mapper;
    private final PlatformEmbedSessionMapper sessions;
    private final McpEmployeeProtocolService employees;
    private final ControlToolAclDecisionService acl;
    private final PageCatalogApplicationService catalog;
    private final PageActionEffectReviewStore reviews;
    private final PageActionEffectReviewService approvals;
    private final BusinessHybridSearch ranking;
    private final PlatformPageBridgeCommandService bridge;

    @PostMapping("/search")
    public List<Candidate> search(HttpServletRequest request, @RequestBody byte[] body) throws IOException {
        auth.requireRuntime(request, body);
        return search(mapper.readValue(body, Search.class));
    }

    List<Candidate> search(Search search) {
        Caller caller = search.caller();
        var access = requireSession(caller);
        if (!StringUtils.hasText(search.query())) return List.of();
        var current = reviews.discoveryReviews(caller.projectCode());
        if (current.isEmpty()) return List.of();
        List<BusinessHybridSearch.Document> docs = new ArrayList<>();
        List<Pin> pins = new ArrayList<>();
        List<String> names = new ArrayList<>();
        var pages = catalog.listPages(caller.projectCode(), false);
        var permissions = pages.stream().filter(page -> page.actions() != null)
                .flatMap(page -> page.actions().stream()).filter(a -> current.containsKey(a.id()))
                .map(ActionView::permissionKey).filter(StringUtils::hasText).map(String::trim).distinct()
                .map(key -> new ControlToolAclDecisionService.Target("TOOL", key)).toList();
        var decisions = acl.decideAll(access.roles(), access.projectId(), caller.projectCode(), permissions);
        var policies = catalog.findSubmitPoliciesByActionId(caller.projectCode());
        for (var page : pages) {
            if (page.actions() == null || (StringUtils.hasText(search.pageKey())
                    && !search.pageKey().equals(page.pageKey()))) continue;
            String pageInfo = Objects.toString(page.moduleName(), "") + " " + Objects.toString(page.description(), "");
            StringJoiner aliases = new StringJoiner(" ");
            Pin anchor = null;
            for (var action : page.actions()) {
                var row = current.get(action.id());
                if (row == null || !allowed(caller, page, action, row.getEffect())
                        || !access.permits(page, action, decisions, policies)
                        || !Objects.equals(page.projectId(), row.getProjectId())
                        || !Objects.equals(page.id(), row.getPageId())
                        || !Objects.equals(page.pageKey(), row.getPageKey())
                        || !Objects.equals(action.actionKey(), row.getActionKey())
                        || !Objects.equals(caller.projectCode(), row.getProjectCode())
                        || !StringUtils.hasText(row.getCatalogHash())
                        || !row.getCatalogHash().equals(PageActionContractFingerprint.of(action, page, mapper))) continue;
                var pin = new Pin(page.pageKey(), action.actionKey(), row.getId(), row.getRevision(), row.getCatalogHash());
                if (search.pagesOnly()) {
                    if (anchor == null) anchor = pin;
                    aliases.add(row.getTargetAlias()).add(action.title());
                } else {
                    pins.add(pin);
                    names.add(page.name());
                    docs.add(new BusinessHybridSearch.Document(action.actionKey(), action.title(),
                            page.name() + " " + page.pageKey() + " " + row.getTargetAlias() + " "
                                    + Objects.toString(action.description(), "") + " " + row.getFieldLabelsJson() + " " + pageInfo));
                }
            }
            if (anchor != null) {
                pins.add(anchor);
                names.add(page.name());
                docs.add(new BusinessHybridSearch.Document(page.pageKey(), page.name(), pageInfo + " " + aliases));
            }
        }
        var options = new BusinessHybridSearch.Options(search.hybrid(), search.embeddingModelInstanceId(),
                search.rerankModelInstanceId());
        var hits = ranking.rank(caller.tenantId(), caller.projectCode(), search.pagesOnly() ? "PAGE" : "ACTION",
                search.query(), docs, Math.min(8, Math.max(1, search.limit())), options);
        List<Candidate> result = new ArrayList<>();
        for (int i : hits) {
            var pin = pins.get(i);
            resolve(caller, pin).ifPresent(a -> result.add(new Candidate(pin, names.get(i), a.actionTitle(),
                    a.targetAlias(), a.effect(), a.fieldLabels(), a.inputSchema())));
        }
        return result;
    }

    @PostMapping("/call")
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
        if (!allowed(caller, page, action, approval.effect())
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
                .flatMap(s -> s.systems().stream().filter(t -> caller.projectCode().equals(t.access().projectCode())
                        && caller.externalUserId().equals(t.account().externalUserId())).findFirst())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
        return new Access(session, system.access().projectId(), system.account().roles());
    }

    static boolean allowed(Caller caller, PageView page, ActionView action, String effect) {
        if (page == null || action == null || !"ACTIVE".equals(page.lifecycleStatus()) || !"ACTIVE".equals(action.status())
                || !caller.projectCode().equals(page.projectCode()) || !caller.projectCode().equals(action.projectCode())
                || !Objects.equals(page.projectId(), action.projectId()) || !Objects.equals(page.pageKey(), action.pageKey())
                || !Objects.equals(page.id(), action.pageId()) || PageActionRiskFloor.requiresConfirmation(action) == null
                || "IRREVERSIBLE".equalsIgnoreCase(action.riskLevel().trim())
                || (action.allowedAgentIds() != null && !action.allowedAgentIds().isEmpty()
                    && !action.allowedAgentIds().contains(caller.agentId()))) return false;
        if (StringUtils.hasText(action.permissionKey())) {
            if (caller.permissionRoles() == null) return false;
            var roles = caller.permissionRoles().get(action.permissionKey().trim());
            if (roles != null && (caller.roles() == null || roles.stream().noneMatch(caller.roles()::contains))) return false;
        }
        return "PAGE_READ".equals(effect) ? PageActionEffectReviewService.readable(action, page)
                : "PAGE_LOCAL_DRAFT".equals(effect) && TrustedPageDraftInputContract.staticRoute(page.routePattern())
                    && TrustedPageDraftInputContract.validSchema(action.inputSchema());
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
            if (!valid) return false;
        }
        return true;
    }
}
