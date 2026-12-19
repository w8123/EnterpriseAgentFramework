package com.enterprise.ai.control.aicoding.onboarding;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.control.aicoding.application.AiCodingTaskEventService;
import com.enterprise.ai.control.mcp.application.CompositeMcpItemContractResolver;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationStatus;
import com.enterprise.ai.control.aicoding.retrofit.ProjectRetrofitRecordContract;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.identity.PlatformAiConnectionService;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionView;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.application.employee.McpEmployeeAccessService;
import com.enterprise.ai.control.mcp.application.port.McpPublicationRepository;
import com.enterprise.ai.control.mcp.application.publication.McpPublicationApplicationService;
import com.enterprise.ai.control.mcp.domain.employee.McpEmployeeAccess;
import com.enterprise.ai.control.mcp.domain.publication.McpPublication;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItem;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingPageCatalogPort.ActionSyncSpec;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingPageCatalogPort.CatalogPageState;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingPageCatalogPort.PageSyncSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import feign.FeignException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Coordinates the end-to-end developer onboarding closed loop between external AI coding tools
 * (WorkBuddy, Codex, Claude Code, Cursor, TRAE) and the ReachAI Project Onboarding Workbench.
 *
 * <p>Stores only a lightweight structured checkpoint (stage, active heartbeat lease, discovered
 * modules, dual-end selections, work queue, bounded work logs, and sensitive interface decisions)
 * without storing secrets, raw source files, or full chat transcripts.</p>
 */
@Service
public class ProjectOnboardingCheckpointService {

    public static final String SCHEMA_VERSION = "reachai.onboarding-checkpoint.v1";

    public static final String STAGE_NOT_STARTED = "NOT_STARTED";
    public static final String STAGE_CONNECTING = "CONNECTING";
    public static final String STAGE_SELECTING_MODULES = "SELECTING_MODULES";
    public static final String STAGE_RETROFITTING = "RETROFITTING";
    public static final String STAGE_AWAITING_RISK_CONFIRM = "AWAITING_RISK_CONFIRM";
    public static final String STAGE_READY_TO_OPEN = "READY_TO_OPEN";
    public static final String STAGE_OPENED = "OPENED";

    public static final Set<String> VALID_STAGES = Set.of(
            STAGE_NOT_STARTED,
            STAGE_CONNECTING,
            STAGE_SELECTING_MODULES,
            STAGE_RETROFITTING,
            STAGE_AWAITING_RISK_CONFIRM,
            STAGE_READY_TO_OPEN,
            STAGE_OPENED);

    public static final Set<String> AI_REPORTABLE_STAGES = Set.of(
            STAGE_CONNECTING,
            STAGE_SELECTING_MODULES,
            STAGE_RETROFITTING,
            STAGE_AWAITING_RISK_CONFIRM,
            STAGE_READY_TO_OPEN);

    public static final Set<String> PAGE_SUBMIT_POLICIES = Set.of("PAGE_CONFIRM", "AUTO", "DRAFT_APPROVAL");
    public static final Set<String> RISK_RESOLUTIONS = Set.of("PENDING", "SKIP", "KEEP_WITH_APPROVAL");

    static final Duration DISCONNECT_TIMEOUT = Duration.ofMinutes(5);
    public static final int SMALL_PROJECT_MAX_MODULES = 6;
    public static final int SMALL_PROJECT_MAX_PAGES = 15;
    public static final int SMALL_PROJECT_MAX_CAPABILITIES = 30;
    public static final int LARGE_PROJECT_PILOT_TARGET_MODULES = 3;
    public static final int LARGE_PROJECT_PILOT_MAX_PAGES = 10;
    public static final int LARGE_PROJECT_PILOT_MAX_CAPABILITIES = 20;
    public static final String BACKEND_CAPABILITY_MODE_ANNOTATION = "ANNOTATION";
    private static final int MAX_MODULES = 40;
    private static final int MAX_WORK_LOGS = 50;
    private static final DateTimeFormatter TIME_HM = DateTimeFormatter.ofPattern("HH:mm");

    private final ProjectOnboardingCheckpointMapper checkpointMapper;
    private final CapabilityProjectOnboardingClient capabilityClient;
    private final ProjectOnboardingPageCatalogPort pageCatalogPort;
    private final ObjectMapper objectMapper;
    private PlatformAiConnectionService connectionService;
    private CompositeMcpItemContractResolver contractResolver;

    @Autowired
    public void setContractResolver(CompositeMcpItemContractResolver resolver) {
        contractResolver = resolver;
    }
    private McpEmployeeAccessService employeeAccessService;
    private McpPublicationApplicationService publicationService;
    private McpPublicationRepository publicationRepository;
    private AiCodingTaskEventService aiCodingTaskEventService;

    @Autowired
    public ProjectOnboardingCheckpointService(ProjectOnboardingCheckpointMapper checkpointMapper,
                                              CapabilityProjectOnboardingClient capabilityClient,
                                              @Autowired(required = false) ProjectOnboardingPageCatalogPort pageCatalogPort,
                                              ObjectMapper objectMapper) {
        this.checkpointMapper = checkpointMapper;
        this.capabilityClient = capabilityClient;
        this.pageCatalogPort = pageCatalogPort;
        this.objectMapper = objectMapper;
    }

    @Autowired(required = false)
    public void setConnectionService(PlatformAiConnectionService connectionService) {
        this.connectionService = connectionService;
    }

    @Autowired(required = false)
    public void setEmployeeAccessService(McpEmployeeAccessService employeeAccessService) {
        this.employeeAccessService = employeeAccessService;
    }

    @Autowired(required = false)
    public void setPublicationService(McpPublicationApplicationService publicationService) {
        this.publicationService = publicationService;
    }

    @Autowired(required = false)
    public void setPublicationRepository(McpPublicationRepository publicationRepository) {
        this.publicationRepository = publicationRepository;
    }

    @Autowired(required = false)
    public void setAiCodingTaskEventService(AiCodingTaskEventService aiCodingTaskEventService) {
        this.aiCodingTaskEventService = aiCodingTaskEventService;
    }

    public record ModuleSelectionCommand(List<String> selectedModuleKeys, Boolean confirmStart, Integer expectedRevision) {
    }

    public record RiskDecisionCommand(String itemKey, String resolution, Integer expectedRevision) {
    }

    public record OpenConfirmationCommand(List<WritePolicyChoice> writePolicies, Boolean writeApprovalRequired, Integer expectedRevision) {
    }

    public record WritePolicyChoice(String targetKey, String targetKind, String pageKey, String actionKey, String policy) {
    }

    public record OnboardingPageProjection(String moduleKey,
                                           String moduleName,
                                           String moduleStatus,
                                           boolean moduleSelected,
                                           String pageKey,
                                           String title,
                                           String routePattern,
                                           String componentPath,
                                           String pageStatus,
                                           boolean opened,
                                           boolean readyToOpen,
                                           boolean inProgress,
                                           boolean scannedOnly) {
    }

    public record OnboardingProjectSnapshot(long projectId,
                                            String projectCode,
                                            String stage,
                                            String openedBy,
                                            LocalDateTime openedAt,
                                            Map<String, OnboardingPageProjection> pagesByKey) {
    }

    public record CatalogPageSyncItem(String pageKey,
                                      String moduleKey,
                                      String moduleName,
                                      String title,
                                      String routePattern,
                                      String componentPath,
                                      boolean onboarded,
                                      List<ActionSyncSpec> actions) {
    }

    // =========================================================================
    // CONSOLE OPERATIONS
    // =========================================================================

    public Map<String, Object> getForConsole(PlatformAuthenticatedSession actor, String projectCode) {
        requireProjectPermission(actor, projectCode, false);
        ProjectMeta project = requireProject(projectCode);
        ProjectOnboardingCheckpointEntity entity = findByProjectIdSafe(project.projectId());
        if (entity != null) {
            ensureCatalogSyncedForEntity(entity, project.businessPageUrl());
        }
        return buildView(project, entity, LocalDateTime.now());
    }

    // =========================================================================
    // UNIFIED CROSS-WORKBENCH PROJECTION & BIDIRECTIONAL SYNC
    // =========================================================================

    public Optional<OnboardingProjectSnapshot> readProjectSnapshot(String projectCode) {
        if (!StringUtils.hasText(projectCode)) {
            return Optional.empty();
        }
        ProjectOnboardingCheckpointEntity entity = findByProjectCodeSafe(projectCode.trim());
        if (entity == null || entity.getProjectId() == null) {
            return Optional.empty();
        }
        ObjectNode root = parseRoot(entity.getCheckpointJson());
        String stage = StringUtils.hasText(entity.getStage()) ? entity.getStage().trim().toUpperCase(Locale.ROOT) : STAGE_NOT_STARTED;
        Map<String, OnboardingPageProjection> pagesByKey = new LinkedHashMap<>();
        for (JsonNode mNode : ensureArray(root, "modules")) {
            String moduleKey = text(mNode.get("moduleKey"));
            String moduleName = textOrDefault(mNode.get("moduleName"), moduleKey);
            String moduleStatus = text(mNode.get("status")).toUpperCase(Locale.ROOT);
            boolean moduleSelected = mNode.path("selected").asBoolean(false);
            for (JsonNode pNode : mNode.path("pages")) {
                String pageKey = text(pNode.get("pageKey"));
                if (pageKey.isEmpty()) {
                    continue;
                }
                String title = textOrDefault(pNode.get("title"), pageKey);
                String routePattern = pNode.hasNonNull("routePattern") ? pNode.get("routePattern").asText() : null;
                String componentPath = pNode.hasNonNull("componentPath") ? pNode.get("componentPath").asText() : null;
                String pageStatus = text(pNode.get("status")).toUpperCase(Locale.ROOT);
                boolean opened = "OPENED".equals(moduleStatus)
                        || "OPENED".equals(pageStatus)
                        || (moduleSelected && STAGE_OPENED.equals(stage));
                boolean readyToOpen = !opened && moduleSelected
                        && ("DONE".equals(moduleStatus) || STAGE_READY_TO_OPEN.equals(stage));
                boolean inProgress = !opened && !readyToOpen && moduleSelected
                        && ("QUEUED".equals(moduleStatus)
                        || "IN_PROGRESS".equals(moduleStatus)
                        || "RUNNING".equals(moduleStatus)
                        || STAGE_RETROFITTING.equals(stage)
                        || STAGE_AWAITING_RISK_CONFIRM.equals(stage));
                boolean scannedOnly = !opened && !readyToOpen && !inProgress;
                pagesByKey.put(pageKey, new OnboardingPageProjection(
                        moduleKey,
                        moduleName,
                        moduleStatus,
                        moduleSelected,
                        pageKey,
                        title,
                        routePattern,
                        componentPath,
                        pageStatus,
                        opened,
                        readyToOpen,
                        inProgress,
                        scannedOnly));
            }
        }
        return Optional.of(new OnboardingProjectSnapshot(
                entity.getProjectId(),
                entity.getProjectCode(),
                stage,
                entity.getOpenedBy(),
                entity.getOpenedAt(),
                pagesByKey));
    }

    /**
     * Idempotently backfills any pages present in the onboarding checkpoint that are missing
     * or stale in the canonical Page Workbench catalog ({@code control_project_page}).
     */
    public synchronized void ensureCatalogSynced(String projectCode) {
        if (!StringUtils.hasText(projectCode) || pageCatalogPort == null) {
            return;
        }
        ProjectOnboardingCheckpointEntity entity = findByProjectCodeSafe(projectCode.trim());
        if (entity == null || entity.getProjectId() == null) {
            return;
        }
        ensureCatalogSyncedForEntity(entity, null);
    }

