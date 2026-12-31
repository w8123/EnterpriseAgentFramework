package com.enterprise.ai.control.platform;

import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.control.runtime.AgentPageCatalogPort;
import com.enterprise.ai.control.runtime.AgentProjectModulePort;
import com.enterprise.ai.common.agent.AgentCapabilityLoading;
import com.enterprise.ai.common.page.AssistantPageContract.Candidate;
import com.enterprise.ai.common.page.AssistantPageContract.Caller;
import com.enterprise.ai.common.page.AssistantPageContract.Pin;
import com.enterprise.ai.common.page.TrustedPageDraftInputContract;
import com.enterprise.ai.control.governance.ControlToolAclDecisionService;
import com.enterprise.ai.control.pageworkbench.application.PageActionEffectReviewStore;
import com.enterprise.ai.control.pageworkbench.application.PageCatalogApplicationService;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.ActionView;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.PageView;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.*;
import java.nio.charset.StandardCharsets;

@Service
@RequiredArgsConstructor
public class AssistantPageDirectory implements AgentPageCatalogPort {
    private final ControlToolAclDecisionService acl;
    private final PageCatalogApplicationService catalog;
    private final PageActionEffectReviewStore reviews;
    private final ObjectMapper mapper;
    private final AgentProjectModulePort projectModules;

    @Override
    public List<Item> pageItems(Caller caller, Long projectId, List<String> employeeRoles,
                                Map<String, Map<String, String>> pageGroups, String publicationKeySlug) {
        Map<String, Item> items = new LinkedHashMap<>();
        Map<String, List<String>> anchors = new LinkedHashMap<>();
        for (var row : inventory(caller, projectId, employeeRoles, publicationKeySlug)) {
            var page = row.page();
            String nav = AgentCapabilityScope.page(page.pageKey());
            var labels = pageGroups.getOrDefault(nav, Map.of());
            String version = version(row.pin(), row.review().getEffect());
            var pageVersions = anchors.computeIfAbsent(nav, key -> new ArrayList<>());
            pageVersions.add(version);
            if (!items.containsKey(nav) || items.get(nav).bytes() == null && row.visible())
                items.put(nav, new Item(nav, "PAGE", page.pageKey(), page.name(), page.description(), true, false,
                        labels, row.visible() ? catalogBytes(row, true) : null, Collections.unmodifiableList(pageVersions)));
            String action = AgentCapabilityScope.action(page.pageKey(), row.action().actionKey());
            items.put(action, new Item(action, "ACTION", row.action().actionKey(), row.action().title(), page.name(),
                    "PAGE_READ".equals(row.review().getEffect()), false, labels, row.visible() ? catalogBytes(row, false) : null,
                    List.of(version)));
        }
        return List.copyOf(items.values());
    }

    private int catalogBytes(Row row, boolean navigation) {
        Map<String, String> labels;
        try {
            labels = navigation ? Map.of() : mapper.readValue(row.review().getFieldLabelsJson(),
                    new com.fasterxml.jackson.core.type.TypeReference<>() {});
        } catch (Exception invalid) {
            throw new IllegalStateException("页面审核信息不完整", invalid);
        }
        var item = new Candidate(row.pin(), row.page().name(), row.action().title(), row.review().getTargetAlias(),
                row.review().getEffect(), labels, row.action().inputSchema());
        return AgentCapabilityLoading.bytes(mapper, AgentCapabilityLoading.pageView(item, navigation,
                (navigation ? "page-" : "action-") + "0".repeat(36)));
    }

    public record Row(PageView page, ActionView action, PageActionEffectReviewStore.Review review, boolean visible) {
        public Pin pin() {
            return new Pin(page.pageKey(), action.actionKey(), review.getId(), review.getRevision(), review.getCatalogHash());
        }
    }

    /** Null employeeRoles is a console inventory, never an executable grant. */
    public List<Row> inventory(Caller caller, Long projectId, List<String> employeeRoles) {
        return inventory(caller, projectId, employeeRoles, null);
    }