    private void ensureCatalogSyncedForEntity(ProjectOnboardingCheckpointEntity entity, String knownBusinessPageUrl) {
        if (entity == null || entity.getProjectId() == null || pageCatalogPort == null) {
            return;
        }
        ObjectNode root = parseRoot(entity.getCheckpointJson());
        ArrayNode modules = ensureArray(root, "modules");
        if (modules.isEmpty()) {
            return;
        }
        Map<String, CatalogPageState> catalogStates = pageCatalogPort.listCatalogPageStates(entity.getProjectId());
        String stage = StringUtils.hasText(entity.getStage()) ? entity.getStage().trim().toUpperCase(Locale.ROOT) : STAGE_NOT_STARTED;
        boolean includeOnboardedSelected = STAGE_OPENED.equals(stage);
        boolean needsSync = false;
        for (JsonNode mNode : modules) {
            boolean selected = mNode.path("selected").asBoolean(false);
            String modStatus = text(mNode.get("status")).toUpperCase(Locale.ROOT);
            String modKey = text(mNode.get("moduleKey"));
            String modName = text(mNode.get("moduleName"));
            boolean modOnboarded = "OPENED".equals(modStatus)
                    || (selected && (includeOnboardedSelected || "DONE".equals(modStatus)));
            for (JsonNode pNode : mNode.path("pages")) {
                String pageKey = text(pNode.get("pageKey"));
                if (pageKey.isEmpty()) {
                    continue;
                }
                boolean pageOnboarded = modOnboarded || "OPENED".equalsIgnoreCase(text(pNode.get("status")));
                CatalogPageState existing = catalogStates.get(pageKey);
                if (existing == null) {
                    needsSync = true;
                    break;
                }
                if (pageOnboarded && ("AI_SCAN".equalsIgnoreCase(existing.sourceType()) || existing.activeActionCount() == 0)) {
                    needsSync = true;
                    break;
                }
                if ((!modKey.isEmpty() && !StringUtils.hasText(existing.moduleKey()))
                        || (!modName.isEmpty() && !StringUtils.hasText(existing.moduleName()))) {
                    needsSync = true;
                    break;
                }
            }
            if (needsSync) {
                break;
            }
        }
        if (STAGE_OPENED.equals(stage) && aiCodingTaskEventService != null) {
            try {
                aiCodingTaskEventService.completeProjectOnboardingByWorkbench(
                        entity.getProjectCode(),
                        StringUtils.hasText(entity.getOpenedBy()) ? entity.getOpenedBy() : "system",
                        "项目接入工作台已确认开放，接入任务已自动结束",
                        entity.getOpenedAt());
            } catch (RuntimeException ignored) {
            }
        }
        if (!needsSync) {
            return;
        }
        Map<String, String> policyMap = new LinkedHashMap<>();
        for (JsonNode policyNode : ensureArray(root, "writePolicies")) {
            String pk = text(policyNode.get("pageKey"));
            String ak = text(policyNode.get("actionKey"));
            String pol = text(policyNode.get("policy"));
            if (!pk.isEmpty() && !ak.isEmpty() && !pol.isEmpty()) {
                policyMap.put(pk + "#" + ak, pol);
            }
        }
        String businessPageUrl = StringUtils.hasText(knownBusinessPageUrl)
                ? knownBusinessPageUrl
                : resolveBusinessPageUrlSafe(entity.getProjectCode());
        ProjectMeta meta = new ProjectMeta(
                entity.getProjectId(),
                entity.getProjectCode(),
                entity.getProjectCode(),
                true,
                null,
                false,
                null,
                businessPageUrl);
        syncModulePagesToCatalog(meta, root, policyMap, LocalDateTime.now(), includeOnboardedSelected);
    }

    /**
     * Reverse-syncs a page created, scanned, or verified from Page Access Center / Embed SDK
     * back into the project's onboarding checkpoint if one exists, keeping modules and pages 1:1.
     */
    public synchronized void recordCatalogPageUpsert(String projectCode, CatalogPageSyncItem item) {
        if (!StringUtils.hasText(projectCode) || item == null || !StringUtils.hasText(item.pageKey())) {
            return;
        }
        ProjectOnboardingCheckpointEntity entity = findByProjectCodeSafe(projectCode.trim());
        if (entity == null || entity.getProjectId() == null) {
            return;
        }
        ObjectNode root = parseRoot(entity.getCheckpointJson());
        ArrayNode modules = ensureArray(root, "modules");
        String pageKey = item.pageKey().trim();
        String title = StringUtils.hasText(item.title()) ? item.title().trim() : pageKey;
        String stage = StringUtils.hasText(entity.getStage()) ? entity.getStage().trim().toUpperCase(Locale.ROOT) : STAGE_NOT_STARTED;
        String targetOnboardedStatus = STAGE_OPENED.equals(stage) ? "OPENED" : "DONE";

        ObjectNode matchedModule = null;
        ObjectNode matchedPage = null;
        for (JsonNode mNode : modules) {
            if (!(mNode instanceof ObjectNode mod)) continue;
            for (JsonNode pNode : ensureArray(mod, "pages")) {
                if (pNode instanceof ObjectNode page && pageKey.equals(text(page.get("pageKey")))) {
                    matchedModule = mod;
                    matchedPage = page;
                    break;
                }
            }
            if (matchedPage != null) break;
        }

        boolean changed = false;
        if (matchedPage != null) {
            if (!title.equals(text(matchedPage.get("title")))) {
                matchedPage.put("title", title);
                changed = true;
            }
            if (StringUtils.hasText(item.routePattern()) && !item.routePattern().trim().equals(text(matchedPage.get("routePattern")))) {
                matchedPage.put("routePattern", item.routePattern().trim());
                changed = true;
            }
            if (StringUtils.hasText(item.componentPath()) && !item.componentPath().trim().equals(text(matchedPage.get("componentPath")))) {
                matchedPage.put("componentPath", item.componentPath().trim());
                changed = true;
            }
            if (item.actions() != null && !item.actions().isEmpty()) {
                ArrayNode nextActions = buildActionsArray(item.actions());
                // The SDK supplies the live contract. Business aliases belong to the checkpoint.
                Map<String, String> aliases = new java.util.HashMap<>();
                for (JsonNode prior : matchedPage.path("actions")) {
                    String alias = text(prior.get("targetAlias"));
                    if (!alias.isBlank()) aliases.put(text(prior.get("actionKey")), alias);
                }
                for (JsonNode next : nextActions) {
                    String alias = aliases.get(text(next.get("actionKey")));
                    if (alias != null) ((ObjectNode) next).put("targetAlias", alias);
                }
                if (!nextActions.equals(matchedPage.get("actions"))) {
                    matchedPage.set("actions", nextActions);
                    changed = true;
                }
            }
            if (item.onboarded()) {
                String currentStatus = text(matchedPage.get("status")).toUpperCase(Locale.ROOT);
                if (!"OPENED".equals(currentStatus) && !targetOnboardedStatus.equals(currentStatus)) {
                    matchedPage.put("status", targetOnboardedStatus);
                    changed = true;
                }
            }
        } else {
            String targetModKey = StringUtils.hasText(item.moduleKey()) ? item.moduleKey().trim() : "page-workbench";
            String targetModName = StringUtils.hasText(item.moduleName())
                    ? item.moduleName().trim()
                    : ("page-workbench".equals(targetModKey) ? "未分组页面" : targetModKey);
            for (JsonNode mNode : modules) {
                if (!(mNode instanceof ObjectNode mod)) continue;
                if (targetModKey.equals(text(mod.get("moduleKey")))
                        || (!targetModName.isEmpty() && targetModName.equals(text(mod.get("moduleName"))))) {
                    matchedModule = mod;
                    break;
                }
            }
            if (matchedModule == null) {
                matchedModule = objectMapper.createObjectNode();
                matchedModule.put("moduleKey", targetModKey);
                matchedModule.put("moduleName", targetModName);
                matchedModule.put("selected", item.onboarded());
                matchedModule.put("status", item.onboarded() ? targetOnboardedStatus : "DISCOVERED");
                matchedModule.set("pages", objectMapper.createArrayNode());
                matchedModule.set("capabilities", objectMapper.createArrayNode());
                modules.add(matchedModule);
            }
            ObjectNode newPage = objectMapper.createObjectNode();
            newPage.put("pageKey", pageKey);
            newPage.put("title", title);
            if (StringUtils.hasText(item.routePattern())) {
                newPage.put("routePattern", item.routePattern().trim());
            }
            if (StringUtils.hasText(item.componentPath())) {
                newPage.put("componentPath", item.componentPath().trim());
            }
            newPage.put("status", item.onboarded() ? targetOnboardedStatus : "IDLE");
            if (item.actions() != null && !item.actions().isEmpty()) {
                newPage.set("actions", buildActionsArray(item.actions()));
                boolean hasWrite = item.actions().stream()
                        .anyMatch(a -> a != null && ("WRITE".equalsIgnoreCase(a.riskLevel()) || "HIGH".equalsIgnoreCase(a.riskLevel()) || a.confirmRequired()));
                newPage.put("writeOperation", hasWrite);
            }
            ensureArray(matchedModule, "pages").add(newPage);
            changed = true;
        }

        if (matchedModule != null && item.onboarded()) {
            if (maybePromoteModuleIfAllPagesOnboarded(matchedModule, targetOnboardedStatus)) {
                changed = true;
            }
        }
        if (changed) {
            LocalDateTime now = LocalDateTime.now();
            persistEntity(entity, root, "page-workbench-sync", now);
        }
    }

    /**
     * Reverse-syncs a completed single-page onboarding workflow in Page Access Center
     * back into the onboarding checkpoint so both surfaces show the page as onboarded.
     */
    public synchronized void recordSinglePageCompleted(String projectCode, String pageKey) {
        if (!StringUtils.hasText(projectCode) || !StringUtils.hasText(pageKey)) {
            return;
        }
        ProjectOnboardingCheckpointEntity entity = findByProjectCodeSafe(projectCode.trim());
        if (entity == null || entity.getProjectId() == null) {
            return;
        }
        ObjectNode root = parseRoot(entity.getCheckpointJson());
        String key = pageKey.trim();
        boolean changed = false;
        for (JsonNode mNode : ensureArray(root, "modules")) {
            if (!(mNode instanceof ObjectNode mod)) continue;
            for (JsonNode pNode : ensureArray(mod, "pages")) {
                if (pNode instanceof ObjectNode page && key.equals(text(page.get("pageKey")))) {
                    if (!"OPENED".equalsIgnoreCase(text(page.get("status")))) {
                        page.put("status", "OPENED");
                        changed = true;
                    }
                    if (maybePromoteModuleIfAllPagesOnboarded(mod, "OPENED")) {
                        changed = true;
                    }
                    break;
                }
            }
        }
        if (changed) {
            LocalDateTime now = LocalDateTime.now();
            appendWorkLog(root, "pw-done-" + key + "-" + (entity.getRevision() == null ? 1 : entity.getRevision() + 1),
                    now, "页面接入中心已完成单页接入：" + key);
            persistEntity(entity, root, "page-workbench-sync", now);
        }
    }

    /**
     * Reverse-syncs page deletion from Page Catalog / Embed Management back into the
     * onboarding checkpoint so removed pages do not linger as ghost entries.
     */
    public synchronized void recordCatalogPageDeleted(String projectCode, String pageKey) {
        if (!StringUtils.hasText(projectCode) || !StringUtils.hasText(pageKey)) {
            return;
        }
        ProjectOnboardingCheckpointEntity entity = findByProjectCodeSafe(projectCode.trim());
        if (entity == null || entity.getProjectId() == null) {
            return;
        }
        ObjectNode root = parseRoot(entity.getCheckpointJson());
        ArrayNode modules = ensureArray(root, "modules");
        String key = pageKey.trim();
        boolean changed = false;
        for (int mi = modules.size() - 1; mi >= 0; mi--) {
            JsonNode mNode = modules.get(mi);
            if (!(mNode instanceof ObjectNode mod)) continue;
            ArrayNode pages = ensureArray(mod, "pages");
            for (int pi = pages.size() - 1; pi >= 0; pi--) {
                if (key.equals(text(pages.get(pi).get("pageKey")))) {
                    pages.remove(pi);
                    changed = true;
                }
            }
            if (changed && pages.isEmpty() && ensureArray(mod, "capabilities").isEmpty()
                    && !"OPENED".equalsIgnoreCase(text(mod.get("status")))) {
                modules.remove(mi);
            }
        }
        if (changed) {
            persistEntity(entity, root, "page-workbench-sync", LocalDateTime.now());
        }
    }

    private ArrayNode buildActionsArray(List<ActionSyncSpec> actions) {
        ArrayNode arr = objectMapper.createArrayNode();
        for (ActionSyncSpec spec : actions) {
            if (spec == null || !StringUtils.hasText(spec.actionKey())) continue;
            ObjectNode aNode = objectMapper.createObjectNode();
            aNode.put("actionKey", spec.actionKey().trim());
            aNode.put("title", StringUtils.hasText(spec.title()) ? spec.title().trim() : spec.actionKey().trim());
            aNode.put("riskLevel", StringUtils.hasText(spec.riskLevel()) ? spec.riskLevel().trim().toUpperCase(Locale.ROOT) : "READ");
            aNode.put("confirmRequired", spec.confirmRequired());
            if (StringUtils.hasText(spec.submitPolicy())) {
                aNode.put("submitPolicy", spec.submitPolicy().trim().toUpperCase(Locale.ROOT));
            }
            arr.add(aNode);
        }
        return arr;
    }

    private static boolean maybePromoteModuleIfAllPagesOnboarded(ObjectNode mod, String targetStatus) {
        if ("OPENED".equalsIgnoreCase(text(mod.get("status")))) {
            return false;
        }
        JsonNode pagesNode = mod.get("pages");
        if (pagesNode == null || !pagesNode.isArray() || pagesNode.isEmpty()) {
            return false;
        }
        JsonNode capsNode = mod.get("capabilities");
        if (capsNode != null && capsNode.isArray() && !capsNode.isEmpty()) {
            // Module also has backend capabilities; leave module-level OPENED confirmation to Project Onboarding Workbench
            return false;
        }
        for (JsonNode p : pagesNode) {
            String ps = text(p.get("status")).toUpperCase(Locale.ROOT);
            if (!"OPENED".equals(ps) && !"DONE".equals(ps)) {
                return false;
            }
        }
        mod.put("selected", true);
        mod.put("status", targetStatus);
        return true;
    }