    private List<Row> inventory(Caller caller, Long projectId, List<String> employeeRoles, String publicationKeySlug) {
        var current = reviews.discoveryReviews(caller.projectCode());
        if (current.isEmpty()) return List.of();
        var pages = catalog.listPages(caller.projectCode(), false);
        var permissions = pages.stream().filter(page -> page.actions() != null)
                .flatMap(page -> page.actions().stream()).filter(a -> current.containsKey(a.id()))
                .map(ActionView::permissionKey).filter(StringUtils::hasText).map(String::trim).distinct()
                .map(key -> new ControlToolAclDecisionService.Target("TOOL", key)).toList();
        Map<String, String> decisions = employeeRoles == null ? Map.of()
                : acl.decideAll(employeeRoles, projectId, caller.projectCode(), permissions);
        var policies = catalog.findSubmitPoliciesByActionId(caller.projectCode());
        List<Row> result = new ArrayList<>();
        for (var page : pages) {
            if (page.actions() == null || projectId != null && !projectId.equals(page.projectId())) continue;
            for (var action : page.actions()) {
                var row = current.get(action.id());
                if (row == null || !eligible(caller, page, action, row.getEffect(), publicationKeySlug)
                        || "DRAFT_APPROVAL".equalsIgnoreCase(Objects.toString(policies.get(action.id()), "").trim())
                        || !Objects.equals(page.projectId(), row.getProjectId())
                        || !Objects.equals(page.id(), row.getPageId())
                        || !Objects.equals(page.pageKey(), row.getPageKey())
                        || !Objects.equals(action.actionKey(), row.getActionKey())
                        || !Objects.equals(caller.projectCode(), row.getProjectCode())
                        || !StringUtils.hasText(row.getCatalogHash())
                        || !row.getCatalogHash().equals(PageActionContractFingerprint.of(action, page, mapper))) continue;
                boolean visible = employeeRoles != null && roleAllowed(caller, action) && (!StringUtils.hasText(action.permissionKey())
                        || ControlToolAclDecisionService.DECISION_ALLOW.equals(decisions.get(action.permissionKey().trim())));
                result.add(new Row(page, action, row, visible));
            }
        }
        return result;
    }

    private static String version(Pin pin, String effect) {
        return InternalServiceHmac.bodySha256Hex((pin.approvalId() + ":" + pin.revision() + ":" + effect + ":" + pin.catalogHash())
                .getBytes(StandardCharsets.UTF_8));
    }

    /** Only unpublished draft rules can need the live project-module directory. */
    Map<String, Map<String, String>> groups(Caller caller, Long projectId) {
        var scope = caller.scope();
        if (scope == null || !scope.usesModules()
                || scope.modules().keySet().stream().noneMatch(key -> key.startsWith(AgentCapabilityScope.PROJECT_MODULE)))
            return Map.of();
        return projectModules.groups(projectId, caller.projectCode());
    }

    static boolean inScope(Caller caller, PageView page, ActionView action, String effect, boolean navigation,
                           Pin pin, Map<String, Map<String, String>> groups) {
        if (caller.scope() == null) return true;
        String nav = AgentCapabilityScope.page(page.pageKey());
        var keys = groups.getOrDefault(nav, Map.of()).keySet();
        return caller.scope().permits(caller.projectCode(), navigation ? nav
                : AgentCapabilityScope.action(page.pageKey(), action.actionKey()),
                navigation || "PAGE_READ".equals(effect), keys, caller.scope().pins() == null ? null : version(pin, effect));
    }

    static boolean allowed(Caller caller, PageView page, ActionView action, String effect) {
        return eligible(caller, page, action, effect, null) && roleAllowed(caller, action);
    }

    private static boolean roleAllowed(Caller caller, ActionView action) {
        if (!StringUtils.hasText(action.permissionKey())) return true;
        if (caller.permissionRoles() == null) return false;
        var roles = caller.permissionRoles().get(action.permissionKey().trim());
        return roles == null || (caller.roles() != null && roles.stream().anyMatch(caller.roles()::contains));
    }

    private static boolean eligible(Caller caller, PageView page, ActionView action, String effect, String publicationKeySlug) {
        if (page == null || action == null || !"ACTIVE".equals(page.lifecycleStatus()) || !"ACTIVE".equals(action.status())
                || !caller.projectCode().equals(page.projectCode()) || !caller.projectCode().equals(action.projectCode())
                || !Objects.equals(page.projectId(), action.projectId()) || !Objects.equals(page.pageKey(), action.pageKey())
                || !Objects.equals(page.id(), action.pageId()) || PageActionRiskFloor.requiresConfirmation(action) == null
                || "IRREVERSIBLE".equalsIgnoreCase(action.riskLevel().trim())
                || (action.allowedAgentIds() != null && !action.allowedAgentIds().isEmpty()
                    && !action.allowedAgentIds().contains(caller.agentId())
                    && !(StringUtils.hasText(publicationKeySlug) && action.allowedAgentIds().contains(publicationKeySlug)))) return false;
        return "PAGE_READ".equals(effect) ? PageActionEffectReviewService.readable(action, page)
                : "PAGE_LOCAL_DRAFT".equals(effect) && TrustedPageDraftInputContract.staticRoute(page.routePattern())
                    && TrustedPageDraftInputContract.validSchema(action.inputSchema());
    }
}