    public synchronized Map<String, Object> updateModuleSelection(PlatformAuthenticatedSession actor,
                                                                  String projectCode,
                                                                  ModuleSelectionCommand command) {
        requireProjectPermission(actor, projectCode, true);
        if (command == null || command.selectedModuleKeys() == null) {
            throw new IllegalArgumentException("请选择要接入的业务模块");
        }
        ProjectMeta project = requireProject(projectCode);
        ProjectOnboardingCheckpointEntity entity = requireCheckpoint(project);
        checkExpectedRevision(entity, command.expectedRevision());

        Set<String> selectedSet = new LinkedHashSet<>();
        for (String key : command.selectedModuleKeys()) {
            if (StringUtils.hasText(key)) {
                selectedSet.add(key.trim());
            }
        }
        if (Boolean.TRUE.equals(command.confirmStart()) && selectedSet.isEmpty()) {
            throw new IllegalArgumentException("请至少勾选 1 个要接入的业务模块");
        }

        ObjectNode root = parseRoot(entity.getCheckpointJson());
        ArrayNode modules = ensureArray(root, "modules");
        if (modules.isEmpty()) {
            throw new IllegalStateException("AI 编码工具尚未汇报业务模块，暂时无法选择");
        }
        Set<String> alreadyOpenedKeys = new LinkedHashSet<>();
        for (JsonNode item : modules) {
            if (item instanceof ObjectNode mod && "OPENED".equals(text(mod.get("status")))) {
                String mk = text(mod.get("moduleKey"));
                if (!mk.isEmpty()) alreadyOpenedKeys.add(mk);
            }
        }
        boolean expandingFromOpened = STAGE_OPENED.equals(entity.getStage());
        if (expandingFromOpened && Boolean.TRUE.equals(command.confirmStart())) {
            boolean hasNewModule = selectedSet.stream().anyMatch(k -> !alreadyOpenedKeys.contains(k));
            if (!hasNewModule) {
                throw new IllegalArgumentException("请至少勾选 1 个尚未接入的业务模块");
            }
        }

        List<String> selectedNames = new ArrayList<>();
        List<String> newlyQueuedNames = new ArrayList<>();
        for (JsonNode item : modules) {
            if (item instanceof ObjectNode mod) {
                String modKey = text(mod.get("moduleKey"));
                String modName = textOrDefault(mod.get("moduleName"), modKey);
                if (alreadyOpenedKeys.contains(modKey)) {
                    // Already opened modules stay locked as OPENED during incremental expansion
                    mod.put("selected", true);
                    mod.put("status", "OPENED");
                    selectedNames.add(modName);
                    continue;
                }
                boolean picked = selectedSet.contains(modKey);
                mod.put("selected", picked);
                if (picked) {
                    selectedNames.add(modName);
                    String currentStatus = text(mod.get("status"));
                    if ("DISCOVERED".equals(currentStatus) || "SKIPPED".equals(currentStatus) || currentStatus.isEmpty()) {
                        mod.put("status", Boolean.TRUE.equals(command.confirmStart()) ? "QUEUED" : "DISCOVERED");
                    }
                    if (expandingFromOpened && Boolean.TRUE.equals(command.confirmStart())) {
                        newlyQueuedNames.add(modName);
                    }
                } else if ("DISCOVERED".equals(text(mod.get("status"))) || "QUEUED".equals(text(mod.get("status")))) {
                    mod.put("status", "SKIPPED");
                }
            }
        }

        LocalDateTime now = LocalDateTime.now();
        String username = actor.user().getUsername();
        if (Boolean.TRUE.equals(command.confirmStart())) {
            root.put("selectionConfirmed", true);
            root.put("selectionConfirmedBy", username);
            root.put("selectionConfirmedAt", formatTime(now));
            if (STAGE_SELECTING_MODULES.equals(entity.getStage())) {
                entity.setStage(STAGE_RETROFITTING);
                appendWorkLog(root, "web-sel-" + now.toEpochSecond(java.time.ZoneOffset.UTC) + "-" + entity.getRevision(), now,
                        "在页面确认接入模块（共 " + selectedNames.size() + " 个）：" + String.join("、", selectedNames));
            } else if (expandingFromOpened) {
                int round = root.path("incrementalRound").asInt(0) + 1;
                root.put("incrementalRound", round);
                entity.setStage(STAGE_RETROFITTING);
                appendWorkLog(root, "web-inc-" + round + "-" + entity.getRevision(), now,
                        "发起第 " + round + " 批增量接入，新增 " + newlyQueuedNames.size() + " 个模块："
                                + String.join("、", newlyQueuedNames)
                                + "（已开放的 " + alreadyOpenedKeys.size() + " 个模块保持运行）");
            }
            // Keep scanned-only unselected modules synced as AI_SCAN (un-onboarded) in Page Workbench
            syncModulePagesToCatalog(project, root, Map.of(), now, false);
        } else {
            root.put("selectionConfirmed", false);
        }

        persistEntity(entity, root, username, now);
        return buildView(project, entity, now);
    }

    public synchronized Map<String, Object> resolveRiskDecision(PlatformAuthenticatedSession actor,
                                                                String projectCode,
                                                                RiskDecisionCommand command) {
        requireProjectPermission(actor, projectCode, true);
        if (command == null || !StringUtils.hasText(command.itemKey()) || !StringUtils.hasText(command.resolution())) {
            throw new IllegalArgumentException("请指定敏感接口标识与处理方式");
        }
        String resolution = command.resolution().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("SKIP", "KEEP_WITH_APPROVAL").contains(resolution)) {
            throw new IllegalArgumentException("处理方式必须是 SKIP 或 KEEP_WITH_APPROVAL");
        }

        ProjectMeta project = requireProject(projectCode);
        ProjectOnboardingCheckpointEntity entity = requireCheckpoint(project);
        checkExpectedRevision(entity, command.expectedRevision());

        ObjectNode root = parseRoot(entity.getCheckpointJson());
        ArrayNode risks = ensureArray(root, "pendingRiskItems");
        LocalDateTime now = LocalDateTime.now();
        String username = actor.user().getUsername();
        boolean matched = false;
        boolean anyStillPending = false;
        String resolvedTitle = command.itemKey().trim();

        for (JsonNode node : risks) {
            if (node instanceof ObjectNode risk) {
                String key = text(risk.get("itemKey"));
                if (command.itemKey().trim().equals(key)) {
                    risk.put("resolution", resolution);
                    risk.put("resolvedBy", username);
                    risk.put("resolvedAt", formatTime(now));
                    resolvedTitle = textOrDefault(risk.get("title"), key);
                    matched = true;
                }
                if ("PENDING".equals(textOrDefault(risk.get("resolution"), "PENDING"))) {
                    anyStillPending = true;
                }
            }
        }
        if (!matched) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "未找到待确认的敏感接口：" + command.itemKey());
        }

        if ("SKIP".equals(resolution)) {
            ArrayNode excluded = ensureArray(root, "excludedItems");
            ObjectNode ex = objectMapper.createObjectNode();
            ex.put("target", command.itemKey().trim());
            ex.put("title", resolvedTitle);
            ex.put("category", "SENSITIVE_WRITE");
            ex.put("reason", "开发者在工作台确认跳过，不向员工 AI 开放");
            excluded.add(ex);
        }

        if (!anyStillPending && STAGE_AWAITING_RISK_CONFIRM.equals(entity.getStage())) {
            entity.setStage(STAGE_RETROFITTING);
        }
        appendWorkLog(root, "web-risk-" + command.itemKey().trim() + "-" + entity.getRevision(), now,
                ("SKIP".equals(resolution) ? "已确认跳过敏感接口：" : "已确认保留敏感接口（要求主管审批）：") + resolvedTitle);

        persistEntity(entity, root, username, now);
        return buildView(project, entity, now);
    }

    @org.springframework.transaction.annotation.Transactional
    public synchronized Map<String, Object> confirmAndOpen(PlatformAuthenticatedSession actor,
                                                           String projectCode,
                                                           OpenConfirmationCommand command) {
        requireProjectPermission(actor, projectCode, true);
        ProjectMeta project = requireProject(projectCode);
        ProjectOnboardingCheckpointEntity entity = requireCheckpoint(project);
        if (command != null) {
            checkExpectedRevision(entity, command.expectedRevision());
        }
        if (!Set.of(STAGE_READY_TO_OPEN, STAGE_OPENED).contains(entity.getStage())) {
            throw new IllegalStateException("当前模块尚未完成接入对账，请等模块就绪后再确认开放");
        }

        ObjectNode root = parseRoot(entity.getCheckpointJson());
        LocalDateTime now = LocalDateTime.now();
        String username = actor.user().getUsername();

        for (JsonNode risk : root.path("pendingRiskItems")) {
            if ("PENDING".equals(risk.path("resolution").asText("PENDING")))
                throw new IllegalStateException("请先处理待确认的敏感操作");
        }
        Map<String,Object> coverage = coverage(project, root);
        if (!Boolean.TRUE.equals(coverage.get("ready"))) {
            throw new IllegalStateException("所选模块业务操作未覆盖，请先补齐原始清单、参数与已接纳契约，再确认开放");
        }

        // 1. Apply and persist write confirmation policies
        Map<String, String> policyMap = new LinkedHashMap<>();
        if (command != null && command.writePolicies() != null) {
            ArrayNode policyNodes = objectMapper.createArrayNode();
            for (WritePolicyChoice choice : command.writePolicies()) {
                if (choice == null || !StringUtils.hasText(choice.policy())) continue;
                String pol = choice.policy().trim().toUpperCase(Locale.ROOT);
                ObjectNode pNode = objectMapper.createObjectNode();
                if (StringUtils.hasText(choice.targetKey())) pNode.put("targetKey", choice.targetKey().trim());
                if (StringUtils.hasText(choice.targetKind())) pNode.put("targetKind", choice.targetKind().trim());
                if (StringUtils.hasText(choice.pageKey())) pNode.put("pageKey", choice.pageKey().trim());
                if (StringUtils.hasText(choice.actionKey())) pNode.put("actionKey", choice.actionKey().trim());
                pNode.put("policy", pol);
                policyNodes.add(pNode);
                if (StringUtils.hasText(choice.pageKey()) && StringUtils.hasText(choice.actionKey())) {
                    policyMap.put(choice.pageKey().trim() + "#" + choice.actionKey().trim(), pol);
                }
            }
            root.set("writePolicies", policyNodes);
        }

        // 2. Sync selected modules (onboarded) and remaining scanned modules (AI_SCAN, un-onboarded)
        syncModulePagesToCatalog(project, root, policyMap, now, true);

        // 3. Mark selected modules as OPENED
        ArrayNode modules = ensureArray(root, "modules");
        int openedModules = 0;
        for (JsonNode node : modules) {
            if (node instanceof ObjectNode mod && mod.path("selected").asBoolean(false)) {
                mod.put("status", "OPENED");
                openedModules++;
            }
        }

        // 4. Provision / enable Employee MCP publication & access if MCP services are wired
        Map<String, Object> mcpOutcome = ensureEmployeeMcpEnabled(
                project, root, command != null ? command.writeApprovalRequired() : null);
        if (!mcpOutcome.isEmpty()) {
            root.set("employeeMcp", objectMapper.valueToTree(mcpOutcome));
        }

        entity.setStage(STAGE_OPENED);
        entity.setOpenedBy(username);
        entity.setOpenedAt(now);
        appendWorkLog(root, "web-open-" + (entity.getRevision() == null ? 1 : entity.getRevision() + 1), now,
                "已确认开放 " + openedModules + " 个业务模块，请核实员工发布版本、角色权限和页面操作审核");

        persistEntity(entity, root, username, now);
        if (aiCodingTaskEventService != null) {
            try {
                aiCodingTaskEventService.completeProjectOnboardingByWorkbench(
                        project.projectCode(),
                        username,
                        "已在项目接入工作台确认开放 " + openedModules + " 个业务模块，接入任务已完成",
                        null);
            } catch (RuntimeException ignored) {
            }
        }
        return buildView(project, entity, now);
    }

    // =========================================================================
    // PLATFORM MCP OPERATIONS (CALLED BY WORKBUDDY / CODEX / CLAUDE CODE)
    // =========================================================================

    public Map<String, Object> readForMcp(ConnectionIdentity actor, String projectCode) {
        requireMcpPermission(actor, projectCode, false);
        ProjectMeta project = requireProject(projectCode);
        ProjectOnboardingCheckpointEntity entity = findByProjectIdSafe(project.projectId());
        return buildView(project, entity, LocalDateTime.now());
    }

    public synchronized Map<String, Object> reportFromMcp(ConnectionIdentity actor, Map<String, Object> command) {
        if (command == null) {
            throw new IllegalArgumentException("检查点汇报内容不能为空");
        }
        String projectCode = ProjectRetrofitRecordContract.requireCleanText(
                "projectCode", stringOrNull(command.get("projectCode")), 128);
        requireMcpPermission(actor, projectCode, true);
        ProjectMeta project = requireProject(projectCode);

        LocalDateTime now = LocalDateTime.now();
        String username = actor.session().user().getUsername();
        ConnectionMeta connMeta = resolveConnectionMeta(actor, stringOrNull(command.get("clientTool")));

        ProjectOnboardingCheckpointEntity entity = findByProjectIdSafe(project.projectId());
        boolean isNew = entity == null;
        if (isNew) {
            entity = new ProjectOnboardingCheckpointEntity();
            entity.setProjectId(project.projectId());
            entity.setProjectCode(project.projectCode());
            entity.setStage(STAGE_CONNECTING);
            entity.setRevision(0);
            entity.setCreatedBy(username);
            entity.setCreatedAt(now);
        } else if (command.get("expectedRevision") instanceof Number expectedRev
                && !Objects.equals(expectedRev.intValue(), entity.getRevision())) {
            throw new IllegalStateException("项目接入检查点已被更新（当前 revision=" + entity.getRevision() + "），请先调用 reachai_onboarding_checkpoint 读取最新状态合并后再汇报");
        }

        ObjectNode root = parseRoot(entity.getCheckpointJson());
        root.put("schema", SCHEMA_VERSION);

        String requestedStage = stringOrNull(command.get("stage"));
        if (requestedStage != null) {
            String normalizedStage = requestedStage.toUpperCase(Locale.ROOT);
            if (!AI_REPORTABLE_STAGES.contains(normalizedStage)) {
                throw new IllegalArgumentException("AI 可汇报的阶段仅限：" + AI_REPORTABLE_STAGES + "（最终 OPENED 须由人在工作台确认开放）");
            }
            entity.setStage(normalizedStage);
        } else if (STAGE_NOT_STARTED.equals(entity.getStage())) {
            entity.setStage(STAGE_CONNECTING);
        }

        // Compact repo context (tech stack, directories, test command - strictly checked for secrets)
        if (command.get("repoContext") instanceof Map<?, ?> repoMap) {
            ObjectNode repoNode = root.withObject("/repoContext");
            copyCleanField(repoMap, repoNode, "techStack", 120);
            copyCleanField(repoMap, repoNode, "backendDir", 260);
            copyCleanField(repoMap, repoNode, "frontendDir", 260);
            copyCleanField(repoMap, repoNode, "verifyCommand", 300);
            copyCleanField(repoMap, repoNode, "breakpointNote", 400);
        }

        // Merge reported modules while preserving existing human selection and already OPENED modules
        if (command.get("modules") instanceof List<?> rawModules) {
            if (rawModules.size() > MAX_MODULES) {
                throw new IllegalArgumentException("单项目业务模块数量上限为 " + MAX_MODULES);
            }
            Map<String, JsonNode> previousByKey = new LinkedHashMap<>();
            for (JsonNode prev : ensureArray(root, "modules")) {
                String k = text(prev.get("moduleKey"));
                if (!k.isEmpty()) previousByKey.put(k, prev);
            }
            boolean selectionAlreadyConfirmed = root.path("selectionConfirmed").asBoolean(false);
            ArrayNode nextModules = objectMapper.createArrayNode();
            Set<String> seenKeys = new LinkedHashSet<>();
            boolean anyExplicitTrue = false;
            boolean anyExplicitFalse = false;
            for (Object item : rawModules) {
                if (!(item instanceof Map<?, ?> modMap)) {
                    throw new IllegalArgumentException("modules[] 必须是对象");
                }
                if (modMap.get("selected") instanceof Boolean explicitSel) {
                    if (explicitSel) anyExplicitTrue = true;
                    else anyExplicitFalse = true;
                }
                ObjectNode normalized = normalizeModuleNode(modMap, previousByKey, selectionAlreadyConfirmed);
                if (!seenKeys.add(text(normalized.get("moduleKey")))) {
                    throw new IllegalArgumentException("模块编码重复");
                }
                nextModules.add(normalized);
            }
            // An incremental report is a patch. Omitting a module cannot erase a gap.
            previousByKey.forEach((key, previous) -> {
                if (!seenKeys.contains(key)) nextModules.add(previous.deepCopy());
            });
            if (nextModules.size() > MAX_MODULES) throw new IllegalArgumentException("合并后的模块数量超限");
            applyScaleRecommendations(nextModules, selectionAlreadyConfirmed, anyExplicitTrue && anyExplicitFalse);
            root.set("modules", nextModules);
        }

        // Merge excluded system/high-risk items
        if (command.get("excludedItems") instanceof List<?> rawExcluded) {
            ArrayNode exArr = objectMapper.createArrayNode();
            int limit = Math.min(rawExcluded.size(), 60);
            for (int i = 0; i < limit; i++) {
                if (rawExcluded.get(i) instanceof Map<?, ?> exMap) {
                    ObjectNode ex = objectMapper.createObjectNode();
                    ex.put("target", ProjectRetrofitRecordContract.requireCleanText("excludedItems.target", stringOrNull(exMap.get("target")), 200));
                    String title = ProjectRetrofitRecordContract.optionalCleanText("excludedItems.title", stringOrNull(exMap.get("title")), 160);
                    if (title != null) ex.put("title", title);
                    String category = ProjectRetrofitRecordContract.optionalCleanText("excludedItems.category", stringOrNull(exMap.get("category")), 64);
                    if (category != null) ex.put("category", category);
                    ex.put("reason", ProjectRetrofitRecordContract.requireCleanText("excludedItems.reason", stringOrNull(exMap.get("reason")), 400));
                    exArr.add(ex);
                }
            }
            root.set("excludedItems", exArr);
        }

        // Merge pending sensitive interface questions (preserving human answers if already resolved!)
        if (command.get("pendingRiskItems") instanceof List<?> rawRisks) {
            Map<String, JsonNode> existingRisks = new LinkedHashMap<>();
            for (JsonNode prev : ensureArray(root, "pendingRiskItems")) {
                String k = text(prev.get("itemKey"));
                if (!k.isEmpty()) existingRisks.put(k, prev);
            }
            ArrayNode riskArr = objectMapper.createArrayNode();
            for (Object rObj : rawRisks) {
                if (rObj instanceof Map<?, ?> rMap) {
                    String itemKey = ProjectRetrofitRecordContract.requireCleanText("pendingRiskItems.itemKey", stringOrNull(rMap.get("itemKey")), 160);
                    JsonNode prev = existingRisks.remove(itemKey);
                    ObjectNode rNode = objectMapper.createObjectNode();
                    rNode.put("itemKey", itemKey);
                    rNode.put("moduleKey", ProjectRetrofitRecordContract.optionalCleanText("moduleKey", stringOrNull(rMap.get("moduleKey")), 96));
                    rNode.put("title", ProjectRetrofitRecordContract.requireCleanText("pendingRiskItems.title", stringOrNull(rMap.get("title")), 160));
                    rNode.put("reason", ProjectRetrofitRecordContract.requireCleanText("pendingRiskItems.reason", stringOrNull(rMap.get("reason")), 500));
                    String prevResolution = prev == null ? "PENDING" : textOrDefault(prev.get("resolution"), "PENDING");
                    String reportedRes = stringOrNull(rMap.get("resolution"));
                    String finalRes = !"PENDING".equals(prevResolution) ? prevResolution
                            : (reportedRes != null && RISK_RESOLUTIONS.contains(reportedRes.toUpperCase(Locale.ROOT))
                                    ? reportedRes.toUpperCase(Locale.ROOT) : "PENDING");
                    rNode.put("resolution", finalRes);
                    if (prev != null && prev.hasNonNull("resolvedBy")) {
                        rNode.put("resolvedBy", prev.get("resolvedBy").asText());
                        rNode.put("resolvedAt", prev.path("resolvedAt").asText(""));
                    }
                    riskArr.add(rNode);
                }
            }
            existingRisks.values().forEach(riskArr::add);
            if (riskArr.size() > 20) throw new IllegalArgumentException("合并后的待确认操作超限");
            root.set("pendingRiskItems", riskArr);
        }

        // Optional explicit work queue items
        if (command.get("queueItems") instanceof List<?> rawQueue) {
            ArrayNode qArr = objectMapper.createArrayNode();
            int limit = Math.min(rawQueue.size(), 30);
            for (int i = 0; i < limit; i++) {
                if (rawQueue.get(i) instanceof Map<?, ?> qMap) {
                    ObjectNode qNode = objectMapper.createObjectNode();
                    qNode.put("title", ProjectRetrofitRecordContract.requireCleanText("queueItems.title", stringOrNull(qMap.get("title")), 160));
                    String st = stringOrNull(qMap.get("status"));
                    qNode.put("status", st == null ? "TODO" : st.toUpperCase(Locale.ROOT));
                    String meta = ProjectRetrofitRecordContract.optionalCleanText("queueItems.meta", stringOrNull(qMap.get("meta")), 80);
                    if (meta != null) qNode.put("meta", meta);
                    qArr.add(qNode);
                }
            }
            root.set("queueItems", qArr);
        }

        // Append work log entry if provided
        String logMessage = ProjectRetrofitRecordContract.optionalCleanText("logMessage", stringOrNull(command.get("logMessage")), 300);
        if (logMessage != null) {
            String eventId = ProjectRetrofitRecordContract.optionalCleanText("clientEventId", stringOrNull(command.get("clientEventId")), 128);
            appendWorkLog(root, eventId != null ? eventId : "ai-" + System.nanoTime(), now, logMessage);
        }

        if (STAGE_READY_TO_OPEN.equals(entity.getStage())
                && !Boolean.TRUE.equals(coverage(project, root).get("ready"))) {
            entity.setStage(STAGE_RETROFITTING);
            appendWorkLog(root, "coverage-" + entity.getRevision(), now, "业务覆盖检查未通过，请查看缺口并补齐后再申请开放");
        }
        // Sync completed pages to Page Workbench catalog when requested or ready to open;
        // on initial module scan also sync scanned-only pages (AI_SCAN, 0 actions) so un-onboarded pages show clearly
        if (Boolean.TRUE.equals(command.get("syncPagesToCatalog")) || STAGE_READY_TO_OPEN.equals(entity.getStage())) {
            syncModulePagesToCatalog(project, root, Map.of(), now, true);
        } else if (STAGE_SELECTING_MODULES.equals(entity.getStage()) && command.get("modules") instanceof List<?>) {
            syncModulePagesToCatalog(project, root, Map.of(), now, false);
        }

        entity.setToolKind(connMeta.toolKind());
        entity.setToolLabel(connMeta.toolLabel());
        entity.setConnectionId(actor.connectionId());
        entity.setLastHeartbeatAt(now);
        entity.setUpdatedBy(username);
        entity.setUpdatedAt(now);
        entity.setRevision((entity.getRevision() == null ? 0 : entity.getRevision()) + 1);
        entity.setCheckpointJson(root.toString());

        try {
            if (isNew) {
                checkpointMapper.insert(entity);
            } else {
                checkpointMapper.updateById(entity);
            }
        } catch (DataAccessException dbErr) {
            throw translateDbError(dbErr);
        }
        return buildView(project, entity, now);
    }

    public Map<String, Object> awaitDecisionFromMcp(ConnectionIdentity actor, String projectCode, int waitSeconds) {
        requireMcpPermission(actor, projectCode, false);
        ProjectMeta project = requireProject(projectCode);
        int boundedWait = Math.max(0, Math.min(waitSeconds, 25));
        long deadlineNanos = System.nanoTime() + Duration.ofSeconds(boundedWait).toNanos();

        while (true) {
            LocalDateTime now = LocalDateTime.now();
            ProjectOnboardingCheckpointEntity entity = touchHeartbeatFromMcp(project.projectId(), actor, now);
            if (entity == null) {
                return buildView(project, null, now);
            }
            ObjectNode root = parseRoot(entity.getCheckpointJson());
            boolean decided = isDecisionReady(entity.getStage(), root);
            if (decided || System.nanoTime() >= deadlineNanos) {
                Map<String, Object> view = buildView(project, entity, now);
                view.put("decisionReady", decided);
                return view;
            }
            try {
                Thread.sleep(500L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                Map<String, Object> view = buildView(project, entity, LocalDateTime.now());
                view.put("decisionReady", false);
                return view;
            }
        }
    }

    // =========================================================================
    // INTERNAL HELPERS & PROJECTION
    // =========================================================================

    private synchronized ProjectOnboardingCheckpointEntity touchHeartbeatFromMcp(long projectId,
                                                                                 ConnectionIdentity actor,
                                                                                 LocalDateTime now) {
        ProjectOnboardingCheckpointEntity entity = findByProjectIdSafe(projectId);
        if (entity == null) return null;
        entity.setLastHeartbeatAt(now);
        if (actor.connectionId() != null) {
            entity.setConnectionId(actor.connectionId());
        }
        try {
            checkpointMapper.updateById(entity);
        } catch (DataAccessException ignored) {
        }
        return entity;
    }

    private boolean isDecisionReady(String stage, ObjectNode root) {
        if (STAGE_SELECTING_MODULES.equals(stage)) {
            return root.path("selectionConfirmed").asBoolean(false);
        }
        if (STAGE_AWAITING_RISK_CONFIRM.equals(stage)) {
            ArrayNode risks = ensureArray(root, "pendingRiskItems");
            for (JsonNode r : risks) {
                if ("PENDING".equals(textOrDefault(r.get("resolution"), "PENDING"))) {
                    return false;
                }
            }
            return true;
        }
        return true;
    }

    private ObjectNode normalizeModuleNode(Map<?, ?> modMap,
                                           Map<String, JsonNode> previousByKey,
                                           boolean selectionAlreadyConfirmed) {
        String moduleKey = ProjectRetrofitRecordContract.requireCleanText("modules.moduleKey", stringOrNull(modMap.get("moduleKey")), 96);
        String moduleName = ProjectRetrofitRecordContract.requireCleanText("modules.moduleName", stringOrNull(modMap.get("moduleName")), 120);
        String description = ProjectRetrofitRecordContract.optionalCleanText("modules.description", stringOrNull(modMap.get("description")), 300);

        JsonNode prev = previousByKey.get(moduleKey);
        boolean wasOpened = prev != null && "OPENED".equals(text(prev.get("status")));
        boolean selected;
        if (wasOpened) {
            selected = true;
        } else if (selectionAlreadyConfirmed) {
            selected = prev != null && prev.path("selected").asBoolean(false);
        } else if (modMap.get("selected") instanceof Boolean explicitSel) {
            selected = explicitSel;
        } else if (prev != null && prev.has("selected")) {
            selected = prev.get("selected").asBoolean(true);
        } else {
            selected = true;
        }

        String status = stringOrNull(modMap.get("status"));
        if ("OPENED".equalsIgnoreCase(status) && !wasOpened)
            throw new IllegalArgumentException("模块须由工作台确认开放");
        String normalizedStatus = wasOpened
                ? "OPENED"
                : (status == null
                        ? (prev != null ? textOrDefault(prev.get("status"), "DISCOVERED") : "DISCOVERED")
                        : status.toUpperCase(Locale.ROOT));

        ObjectNode modNode = objectMapper.createObjectNode();
        modNode.put("moduleKey", moduleKey);
        modNode.put("moduleName", moduleName);
        if (description != null) modNode.put("description", description);
        else if (prev != null && !modMap.containsKey("description") && prev.has("description"))
            modNode.set("description", prev.path("description").deepCopy());
        modNode.put("selected", selected);
        modNode.put("status", normalizedStatus);
        if (modMap.get("recommended") instanceof Boolean explicitRec) {
            modNode.put("recommended", explicitRec);
        } else if (prev != null && prev.has("recommended")) {
            modNode.put("recommended", prev.get("recommended").asBoolean(false));
        }

        // Pages inside module
        ArrayNode pagesArr = objectMapper.createArrayNode();
        if (modMap.get("pages") instanceof List<?> rawPages) {
            for (Object pObj : rawPages) {
                if (pObj instanceof Map<?, ?> pMap) {
                    ObjectNode pNode = objectMapper.createObjectNode();
                    String pageKey = ProjectRetrofitRecordContract.requireCleanText("pages.pageKey", stringOrNull(pMap.get("pageKey")), 160);
                    String title = ProjectRetrofitRecordContract.requireCleanText("pages.title", stringOrNull(pMap.get("title")), 160);
                    pNode.put("pageKey", pageKey);
                    pNode.put("title", title);
                    String route = ProjectRetrofitRecordContract.optionalCleanText("pages.routePattern", stringOrNull(pMap.get("routePattern")), 260);
                    if (route != null) pNode.put("routePattern", route);
                    String comp = ProjectRetrofitRecordContract.optionalCleanText("pages.componentPath", stringOrNull(pMap.get("componentPath")), 260);
                    if (comp != null) pNode.put("componentPath", comp);
                    String actionsSummary = ProjectRetrofitRecordContract.optionalCleanText("pages.actionsSummary", stringOrNull(pMap.get("actionsSummary")), 240);
                    if (actionsSummary != null) pNode.put("actionsSummary", actionsSummary);
                    pNode.put("writeOperation", Boolean.TRUE.equals(pMap.get("writeOperation")));
                    String pSt = stringOrNull(pMap.get("status"));
                    pNode.put("status", pSt == null ? "IDLE" : pSt.toUpperCase(Locale.ROOT));

                    if (pMap.get("actions") instanceof List<?> rawActions) {
                        ArrayNode actArr = objectMapper.createArrayNode();
                        for (Object aObj : rawActions) {
                            if (aObj instanceof Map<?, ?> aMap) {
                                ObjectNode aNode = objectMapper.createObjectNode();
                                aNode.put("actionKey", ProjectRetrofitRecordContract.requireCleanText("actions.actionKey", stringOrNull(aMap.get("actionKey")), 120));
                                aNode.put("title", ProjectRetrofitRecordContract.requireCleanText("actions.title", stringOrNull(aMap.get("title")), 160));
                                String alias = ProjectRetrofitRecordContract.optionalCleanText(
                                        "actions.targetAlias", stringOrNull(aMap.get("targetAlias")), 80);
                                if (alias != null) aNode.put("targetAlias", alias);
                                String aRisk = stringOrNull(aMap.get("riskLevel"));
                                aNode.put("riskLevel", aRisk == null ? "READ" : aRisk.toUpperCase(Locale.ROOT));
                                aNode.put("confirmRequired", Boolean.TRUE.equals(aMap.get("confirmRequired")) || "WRITE".equalsIgnoreCase(aRisk) || "HIGH".equalsIgnoreCase(aRisk));
                                String pol = stringOrNull(aMap.get("submitPolicy"));
                                if (pol != null && PAGE_SUBMIT_POLICIES.contains(pol.toUpperCase(Locale.ROOT))) {
                                    aNode.put("submitPolicy", pol.toUpperCase(Locale.ROOT));
                                }
                                actArr.add(aNode);
                            }
                        }
                        pNode.set("actions", actArr);
                    }
                    pagesArr.add(pNode);
                }
            }
        }
        modNode.set("pages", prev != null && !modMap.containsKey("pages") ? prev.path("pages").deepCopy() : pagesArr);

        // Backend capabilities inside module
        ArrayNode capsArr = objectMapper.createArrayNode();
        if (modMap.get("capabilities") instanceof List<?> rawCaps) {
            for (Object cObj : rawCaps) {
                if (cObj instanceof Map<?, ?> cMap) {
                    ObjectNode cNode = objectMapper.createObjectNode();
                    cNode.put("name", ProjectRetrofitRecordContract.requireCleanText("capabilities.name", stringOrNull(cMap.get("name")), 128));
                    cNode.put("title", ProjectRetrofitRecordContract.requireCleanText("capabilities.title", stringOrNull(cMap.get("title")), 160));
                    String se = stringOrNull(cMap.get("sideEffect"));
                    cNode.put("sideEffect", se == null ? "READ" : se.toUpperCase(Locale.ROOT));
                    String cSt = stringOrNull(cMap.get("status"));
                    cNode.put("status", cSt == null ? "IDLE" : cSt.toUpperCase(Locale.ROOT));
                    capsArr.add(cNode);
                }
            }
        }
        modNode.set("capabilities", prev != null && !modMap.containsKey("capabilities")
                ? prev.path("capabilities").deepCopy() : capsArr);
        modNode.set("operations", ProjectOperationCoverage.merge(objectMapper,
                prev == null ? null : prev.get("operations"), modMap.get("operations")));
        return modNode;
    }

    private void syncModulePagesToCatalog(ProjectMeta project,
                                          ObjectNode root,
                                          Map<String, String> policyOverrides,
                                          LocalDateTime now,
                                          boolean includeOnboardedSelected) {
        if (pageCatalogPort == null) {
            return;
        }
        List<PageSyncSpec> specs = new ArrayList<>();
        ArrayNode modules = ensureArray(root, "modules");
        for (JsonNode mNode : modules) {
            boolean selected = mNode.path("selected").asBoolean(false);
            String modStatus = text(mNode.get("status")).toUpperCase(Locale.ROOT);
            boolean moduleOnboarded = "OPENED".equals(modStatus)
                    || (selected && (includeOnboardedSelected || "DONE".equals(modStatus)));
            String moduleKey = text(mNode.get("moduleKey"));
            String moduleName = text(mNode.get("moduleName"));
            for (JsonNode pNode : mNode.path("pages")) {
                String pageKey = text(pNode.get("pageKey"));
                String title = text(pNode.get("title"));
                if (pageKey.isEmpty() || title.isEmpty()) continue;
                boolean onboarded = moduleOnboarded || "OPENED".equalsIgnoreCase(text(pNode.get("status")));

                List<ActionSyncSpec> actionSpecs = new ArrayList<>();
                if (onboarded) {
                    for (ActionSeed seed : extractPageActions(pNode)) {
                        String overridePolicy = policyOverrides.get(pageKey + "#" + seed.actionKey());
                        String effectivePolicy = overridePolicy != null ? overridePolicy : seed.submitPolicy();
                        boolean confirmRequired = effectivePolicy != null
                                ? !"AUTO".equalsIgnoreCase(effectivePolicy)
                                : seed.confirmRequired();
                        actionSpecs.add(new ActionSyncSpec(
                                seed.actionKey(),
                                seed.title(),
                                seed.riskLevel(),
                                confirmRequired,
                                effectivePolicy));
                    }
                }
                specs.add(new PageSyncSpec(
                        moduleKey,
                        moduleName,
                        pageKey,
                        title,
                        pNode.hasNonNull("routePattern") ? pNode.get("routePattern").asText() : null,
                        pNode.hasNonNull("componentPath") ? pNode.get("componentPath").asText() : null,
                        actionSpecs,
                        onboarded));
            }
        }
        if (!specs.isEmpty()) {
            pageCatalogPort.syncSelectedModulePages(
                    project.projectId(),
                    project.projectCode(),
                    project.businessPageUrl(),
                    specs,
                    now);
        }
    }

    private void applyScaleRecommendations(ArrayNode modules,
                                           boolean selectionAlreadyConfirmed,
                                           boolean callerExplicitSubset) {
        if (modules == null || modules.isEmpty()) {
            return;
        }
        int totalModules = modules.size();
        int totalPages = 0;
        int totalCaps = 0;
        for (JsonNode mod : modules) {
            totalPages += mod.path("pages").size();
            totalCaps += mod.path("capabilities").size();
        }
        boolean large = isLargeProject(totalModules, totalPages, totalCaps);
        Set<String> recommendedKeys = large
                ? computeRecommendedPilotKeys(modules, callerExplicitSubset)
                : collectAllModuleKeys(modules);

        for (JsonNode node : modules) {
            if (!(node instanceof ObjectNode mod)) continue;
            String key = text(mod.get("moduleKey"));
            boolean rec = recommendedKeys.contains(key);
            mod.put("recommended", rec);
            if (!selectionAlreadyConfirmed && large && !callerExplicitSubset && !"OPENED".equals(text(mod.get("status")))) {
                mod.put("selected", rec);
            }
        }
    }

    private static boolean isLargeProject(int totalModules, int totalPages, int totalCapabilities) {
        return totalModules > SMALL_PROJECT_MAX_MODULES
                || totalPages > SMALL_PROJECT_MAX_PAGES
                || totalCapabilities > SMALL_PROJECT_MAX_CAPABILITIES;
    }

    private static Set<String> collectAllModuleKeys(ArrayNode modules) {
        Set<String> keys = new LinkedHashSet<>();
        for (JsonNode mod : modules) {
            String k = text(mod.get("moduleKey"));
            if (!k.isEmpty()) keys.add(k);
        }
        return keys;
    }

    private Set<String> computeRecommendedPilotKeys(ArrayNode modules, boolean honorExplicitSelection) {
        Set<String> picked = new LinkedHashSet<>();
        if (honorExplicitSelection) {
            for (JsonNode mod : modules) {
                if (mod.path("selected").asBoolean(false)) {
                    String k = text(mod.get("moduleKey"));
                    if (!k.isEmpty()) picked.add(k);
                }
            }
            if (!picked.isEmpty()) return picked;
        }
        for (JsonNode mod : modules) {
            if (mod.path("recommended").asBoolean(false)) {
                String k = text(mod.get("moduleKey"));
                if (!k.isEmpty()) picked.add(k);
            }
        }
        if (!picked.isEmpty()) return picked;

        // Deterministically pick 2–3 core modules prioritizing non-empty read-friendly modules within pilot budget
        List<ObjectNode> ranked = new ArrayList<>();
        for (JsonNode mod : modules) {
            if (mod instanceof ObjectNode obj) ranked.add(obj);
        }
        ranked.sort((a, b) -> {
            int scoreA = pilotScore(a);
            int scoreB = pilotScore(b);
            return Integer.compare(scoreB, scoreA);
        });
        int usedPages = 0;
        int usedCaps = 0;
        for (ObjectNode mod : ranked) {
            if (picked.size() >= LARGE_PROJECT_PILOT_TARGET_MODULES) break;
            int p = mod.path("pages").size();
            int c = mod.path("capabilities").size();
            if (!picked.isEmpty()
                    && (usedPages + p > LARGE_PROJECT_PILOT_MAX_PAGES || usedCaps + c > LARGE_PROJECT_PILOT_MAX_CAPABILITIES)) {
                continue;
            }
            String k = text(mod.get("moduleKey"));
            if (!k.isEmpty()) {
                picked.add(k);
                usedPages += p;
                usedCaps += c;
            }
        }
        if (picked.isEmpty() && !ranked.isEmpty()) {
            String firstKey = text(ranked.get(0).get("moduleKey"));
            if (!firstKey.isEmpty()) picked.add(firstKey);
        }
        return picked;
    }

    private static int pilotScore(ObjectNode mod) {
        int pages = mod.path("pages").size();
        int caps = mod.path("capabilities").size();
        int readCaps = 0;
        int writeCaps = 0;
        for (JsonNode cap : mod.path("capabilities")) {
            String se = text(cap.get("sideEffect"));
            if ("WRITE".equalsIgnoreCase(se) || "IRREVERSIBLE".equalsIgnoreCase(se)) {
                writeCaps++;
            } else {
                readCaps++;
            }
        }
        int score = 0;
        if (pages > 0 && caps > 0) score += 30;
        else if (pages > 0 || caps > 0) score += 10;
        score += Math.min(readCaps, 6) * 4;
        score -= Math.min(writeCaps, 6);
        if (pages > LARGE_PROJECT_PILOT_MAX_PAGES || caps > LARGE_PROJECT_PILOT_MAX_CAPABILITIES) score -= 25;
        return score;
    }

    private record ActionSeed(String actionKey, String title, String riskLevel, boolean confirmRequired, String submitPolicy) {
    }

    private List<ActionSeed> extractPageActions(JsonNode pNode) {
        List<ActionSeed> seeds = new ArrayList<>();
        JsonNode actionsNode = pNode.get("actions");
        if (actionsNode != null && actionsNode.isArray() && !actionsNode.isEmpty()) {
            for (JsonNode a : actionsNode) {
                String ak = text(a.get("actionKey"));
                if (ak.isEmpty()) continue;
                String risk = textOrDefault(a.get("riskLevel"), "READ");
                boolean isWrite = "WRITE".equalsIgnoreCase(risk) || "HIGH".equalsIgnoreCase(risk) || "submitForm".equals(ak);
                String pol = a.hasNonNull("submitPolicy") ? a.get("submitPolicy").asText() : (isWrite ? "PAGE_CONFIRM" : null);
                seeds.add(new ActionSeed(ak, textOrDefault(a.get("title"), ak), isWrite ? "WRITE" : "READ",
                        isWrite || a.path("confirmRequired").asBoolean(false), pol));
            }
            return seeds;
        }
        // Fallback standard archetype actions when only writeOperation boolean was reported
        if (pNode.path("writeOperation").asBoolean(false)) {
            seeds.add(new ActionSeed("readForm", "读取表单字段与当前值", "READ", false, null));
            seeds.add(new ActionSeed("fillDraft", "填入表单草稿（不自动提交）", "READ", false, null));
            seeds.add(new ActionSeed("submitForm", pNode.path("title").asText("表单") + " · 提交", "WRITE", true, "PAGE_CONFIRM"));
        } else {
            seeds.add(new ActionSeed("setFilters", "设置筛选条件", "READ", false, null));
            seeds.add(new ActionSeed("search", "执行列表查询", "READ", false, null));
            seeds.add(new ActionSeed("readTable", "读取当前表格数据", "READ", false, null));
        }
        return seeds;
    }

    private Map<String, Object> ensureEmployeeMcpEnabled(ProjectMeta project, ObjectNode root, Boolean writeApprovalRequired) {
        if (employeeAccessService == null || publicationService == null || publicationRepository == null) {
            return Map.of();
        }
        Optional<McpEmployeeAccess> access = employeeAccessService.findByProjectCode(project.projectCode());
        McpPublication publication;
        if (access.isPresent()) {
            if (!access.get().enabled() || !Objects.equals(access.get().projectId(), project.projectId()))
                throw new IllegalStateException("请先核实本项目员工服务的绑定和启用状态");
            publication = publicationRepository.findById(access.get().publicationId())
                    .orElseThrow(() -> new IllegalStateException("员工发布不存在，请核实绑定"));
        } else {
            String name = project.projectCode() + "-employee";
            publication = publicationRepository.findPage(name, null, 50, 0).items().stream()
                    .filter(p -> name.equalsIgnoreCase(p.name())).findFirst()
                    .orElseGet(() -> publicationService.create(name, project.projectName() + " 员工 AI 工具服务"));
            if (publication.currentRevisionId() != null)
                throw new IllegalStateException("同名服务已有发布，请先在员工服务中确认项目绑定");
        }
        if (publication.state() == McpPublicationStatus.SUSPENDED || publication.state().terminal())
            throw new IllegalStateException("员工发布已暂停或归档，请先核实发布状态");
        // Only attach scoped, accepted methods. Never publish unrelated changes or enable disabled items.
        var methods = loadProjectAcceptedBusinessMethods(project.projectId(), root);
        Set<String> required = new LinkedHashSet<>();
        for (JsonNode module : root.path("modules")) {
            if (!module.path("selected").asBoolean()) continue;
            for (JsonNode cap : module.path("capabilities")) required.add(cap.path("name").asText());
        }
        Set<String> refs = new LinkedHashSet<>();
        for (var method : methods) {
            String ref = firstNonBlank(method.get("qualifiedName"));
            if ("ACCEPTED".equals(method.get("state")) && ref != null && required.remove(method.get("name")))
                refs.add(ref);
        }
        if (!required.isEmpty() || refs.isEmpty()) throw new IllegalStateException("项目方法状态已变化，请重新核对覆盖率");
        var current = published(project);
        for (var tool : current) {
            if (tool.sourceKind() == McpPublicationItemKind.CAPABILITY) refs.remove(tool.sourceRef());
        }
        if (!refs.isEmpty()) {
            if (!publicationService.matchesPublishedRevision(publication))
                throw new IllegalStateException("员工发布有其他待核对的改动，请先单独处理");
            for (McpPublicationItem item : publicationRepository.findItems(publication.id())) {
                if (!item.enabled() && item.sourceKind() == McpPublicationItemKind.CAPABILITY && refs.contains(item.sourceRef()))
                    throw new IllegalStateException("所选方法已在员工发布中停用，请先核对");
            }
            for (String ref : refs)
                publicationService.addItem(publication.id(), McpPublicationItemKind.CAPABILITY, ref, null, null, null);
            publicationService.publish(publication.id(), false);
        }
        McpEmployeeAccess saved = employeeAccessService.bindProjectPublication(
                publication.id(), project.projectId(), project.projectCode(), project.projectName(), true,
                writeApprovalRequired != null ? writeApprovalRequired : Boolean.TRUE);
        var checked = coverage(project, root);
        if (!Boolean.TRUE.equals(checked.get("ready")) || !Objects.equals(checked.get("published"), checked.get("required")))
            throw new IllegalStateException("员工版尚未包含全部当前契约，请核对发布版本");
        return Map.of("publicationId", publication.id(), "publicationName", publication.name(),
                "employeeAccessEnabled", saved.enabled(), "writeApprovalRequired", saved.writeApprovalRequired());
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> loadProjectAcceptedBusinessMethods(long projectId, ObjectNode root) {
        if (root == null) return List.of();
        List<String> names = new ArrayList<>();
        for (JsonNode mod : ensureArray(root, "modules")) {
            if (!mod.path("selected").asBoolean(false)) continue;
            for (JsonNode cap : mod.path("capabilities")) {
                String name = text(cap.get("name"));
                if (!name.isEmpty()) names.add(name);
            }
        }
        List<String> distinct = names.stream().distinct().toList();
        List<Map<String, Object>> result = new ArrayList<>();
        try {
            for (int i = 0; i < distinct.size(); i += 50) {
                List<String> batch = distinct.subList(i, Math.min(i + 50, distinct.size()));
                var response = capabilityClient.getBusinessMethodStates(projectId, batch);
                if (response == null || !(response.get("items") instanceof List<?> rows)) return List.of();
                for (Object item : rows) {
                    if (item instanceof Map<?, ?> row && batch.contains(row.get("name")))
                        result.add((Map<String, Object>) row);
                }
            }
            return result;
        } catch (RuntimeException unavailable) {
            return List.of();
        }
    }

    private List<McpToolProjection> published(ProjectMeta project) {
        if (employeeAccessService == null || publicationRepository == null) return List.of();
        try {
            return employeeAccessService.findByProjectCode(project.projectCode())
                    .filter(access -> access.enabled() && Objects.equals(access.projectId(), project.projectId()))
                    .flatMap(access -> publicationRepository.findById(access.publicationId()))
                    .filter(pub -> pub.state() == McpPublicationStatus.PUBLISHED && pub.currentRevisionId() != null)
                    .flatMap(pub -> publicationRepository.findRevision(pub.id(), pub.currentRevisionId()))
                    .map(rev -> rev.tools()).orElse(List.of());
        } catch (RuntimeException unavailable) {
            return List.of();
        }
    }

    private Map<String,Object> coverage(ProjectMeta project, ObjectNode root) {
        boolean hasInventory = false;
        for (JsonNode module : root.path("modules")) {
            if (module.path("selected").asBoolean() && !module.path("operations").isEmpty()) hasInventory = true;
        }
        return ProjectOperationCoverage.inspect(objectMapper, root.path("modules"),
                hasInventory ? loadProjectAcceptedBusinessMethods(project.projectId(), root) : List.of(),
                ref -> contractResolver.resolve(McpPublicationItemKind.CAPABILITY, ref),
                hasInventory ? published(project) : List.of());
    }

    private Map<String, Object> buildView(ProjectMeta project,
                                          ProjectOnboardingCheckpointEntity entity,
                                          LocalDateTime now) {
        String stage = entity == null ? STAGE_NOT_STARTED : entity.getStage();
        if (STAGE_NOT_STARTED.equals(stage) && project.instanceOnline()) {
            // If SDK is already online even before a checkpoint row was written, reflect base connectivity accurately
            stage = STAGE_CONNECTING;
        }
        ObjectNode root = entity == null ? objectMapper.createObjectNode() : parseRoot(entity.getCheckpointJson());

        boolean workingStage = Set.of(STAGE_CONNECTING, STAGE_SELECTING_MODULES, STAGE_RETROFITTING, STAGE_AWAITING_RISK_CONFIRM).contains(stage);
        LocalDateTime lastHb = entity == null ? null : entity.getLastHeartbeatAt();
        boolean disconnected = entity != null
                && workingStage
                && (lastHb == null || Duration.between(lastHb, now).compareTo(DISCONNECT_TIMEOUT) >= 0);

        List<Map<String, Object>> modules = toMapList(root.get("modules"));
        List<Map<String, Object>> excludedItems = toMapList(root.get("excludedItems"));
        List<Map<String, Object>> pendingRiskItems = toMapList(root.get("pendingRiskItems"));
        List<Map<String, Object>> workLogs = toMapList(root.get("workLogs"));
        List<Map<String, Object>> queueItems = buildEffectiveQueue(stage, disconnected, modules, pendingRiskItems, toMapList(root.get("queueItems")));
        List<Map<String, Object>> writeOperations = buildWriteOperationsSummary(modules, toMapList(root.get("writePolicies")));

        int progressPercent = computeProgressPercent(stage, modules);
        Map<String, Object> scopeGuidance = buildScopeGuidance(root, modules);
        String resumePrompt = buildResumePrompt(project.projectCode(), stage, modules);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("project", project.toMap());
        out.put("hasCheckpoint", entity != null);
        out.put("stage", stage);
        out.put("revision", entity == null ? 0 : entity.getRevision());
        out.put("toolKind", entity == null ? null : entity.getToolKind());
        out.put("toolLabel", entity == null ? null : entity.getToolLabel());
        out.put("lastHeartbeatAt", formatTime(lastHb));
        out.put("disconnected", disconnected);
        out.put("disconnectTimeoutMinutes", DISCONNECT_TIMEOUT.toMinutes());
        out.put("progressPercent", progressPercent);
        out.put("selectionConfirmed", root.path("selectionConfirmed").asBoolean(false));
        out.put("scopeGuidance", scopeGuidance);
        out.put("coverage", coverage(project, root));
        out.put("repoContext", root.has("repoContext") ? objectMapper.convertValue(root.get("repoContext"), Map.class) : Map.of());
        out.put("modules", modules);
        out.put("excludedItems", excludedItems);
        out.put("pendingRiskItems", pendingRiskItems);
        out.put("queueItems", queueItems);
        out.put("recentLogs", workLogs.size() <= 4 ? workLogs : workLogs.subList(0, 4));
        out.put("workLogs", workLogs);
        out.put("writeOperations", writeOperations);
        out.put("resumePrompt", resumePrompt + " 所选模块同步接入所有适用页面动作，核对页面检索和效果审核，按原页面和接口逐项盘点 operations，保留筛选、分页和排序参数。检查 coverage.items，补齐缺口或逐项写明排除原因。");
        out.put("startPrompt", buildStartPrompt(project.projectCode()));
        out.put("openedBy", entity == null ? null : entity.getOpenedBy());
        out.put("openedAt", entity == null ? null : formatTime(entity.getOpenedAt()));
        if (root.has("employeeMcp")) {
            out.put("employeeMcp", objectMapper.convertValue(root.get("employeeMcp"), Map.class));
        }
        return out;
    }

    private List<Map<String, Object>> buildEffectiveQueue(String stage,
                                                          boolean disconnected,
                                                          List<Map<String, Object>> modules,
                                                          List<Map<String, Object>> risks,
                                                          List<Map<String, Object>> explicitQueue) {
        if (!explicitQueue.isEmpty() && STAGE_CONNECTING.equals(stage)) {
            return explicitQueue;
        }
        List<Map<String, Object>> queue = new ArrayList<>();
        if (STAGE_NOT_STARTED.equals(stage)) {
            queue.add(queueRow("TODO", "配置后端 SDK 与登录态", "待执行"));
            queue.add(queueRow("TODO", "挂载前端页面操作桥", "待执行"));
            queue.add(queueRow("TODO", "扫描系统业务模块", "待执行"));
            queue.add(queueRow("TODO", "按模块接入页面与接口", "待执行"));
            return queue;
        }
        if (STAGE_CONNECTING.equals(stage)) {
            queue.add(queueRow(disconnected ? "WARN" : "DOING", "连接后端 SDK 与分析工程代码", disconnected ? "已暂停" : "进行中"));
            queue.add(queueRow("TODO", "验证本地服务心跳", "剩余"));
            queue.add(queueRow("TODO", "扫描并汇报业务模块", "剩余"));
            return queue;
        }
        queue.add(queueRow("DONE", "基础服务连接与模块扫描", "已完成"));
        if (STAGE_SELECTING_MODULES.equals(stage)) {
            queue.add(queueRow(disconnected ? "WARN" : "WAIT", "确认要接入的业务模块", disconnected ? "离线可先选" : "双端可选"));
            queue.add(queueRow("TODO", "按所选模块接入页面与接口", "剩余"));
            return queue;
        }
        Set<String> pendingRiskModules = new LinkedHashSet<>();
        for (Map<String, Object> r : risks) {
            if ("PENDING".equals(String.valueOf(r.getOrDefault("resolution", "PENDING")))) {
                Object mk = r.get("moduleKey");
                if (mk != null) pendingRiskModules.add(String.valueOf(mk));
            }
        }
        for (Map<String, Object> mod : modules) {
            if (!Boolean.TRUE.equals(mod.get("selected"))) continue;
            String mk = String.valueOf(mod.getOrDefault("moduleKey", ""));
            String mn = String.valueOf(mod.getOrDefault("moduleName", mk));
            String mst = String.valueOf(mod.getOrDefault("status", "QUEUED"));
            int pCount = mod.get("pages") instanceof List<?> l ? l.size() : 0;
            int cCount = mod.get("capabilities") instanceof List<?> l ? l.size() : 0;
            if ("DONE".equals(mst) || "OPENED".equals(mst) || STAGE_READY_TO_OPEN.equals(stage) || STAGE_OPENED.equals(stage)) {
                queue.add(queueRow("DONE", mn, STAGE_OPENED.equals(stage) ? "已开放" : pCount + "页 · " + cCount + "接口"));
            } else if (pendingRiskModules.contains(mk)) {
                queue.add(queueRow("WARN", mn + "（含敏感接口待确认）", "待确认"));
            } else if ("IN_PROGRESS".equals(mst) || "RUNNING".equals(mst)) {
                queue.add(queueRow(disconnected ? "WARN" : "DOING", mn, disconnected ? "断点已保存" : "接入中"));
            } else {
                queue.add(queueRow("TODO", mn, "剩余"));
            }
        }
        return queue;
    }

    private static Map<String, Object> queueRow(String status, String title, String meta) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("status", status);
        row.put("title", title);
        row.put("meta", meta);
        return row;
    }

    private List<Map<String, Object>> buildWriteOperationsSummary(List<Map<String, Object>> modules,
                                                                  List<Map<String, Object>> savedPolicies) {
        Map<String, String> policyByTarget = new LinkedHashMap<>();
        for (Map<String, Object> p : savedPolicies) {
            Object k = p.get("targetKey");
            Object v = p.get("policy");
            if (k != null && v != null) policyByTarget.put(String.valueOf(k), String.valueOf(v));
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> mod : modules) {
            if (!Boolean.TRUE.equals(mod.get("selected"))) continue;
            String modKey = String.valueOf(mod.getOrDefault("moduleKey", ""));
            String modName = String.valueOf(mod.getOrDefault("moduleName", modKey));
            if (mod.get("pages") instanceof List<?> pages) {
                for (Object po : pages) {
                    if (!(po instanceof Map<?, ?> pm)) continue;
                    String pk = String.valueOf(pm.get("pageKey"));
                    String pt = String.valueOf(pm.get("title"));
                    boolean addedExplicit = false;
                    if (pm.get("actions") instanceof List<?> actions && !actions.isEmpty()) {
                        for (Object ao : actions) {
                            if (!(ao instanceof Map<?, ?> am)) continue;
                            Object riskObj = am.get("riskLevel");
                            String risk = riskObj == null ? "READ" : String.valueOf(riskObj);
                            boolean writeLike = "WRITE".equalsIgnoreCase(risk)
                                    || "HIGH".equalsIgnoreCase(risk)
                                    || Boolean.TRUE.equals(am.get("confirmRequired"));
                            if (!writeLike) continue;
                            String ak = String.valueOf(am.get("actionKey"));
                            Object titleObj = am.get("title");
                            String at = titleObj == null ? ak : String.valueOf(titleObj);
                            String defaultPolicy = am.get("submitPolicy") != null
                                    ? String.valueOf(am.get("submitPolicy")) : "PAGE_CONFIRM";
                            String targetKey = pk + "#" + ak;
                            Map<String, Object> row = new LinkedHashMap<>();
                            row.put("targetKey", targetKey);
                            row.put("targetKind", "PAGE_ACTION");
                            row.put("moduleKey", modKey);
                            row.put("moduleName", modName);
                            row.put("pageKey", pk);
                            row.put("actionKey", ak);
                            row.put("title", pt + " · " + at);
                            row.put("policy", policyByTarget.getOrDefault(targetKey, defaultPolicy));
                            items.add(row);
                            addedExplicit = true;
                        }
                    }
                    if (!addedExplicit && Boolean.TRUE.equals(pm.get("writeOperation"))) {
                        String targetKey = pk + "#submitForm";
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("targetKey", targetKey);
                        row.put("targetKind", "PAGE_ACTION");
                        row.put("moduleKey", modKey);
                        row.put("moduleName", modName);
                        row.put("pageKey", pk);
                        row.put("actionKey", "submitForm");
                        row.put("title", pt + " · 提交");
                        row.put("policy", policyByTarget.getOrDefault(targetKey, "PAGE_CONFIRM"));
                        items.add(row);
                    }
                }
            }
            if (mod.get("capabilities") instanceof List<?> caps) {
                for (Object co : caps) {
                    if (!(co instanceof Map<?, ?> cm)) continue;
                    String se = String.valueOf(cm.get("sideEffect"));
                    if ("WRITE".equalsIgnoreCase(se) || "IRREVERSIBLE".equalsIgnoreCase(se)) {
                        String cn = String.valueOf(cm.get("name"));
                        String ct = String.valueOf(cm.get("title"));
                        String targetKey = "cap:" + cn;
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("targetKey", targetKey);
                        row.put("targetKind", "CAPABILITY");
                        row.put("moduleKey", modKey);
                        row.put("moduleName", modName);
                        row.put("sideEffect", se.toUpperCase(Locale.ROOT));
                        row.put("title", ct);
                        row.put("policy", policyByTarget.getOrDefault(targetKey, "WRITE_APPROVAL"));
                        items.add(row);
                    }
                }
            }
        }
        return items;
    }

    private static int computeProgressPercent(String stage, List<Map<String, Object>> modules) {
        return switch (stage) {
            case STAGE_NOT_STARTED -> 0;
            case STAGE_CONNECTING -> 25;
            case STAGE_SELECTING_MODULES -> 40;
            case STAGE_RETROFITTING, STAGE_AWAITING_RISK_CONFIRM -> {
                long total = modules.stream().filter(m -> Boolean.TRUE.equals(m.get("selected"))).count();
                if (total == 0) yield 50;
                long done = modules.stream()
                        .filter(m -> Boolean.TRUE.equals(m.get("selected")))
                        .filter(m -> Set.of("DONE", "OPENED").contains(String.valueOf(m.get("status"))))
                        .count();
                yield (int) Math.min(92, 45 + Math.round((done * 45.0) / total));
            }
            case STAGE_READY_TO_OPEN, STAGE_OPENED -> 100;
            default -> 0;
        };
    }

    private Map<String, Object> buildScopeGuidance(ObjectNode root, List<Map<String, Object>> modules) {
        int totalModules = modules.size();
        int totalPages = 0;
        int totalCaps = 0;
        int selectedModules = 0;
        int openedModules = 0;
        int queuedModules = 0;
        int remainingModules = 0;
        int remainingPages = 0;
        int remainingCaps = 0;
        List<String> recommendedKeys = new ArrayList<>();

        for (Map<String, Object> mod : modules) {
            int pCount = mod.get("pages") instanceof List<?> l ? l.size() : 0;
            int cCount = mod.get("capabilities") instanceof List<?> l ? l.size() : 0;
            totalPages += pCount;
            totalCaps += cCount;
            boolean sel = Boolean.TRUE.equals(mod.get("selected"));
            String st = String.valueOf(mod.getOrDefault("status", "DISCOVERED"));
            if (Boolean.TRUE.equals(mod.get("recommended"))) {
                Object mk = mod.get("moduleKey");
                if (mk != null) recommendedKeys.add(String.valueOf(mk));
            }
            if (sel) {
                selectedModules++;
                if ("OPENED".equals(st)) {
                    openedModules++;
                } else if (!"DONE".equals(st)) {
                    queuedModules++;
                }
            } else {
                remainingModules++;
                remainingPages += pCount;
                remainingCaps += cCount;
            }
        }
        boolean large = isLargeProject(totalModules, totalPages, totalCaps);
        if (recommendedKeys.isEmpty() && !modules.isEmpty()) {
            ArrayNode modArr = ensureArray(root, "modules");
            recommendedKeys.addAll(large ? computeRecommendedPilotKeys(modArr, false) : collectAllModuleKeys(modArr));
        }

        String summary;
        if (totalModules == 0) {
            summary = "等待扫描识别系统业务模块。";
        } else if (!large) {
            summary = String.format("小项目（共 %d 个核心模块 · %d 张页面 · %d 个接口，在 %d 模块 / %d 页面 / %d 接口阈值内）：建议本次一次完成全量接入。",
                    totalModules, totalPages, totalCaps,
                    SMALL_PROJECT_MAX_MODULES, SMALL_PROJECT_MAX_PAGES, SMALL_PROJECT_MAX_CAPABILITIES);
        } else {
            summary = String.format("大项目（共 %d 个核心模块 · %d 张页面 · %d 个接口）：按源代码核对所选模块的完整操作清单，建议首批接入 %d 个核心模块跑通闭环，其余模块暂不生成代码（页面展示为「未接入」），后续可随时分批继续接入。",
                    totalModules, totalPages, totalCaps, recommendedKeys.size());
        }

        Map<String, Object> thresholds = new LinkedHashMap<>();
        thresholds.put("maxModules", SMALL_PROJECT_MAX_MODULES);
        thresholds.put("maxPages", SMALL_PROJECT_MAX_PAGES);
        thresholds.put("maxCapabilities", SMALL_PROJECT_MAX_CAPABILITIES);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("projectScale", large ? "LARGE" : "SMALL");
        out.put("recommendedMode", large ? "PILOT_INCREMENTAL" : "FULL");
        out.put("backendCapabilityMode", BACKEND_CAPABILITY_MODE_ANNOTATION);
        out.put("thresholds", thresholds);
        out.put("totalModules", totalModules);
        out.put("totalPages", totalPages);
        out.put("totalCapabilities", totalCaps);
        out.put("selectedModulesCount", selectedModules);
        out.put("openedModulesCount", openedModules);
        out.put("queuedModulesCount", queuedModules);
        out.put("remainingModulesCount", remainingModules);
        out.put("remainingPagesCount", remainingPages);
        out.put("remainingCapabilitiesCount", remainingCaps);
        out.put("recommendedModuleKeys", recommendedKeys);
        out.put("incrementalRound", root.path("incrementalRound").asInt(0));
        out.put("summary", summary);
        return out;
    }

    private static String buildStartPrompt(String projectCode) {
        return "帮我把当前仓库接入 ReachAI 项目 " + projectCode
                + "：先完成 SDK 与前端页面桥底座连接，再扫描全部业务模块、页面路由与后端接口清单并汇报到平台检查点（reachai_onboarding_checkpoint_report）。"
                + "若项目在 6 模块 / 15 页面 / 30 接口以内则建议全量接入；超过阈值则仅默认预选 2~3 个核心试点模块，其余模块只保留扫描清单不生成注解与页面桥代码。"
                + "所选模块默认完整改造，先从原页面、接口及业务方法建立 modules[].operations 清单，逐项核对筛选、排序、分页、明细与受控写入。"
                + "所选模块逐页接入完整的安全页面动作，登记 pages[].actions 与 targetAlias，提供字段标题、实施版本、枚举值与中文选项。核对助手页面检索设置，由发布负责人审核动作效果。后端采用 @ReachCapability 外观类。检查 coverage.items，未覆盖项逐项补齐或写明排除理由，再复核员工发布、角色权限与真实查询。";
    }

    private static String buildResumePrompt(String projectCode, String stage, List<Map<String, Object>> modules) {
        if (STAGE_NOT_STARTED.equals(stage)) {
            return buildStartPrompt(projectCode);
        }
        List<String> queuedNames = new ArrayList<>();
        int openedCount = 0;
        for (Map<String, Object> mod : modules) {
            if (!Boolean.TRUE.equals(mod.get("selected"))) continue;
            String st = String.valueOf(mod.getOrDefault("status", ""));
            if ("OPENED".equals(st)) {
                openedCount++;
            } else if ("QUEUED".equals(st) || "IN_PROGRESS".equals(st) || "RUNNING".equals(st)) {
                queuedNames.add(String.valueOf(mod.getOrDefault("moduleName", mod.getOrDefault("moduleKey", ""))));
            }
        }
        if (openedCount > 0 && !queuedNames.isEmpty()) {
            return "继续增量接入 ReachAI 项目 " + projectCode
                    + "：请先调用 reachai_onboarding_checkpoint 读取平台最新检查点，仅针对本次新增勾选的待接入模块（"
                    + String.join("、", queuedNames)
                    + "，status=QUEUED）补齐后端 @ReachCapability 注解与前端 Page Bridge，保留既有发布，按覆盖缺口增量核对已开放的 "
                    + openedCount + " 个模块，也不要为未勾选的仅扫描模块生成代码；全部编译与 SDK 同步通过后汇报 stage=\"READY_TO_OPEN\"。";
        }
        return "继续接入 ReachAI 项目 " + projectCode
                + "：请先调用 reachai_onboarding_checkpoint 读取平台已保存的进度与模块选择，仅针对已选中的模块从断点继续完成接入，未勾选的仅扫描模块不要生成代码，已开放模块仅增量补缺。";
    }

    private void appendWorkLog(ObjectNode root, String eventId, LocalDateTime now, String message) {
        ArrayNode existing = ensureArray(root, "workLogs");
        for (JsonNode n : existing) {
            if (eventId.equals(text(n.get("id")))) {
                return;
            }
        }
        ArrayNode rebuilt = objectMapper.createArrayNode();
        ObjectNode entry = objectMapper.createObjectNode();
        entry.put("id", eventId);
        entry.put("time", now.format(TIME_HM));
        entry.put("timestamp", formatTime(now));
        entry.put("message", message);
        rebuilt.add(entry);
        int limit = Math.min(existing.size(), MAX_WORK_LOGS - 1);
        for (int i = 0; i < limit; i++) {
            rebuilt.add(existing.get(i));
        }
        root.set("workLogs", rebuilt);
    }

    private void persistEntity(ProjectOnboardingCheckpointEntity entity,
                               ObjectNode root,
                               String username,
                               LocalDateTime now) {
        root.put("schema", SCHEMA_VERSION);
        entity.setCheckpointJson(root.toString());
        entity.setRevision((entity.getRevision() == null ? 0 : entity.getRevision()) + 1);
        entity.setUpdatedBy(username);
        entity.setUpdatedAt(now);
        try {
            checkpointMapper.updateById(entity);
        } catch (DataAccessException dbErr) {
            throw translateDbError(dbErr);
        }
    }

    private ProjectOnboardingCheckpointEntity findByProjectIdSafe(long projectId) {
        try {
            return checkpointMapper.selectOne(Wrappers.<ProjectOnboardingCheckpointEntity>lambdaQuery()
                    .eq(ProjectOnboardingCheckpointEntity::getProjectId, projectId)
                    .last("LIMIT 1"));
        } catch (DataAccessException dbErr) {
            String msg = dbErr.getMessage() == null ? "" : dbErr.getMessage();
            if (msg.contains("control_project_onboarding_checkpoint") && (msg.contains("doesn't exist") || msg.contains("no such table"))) {
                return null;
            }
            throw dbErr;
        }
    }

    private ProjectOnboardingCheckpointEntity findByProjectCodeSafe(String projectCode) {
        if (!StringUtils.hasText(projectCode)) {
            return null;
        }
        try {
            return checkpointMapper.selectOne(Wrappers.<ProjectOnboardingCheckpointEntity>lambdaQuery()
                    .eq(ProjectOnboardingCheckpointEntity::getProjectCode, projectCode.trim())
                    .last("LIMIT 1"));
        } catch (DataAccessException dbErr) {
            String msg = dbErr.getMessage() == null ? "" : dbErr.getMessage();
            if (msg.contains("control_project_onboarding_checkpoint") && (msg.contains("doesn't exist") || msg.contains("no such table"))) {
                return null;
            }
            throw dbErr;
        }
    }

    private String resolveBusinessPageUrlSafe(String projectCode) {
        if (!StringUtils.hasText(projectCode) || capabilityClient == null) {
            return null;
        }
        try {
            Map<String, Object> raw = capabilityClient.getProjectByCode(projectCode.trim());
            return raw == null ? null : firstNonBlank(raw.get("businessPageUrl"));
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private ProjectOnboardingCheckpointEntity requireCheckpoint(ProjectMeta project) {
        ProjectOnboardingCheckpointEntity entity = findByProjectIdSafe(project.projectId());
        if (entity == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前项目尚未上报接入检查点，请先在 WorkBuddy 中启动接入");
        }
        return entity;
    }

    private static void checkExpectedRevision(ProjectOnboardingCheckpointEntity entity, Integer expectedRevision) {
        if (expectedRevision != null && !Objects.equals(expectedRevision, entity.getRevision())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "接入进度已更新，请刷新页面后重试");
        }
    }

    private static void copyCleanField(Map<?, ?> src, ObjectNode target, String key, int maxLen) {
        String val = ProjectRetrofitRecordContract.optionalCleanText(key, stringOrNull(src.get(key)), maxLen);
        if (val != null) target.put(key, val);
    }

    private ObjectNode parseRoot(String json) {
        if (!StringUtils.hasText(json)) return objectMapper.createObjectNode();
        try {
            JsonNode node = objectMapper.readTree(json);
            return node instanceof ObjectNode obj ? obj : objectMapper.createObjectNode();
        } catch (Exception ignored) {
            return objectMapper.createObjectNode();
        }
    }

    private ArrayNode ensureArray(ObjectNode root, String field) {
        JsonNode existing = root.get(field);
        if (existing instanceof ArrayNode arr) return arr;
        ArrayNode created = objectMapper.createArrayNode();
        root.set(field, created);
        return created;
    }

    private List<Map<String, Object>> toMapList(JsonNode arrayNode) {
        if (arrayNode == null || !arrayNode.isArray()) return List.of();
        List<Map<String, Object>> list = new ArrayList<>(arrayNode.size());
        for (JsonNode n : arrayNode) {
            if (n != null && n.isObject()) {
                @SuppressWarnings("unchecked")
                Map<String, Object> m = objectMapper.convertValue(n, Map.class);
                list.add(m);
            }
        }
        return list;
    }

    private ProjectMeta requireProject(String projectCode) {
        if (!StringUtils.hasText(projectCode)) {
            throw new IllegalArgumentException("projectCode 不能为空");
        }
        String trimmed = projectCode.trim();
        Map<String, Object> raw;
        try {
            raw = capabilityClient.getProjectByCode(trimmed);
        } catch (FeignException.NotFound notFound) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "没有找到项目：" + trimmed);
        }
        Object idObj = raw == null ? null : raw.getOrDefault("projectId", raw.get("id"));
        if (!(idObj instanceof Number projectId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "没有找到项目：" + trimmed);
        }
        String name = firstNonBlank(raw.get("name"), trimmed);
        String sourceType = firstNonBlank(raw.get("sourceType"), raw.get("accessMode"), "");
        String regStatus = firstNonBlank(raw.get("sdkRegistrationStatus"), "");
        String sdkLanguage = firstNonBlank(raw.get("sdkLanguage"), "");
        String businessPageUrl = firstNonBlank(raw.get("businessPageUrl"), "");

        Map<String, Object> readiness = Map.of();
        try {
            Map<String, Object> fetched = capabilityClient.getReadinessFacts(projectId.longValue());
            if (fetched != null) readiness = fetched;
        } catch (RuntimeException ignored) {
        }
        if (!StringUtils.hasText(sdkLanguage) && readiness.get("sdkLanguage") != null) {
            sdkLanguage = String.valueOf(readiness.get("sdkLanguage"));
        }
        boolean online = Boolean.TRUE.equals(readiness.get("online"));
        String lastHeartbeat = readiness.get("lastHeartbeatAt") == null ? null : String.valueOf(readiness.get("lastHeartbeatAt"));
        boolean sdkBacked = online
                || StringUtils.hasText(sdkLanguage)
                || StringUtils.hasText(regStatus)
                || (sourceType != null && sourceType.toUpperCase(Locale.ROOT).contains("SDK"))
                || Boolean.TRUE.equals(raw.get("sdkBacked"));

        return new ProjectMeta(projectId.longValue(), trimmed, name, sdkBacked,
                StringUtils.hasText(sdkLanguage) ? sdkLanguage : null,
                online, lastHeartbeat, businessPageUrl);
    }

    private static void requireProjectPermission(PlatformAuthenticatedSession session, String projectCode, boolean write) {
        if (session == null || session.user() == null || session.user().getId() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "需要登录 ReachAI 平台账号");
        }
        String permission = write ? PlatformPermissions.PLATFORM_WRITE : PlatformPermissions.PLATFORM_READ;
        String code = StringUtils.hasText(projectCode) ? projectCode.trim() : null;
        if (!session.hasResourcePermission(permission, "PROJECT", null, code)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    write ? "当前账号没有该项目的维护权限（platform:write）" : "当前账号没有该项目的查看权限（platform:read）");
        }
    }

    private static void requireMcpPermission(ConnectionIdentity actor, String projectCode, boolean write) {
        if (actor == null || actor.session() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "需要有效的平台 AI 连接");
        }
        requireProjectPermission(actor.session(), projectCode, write);
    }

    private ConnectionMeta resolveConnectionMeta(ConnectionIdentity actor, String clientToolHint) {
        String connectionLabel = null;
        if (connectionService != null && actor.connectionId() != null) {
            try {
                for (ConnectionView item : connectionService.list(actor.session())) {
                    if (Objects.equals(item.id(), actor.connectionId())) {
                        connectionLabel = item.label();
                        break;
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }
        String resolvedKind = ProjectRetrofitRecordContract.resolveToolKind(actor.toolKind(), connectionLabel, clientToolHint);
        return new ConnectionMeta(resolvedKind, connectionLabel);
    }

    private static ResponseStatusException translateDbError(DataAccessException error) {
        String msg = error.getMessage() == null ? "" : error.getMessage();
        if (msg.contains("control_project_onboarding_checkpoint") && (msg.contains("doesn't exist") || msg.contains("no such table"))) {
            return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "数据库尚未创建 control_project_onboarding_checkpoint 表，请先执行 sql/upgrade-20261209-onboarding-module-checkpoint.sql");
        }
        throw error;
    }

    private static String stringOrNull(Object raw) {
        if (raw == null) return null;
        String t = String.valueOf(raw).trim();
        return t.isEmpty() ? null : t;
    }

    private static String text(JsonNode node) {
        return node == null || node.isNull() ? "" : node.asText("").trim();
    }

    private static String textOrDefault(JsonNode node, String fallback) {
        String v = text(node);
        return v.isEmpty() ? fallback : v;
    }

    private static String firstNonBlank(Object... candidates) {
        for (Object c : candidates) {
            if (c != null) {
                String s = String.valueOf(c).trim();
                if (!s.isEmpty() && !"null".equalsIgnoreCase(s)) return s;
            }
        }
        return null;
    }

    private static String formatTime(LocalDateTime value) {
        return value == null ? null : value.withNano(0).toString();
    }

    private record ConnectionMeta(String toolKind, String toolLabel) {
    }

    private record ProjectMeta(long projectId, String projectCode, String projectName,
                               boolean sdkBacked, String sdkLanguage,
                               boolean instanceOnline, String lastHeartbeatAt,
                               String businessPageUrl) {
        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("projectId", projectId);
            m.put("projectCode", projectCode);
            m.put("projectName", projectName);
            m.put("sdkBacked", sdkBacked);
            m.put("sdkLanguage", sdkLanguage);
            m.put("instanceOnline", instanceOnline);
            m.put("lastHeartbeatAt", lastHeartbeatAt);
            m.put("businessPageUrl", businessPageUrl);
            return m;
        }
    }
}
