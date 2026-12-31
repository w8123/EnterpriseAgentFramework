package com.enterprise.ai.control.aicoding.onboarding;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.control.aicoding.work.AiWorkAttribution;
import com.enterprise.ai.control.aicoding.retrofit.ProjectRetrofitRecordContract;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.identity.PlatformAiConnectionService;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionView;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.application.port.McpDecisionView;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingPageCatalogPort.ActionSyncSpec;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingPageCatalogPort.CatalogPageChanged;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingPageCatalogPort.CatalogPageSyncItem;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingPageCatalogPort.PageSyncSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.enterprise.ai.control.aicoding.onboarding.OnboardingProjectCatalog.ProjectMeta;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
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
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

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

    static final Duration DISCONNECT_TIMEOUT = Duration.ofMinutes(5);
    public static final int SMALL_PROJECT_MAX_MODULES = 6;
    public static final int SMALL_PROJECT_MAX_PAGES = 15;
    public static final int SMALL_PROJECT_MAX_CAPABILITIES = 30;
    public static final int LARGE_PROJECT_PILOT_TARGET_MODULES = 3;
    public static final int LARGE_PROJECT_PILOT_MAX_PAGES = 10;
    public static final int LARGE_PROJECT_PILOT_MAX_CAPABILITIES = 20;
    public static final String BACKEND_CAPABILITY_MODE_ANNOTATION = "ANNOTATION";
    static final int MAX_MODULES = 40;
    private static final int MAX_CHECKPOINT_BYTES = 16_777_215; // checkpoint_json MEDIUMTEXT
    private static final int MAX_WORK_LOGS = 50;
    private static final Semaphore DECISION_WAITERS = new Semaphore(16);
    private static final DateTimeFormatter TIME_HM = DateTimeFormatter.ofPattern("HH:mm");

    private final ProjectOnboardingCheckpointMapper checkpointMapper;
    private final OnboardingProjectCatalog catalog;
    private final ProjectOnboardingPageCatalogPort pageCatalogPort;
    private final ProjectOnboardingModulePort modulePort;
    private final ObjectMapper objectMapper;
    private PlatformAiConnectionService connectionService;
    private final OnboardingMethodContracts methodContracts;
    private final TransactionOperations transactions;
    private final OnboardingEmployeePublication employee;
    private AiWorkAttribution attribution;

    @Autowired
    void setAttribution(AiWorkAttribution attribution) {
        this.attribution = attribution;
    }

    @Autowired
    ProjectOnboardingCheckpointService(ProjectOnboardingCheckpointMapper checkpointMapper,
                                        CapabilityProjectOnboardingClient capabilityClient,
                                        @Autowired(required = false) ProjectOnboardingPageCatalogPort pageCatalogPort,
                                        ProjectOnboardingModulePort modulePort,
                                        ObjectMapper objectMapper,
                                        TransactionOperations transactions,
                                        OnboardingEmployeePublication employee,
                                        OnboardingMethodContracts methodContracts) {
        this.transactions = transactions;
        this.employee = employee;
        this.methodContracts = methodContracts;
        this.checkpointMapper = checkpointMapper;
        this.catalog = new OnboardingProjectCatalog(capabilityClient);
        this.pageCatalogPort = pageCatalogPort;
        this.modulePort = modulePort;
        this.objectMapper = objectMapper;
    }

    @Autowired(required = false)
    public void setConnectionService(PlatformAiConnectionService connectionService) {
        this.connectionService = connectionService;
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

    /**
     * Release catalog row locks before updating the checkpoint (opening takes the opposite lock order).
     * A delayed notification always projects the latest committed declaration, never a stale event payload.
     */
    @org.springframework.transaction.event.TransactionalEventListener
    @org.springframework.transaction.annotation.Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void onCatalogPageChanged(CatalogPageChanged change) {
        if (pageCatalogPort == null || lockByCode(change.projectCode()) == null) return;
        pageCatalogPort.currentCatalogPage(change.projectCode(), change.pageKey()).ifPresentOrElse(
                page -> recordCatalogPageUpsert(change.projectCode(), page),
                () -> recordCatalogPageDeleted(change.projectCode(), change.pageKey()));
    }

    // =========================================================================
    // CONSOLE OPERATIONS
    // =========================================================================

    public Map<String, Object> getForConsole(PlatformAuthenticatedSession actor, String projectCode) {
        requireProjectPermission(actor, projectCode, false);
        ProjectMeta project = catalog.requireProject(projectCode);
        ProjectOnboardingCheckpointEntity entity = findByProjectId(project.projectId());
        return consoleView(actor, project, entity, LocalDateTime.now());
    }

    public Map<String, Object> getForWorkbench(PlatformAuthenticatedSession actor, String projectCode, Integer knownRevision) {
        requireProjectPermission(actor, projectCode, false);
        var project = catalog.requireProject(projectCode);
        if (knownRevision != null && knownRevision > 0) {
            var header = findByProjectId(project.projectId(), true);
            if (header != null && knownRevision.equals(header.getRevision()) && project.projectCode().equals(header.getProjectCode())) {
                var reply = new LinkedHashMap<String, Object>();
                reply.put("unchanged", true);
                reply.put("revision", knownRevision);
                reply.put("lastHeartbeatAt", formatTime(header.getLastHeartbeatAt()));
                reply.put("disconnected", disconnected(header, header.getStage(), LocalDateTime.now()));
                return reply;
            }
        }
        return buildView(actor, project, findByProjectId(project.projectId()), LocalDateTime.now(), View.WORKBENCH);
    }

    private enum View { CONSOLE, WORKBENCH, MCP }

    private Map<String, Object> consoleView(PlatformAuthenticatedSession actor, ProjectMeta project,
                                            ProjectOnboardingCheckpointEntity entity, LocalDateTime now) {
        return buildView(actor, project, entity, now, View.CONSOLE);
    }

    public record TakeOverCommand(String batchId, Integer expectedRevision) {}

    public Map<String, Object> takeOver(PlatformAuthenticatedSession actor, String projectCode,
                                                      TakeOverCommand command) {
        requireProjectPermission(actor, projectCode, false);
        requireProjectPermission(actor, projectCode, true);
        ProjectMeta project = catalog.requireProject(projectCode);
        var updated = transactions.execute(status -> {
            var entity = OnboardingModuleReferences.lock(checkpointMapper, project.projectId(), project.projectCode());
            if (entity == null || command == null || command.expectedRevision() == null
                    || STAGE_OPENED.equals(entity.getStage()) || STAGE_NOT_STARTED.equals(entity.getStage())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "当前没有可接手的接入批次");
            }
            checkExpectedRevision(entity, command.expectedRevision());
            ObjectNode root = parseRoot(entity.getCheckpointJson());
            if (!Objects.equals(command.batchId(), root.path("personalBatchId").asText(null))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "接入批次已更新，请重新核对");
            }
            LocalDateTime now = LocalDateTime.now();
            attribution.adopt(entity, root, actor.user().getId(), now);
            appendWorkLog(root, "take-over-" + entity.getRevision(), now, actor.user().getUsername() + " 接手本批接入提醒");
            persistEntity(entity, root, actor.user().getUsername(), now);
            return entity;
        });
        return consoleView(actor, project, updated, updated.getUpdatedAt());
    }

    // =========================================================================
    // UNIFIED CROSS-WORKBENCH PROJECTION & BIDIRECTIONAL SYNC
    // =========================================================================

    public Optional<OnboardingProjectSnapshot> readProjectSnapshot(String projectCode) {
        if (!StringUtils.hasText(projectCode)) {
            return Optional.empty();
        }
        ProjectOnboardingCheckpointEntity entity = findByProjectCode(projectCode.trim());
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

    /** Catalog metadata is evidence for the candidate list, never a module selection or an opening decision. */
    @org.springframework.transaction.annotation.Transactional
    public void recordCatalogPageUpsert(String projectCode, CatalogPageSyncItem item) {
        if (!StringUtils.hasText(projectCode) || item == null || !StringUtils.hasText(item.pageKey())) {
            return;
        }
        ProjectOnboardingCheckpointEntity entity = lockByCode(projectCode.trim());
        if (entity == null || entity.getProjectId() == null) {
            return;
        }
        ObjectNode root = parseRoot(entity.getCheckpointJson());
        ArrayNode modules = ensureArray(root, "modules");
        String pageKey = item.pageKey().trim();
        String title = StringUtils.hasText(item.title()) ? item.title().trim() : pageKey;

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
            if (item.actions() != null) {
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
        } else {
            String targetModKey = StringUtils.hasText(item.moduleKey()) ? item.moduleKey().trim() : "page-workbench";
            String targetModName = StringUtils.hasText(item.moduleName())
                    ? item.moduleName().trim()
                    : ("page-workbench".equals(targetModKey) ? "未分组页面" : targetModKey);
            for (JsonNode mNode : modules) {
                if (!(mNode instanceof ObjectNode mod)) continue;
                if (targetModKey.equals(text(mod.get("moduleKey")))) {
                    matchedModule = mod;
                    break;
                }
            }
            if (matchedModule == null) {
                matchedModule = objectMapper.createObjectNode();
                matchedModule.put("moduleKey", targetModKey);
                matchedModule.put("moduleName", targetModName);
                matchedModule.put("selected", false);
                matchedModule.put("status", "DISCOVERED");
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
            newPage.put("status", "IDLE");
            if (item.actions() != null && !item.actions().isEmpty()) {
                newPage.set("actions", buildActionsArray(item.actions()));
                boolean hasWrite = item.actions().stream()
                        .anyMatch(a -> a != null && (writeRisk(a.riskLevel()) || a.confirmRequired()));
                newPage.put("writeOperation", hasWrite);
            }
            ensureArray(matchedModule, "pages").add(newPage);
            changed = true;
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
    @org.springframework.transaction.annotation.Transactional
    public void recordSinglePageCompleted(String projectCode, String pageKey) {
        if (!StringUtils.hasText(projectCode) || !StringUtils.hasText(pageKey)) {
            return;
        }
        ProjectOnboardingCheckpointEntity entity = lockByCode(projectCode.trim());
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
    @org.springframework.transaction.annotation.Transactional
    public void recordCatalogPageDeleted(String projectCode, String pageKey) {
        if (!StringUtils.hasText(projectCode) || !StringUtils.hasText(pageKey)) {
            return;
        }
        ProjectOnboardingCheckpointEntity entity = lockByCode(projectCode.trim());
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
            boolean removed = false;
            for (int pi = pages.size() - 1; pi >= 0; pi--) {
                if (key.equals(text(pages.get(pi).get("pageKey")))) {
                    pages.remove(pi);
                    removed = true;
                    changed = true;
                }
            }
            if (removed && pages.isEmpty() && ensureArray(mod, "capabilities").isEmpty()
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

    public Map<String, Object> updateModuleSelection(PlatformAuthenticatedSession actor,
                                                                  String projectCode,
                                                                  ModuleSelectionCommand command) {
        return applyModuleSelection(actor, projectCode, command, null);
    }

    public Map<String, Object> selectModulesFromMcp(ConnectionIdentity actor, String projectCode,
                                                                List<String> selectedModuleKeys, int expectedRevision) {
        if (actor == null || actor.session() == null || actor.connectionId() == null || actor.connectionId() <= 0) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "需要有效的平台 AI 连接");
        }
        if (expectedRevision < 1) throw new IllegalArgumentException("请先读取当前检查点 revision");
        return applyModuleSelection(actor.session(), projectCode,
                new ModuleSelectionCommand(selectedModuleKeys, true, expectedRevision), actor);
    }

    private Map<String, Object> applyModuleSelection(PlatformAuthenticatedSession actor, String projectCode,
                                                     ModuleSelectionCommand command, ConnectionIdentity connection) {
        requireProjectPermission(actor, projectCode, false);
        requireProjectPermission(actor, projectCode, true);
        if (command == null || command.selectedModuleKeys() == null || command.selectedModuleKeys().size() > MAX_MODULES) {
            throw new IllegalArgumentException("请选择要接入的业务模块");
        }
        ProjectMeta project = catalog.requireProject(projectCode);
        var updated = transactions.execute(status -> {
            var entity = OnboardingModuleReferences.lock(checkpointMapper, project.projectId(), project.projectCode());
            if (entity == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "请先汇报候选模块");
            checkExpectedRevision(entity, command.expectedRevision());

            Set<String> selectedSet = new LinkedHashSet<>();
            for (String key : command.selectedModuleKeys()) {
                if (!StringUtils.hasText(key) || !selectedSet.add(key.trim())) {
                    throw new IllegalArgumentException("模块编码不能为空或重复");
                }
            }
            if (Boolean.TRUE.equals(command.confirmStart()) && selectedSet.isEmpty()) {
                throw new IllegalArgumentException("请至少勾选 1 个要接入的业务模块");
            }

            ObjectNode root = parseRoot(entity.getCheckpointJson());
            boolean expandingFromOpened = STAGE_OPENED.equals(entity.getStage());
            if (!expandingFromOpened && (!STAGE_SELECTING_MODULES.equals(entity.getStage())
                    || root.path("selectionConfirmed").asBoolean())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "当前批次已处理或尚未进入模块选择，请重新读取接入进度");
            }
            ArrayNode modules = ensureArray(root, "modules");
            if (modules.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "AI 编码工具尚未汇报业务模块，暂时无法选择");
            }
            Set<String> candidates = new LinkedHashSet<>();
            Set<String> alreadyOpenedKeys = new LinkedHashSet<>();
            for (JsonNode item : modules) {
                String key = text(item.get("moduleKey"));
                if (key.isEmpty() || !candidates.add(key)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "候选模块存在空编码或重名，请重新核对");
                }
                if ("OPENED".equals(text(item.get("status")))) alreadyOpenedKeys.add(key);
            }
            if (!candidates.containsAll(selectedSet)) throw new IllegalArgumentException("只能选择当前检查点中的候选模块编码");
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
                root.put("selectionSource", connection == null ? "WORKBENCH" : "AI_CODING");
                root.put("selectionConfirmedBy", username);
                root.put("selectionConfirmedAt", formatTime(now));
                root.remove(List.of("selectionConnectionId", "selectionToolKind"));
                if (connection != null) {
                    ConnectionMeta meta = resolveConnectionMeta(connection, null);
                    root.put("selectionConnectionId", connection.connectionId());
                    root.put("selectionToolKind", meta.toolKind());
                    entity.setConnectionId(connection.connectionId());
                    entity.setToolKind(meta.toolKind());
                    entity.setToolLabel(meta.toolLabel());
                    entity.setLastHeartbeatAt(now);
                }
                String source = connection == null ? "在页面" : "通过 AI Coding 连接";
                String prefix = connection == null ? "web-" : "mcp-";
                if (STAGE_SELECTING_MODULES.equals(entity.getStage())) {
                    entity.setStage(STAGE_RETROFITTING);
                    appendWorkLog(root, prefix + "sel-" + now.toEpochSecond(java.time.ZoneOffset.UTC) + "-" + entity.getRevision(), now,
                            source + "确认接入模块（共 " + selectedNames.size() + " 个）：" + String.join("、", selectedNames));
                } else if (expandingFromOpened) {
                    int round = root.path("incrementalRound").asInt(0) + 1;
                    root.put("incrementalRound", round);
                    entity.setStage(STAGE_RETROFITTING);
                    appendWorkLog(root, prefix + "inc-" + round + "-" + entity.getRevision(), now,
                            source + "发起第 " + round + " 批增量接入，新增 " + newlyQueuedNames.size() + " 个模块："
                                    + String.join("、", newlyQueuedNames)
                                    + "（已开放的 " + alreadyOpenedKeys.size() + " 个模块保持运行）");
                }
                if (hasPendingRisk(root)) entity.setStage(STAGE_AWAITING_RISK_CONFIRM);
                // Keep scanned-only unselected modules synced as AI_SCAN (un-onboarded) in Page Workbench
                syncModulePagesToCatalog(project, root, Map.of(), now, false);
                if (attribution != null && (expandingFromOpened || !root.hasNonNull("personalBatchId"))) {
                    attribution.start(entity, root, actor.user().getId(), now);
                }
            } else {
                root.put("selectionConfirmed", false);
                root.remove(List.of("selectionSource", "selectionConfirmedBy", "selectionConfirmedAt",
                        "selectionConnectionId", "selectionToolKind"));
            }

            persistEntity(entity, root, username, now);
            return entity;
        });
        return connection == null ? consoleView(actor, project, updated, updated.getUpdatedAt())
                : buildView(actor, project, updated, updated.getUpdatedAt());
    }

    public Map<String, Object> resolveRiskDecision(PlatformAuthenticatedSession actor,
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

        ProjectMeta project = catalog.requireProject(projectCode);
        var updated = transactions.execute(status -> {
            var entity = OnboardingModuleReferences.lock(checkpointMapper, project.projectId(), project.projectCode());
            if (entity == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "请先上报业务资源接入检查点");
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
            return entity;
        });
        return consoleView(actor, project, updated, updated.getUpdatedAt());
    }

    public Map<String, Object> confirmAndOpen(PlatformAuthenticatedSession actor,
                                                           String projectCode,
                                                           OpenConfirmationCommand command) {
        requireProjectPermission(actor, projectCode, false);
        requireProjectPermission(actor, projectCode, true);
        ProjectMeta project = catalog.requireProject(projectCode);
        var entity = requireCheckpoint(project);
        var expected = entity.getRevision();
        if (command != null) {
            checkExpectedRevision(entity, command.expectedRevision());
        }
        if (!Set.of(STAGE_READY_TO_OPEN, STAGE_OPENED).contains(entity.getStage())) {
            throw new IllegalStateException("当前模块尚未完成接入对账，请等模块就绪后再确认开放");
        }

        ObjectNode root = parseRoot(entity.getCheckpointJson());
        LocalDateTime now = LocalDateTime.now();
        String username = actor.user().getUsername();

        if (hasPendingRisk(root)) throw new IllegalStateException("请先处理待确认的敏感操作");
        var accepted = catalog.methods(project.projectId(), root);
        Map<String,Object> coverage = coverage(project, root, accepted);
        if (!Boolean.TRUE.equals(coverage.get("ready"))) {
            throw new IllegalStateException("所选模块业务操作未覆盖，请先补齐原始清单、参数与已接纳契约，再确认开放");
        }

        // Validate write confirmation policies before staging changes.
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
                    if (!PAGE_SUBMIT_POLICIES.contains(pol)) throw new IllegalArgumentException("页面提交策略无效");
                    policyMap.put(choice.pageKey().trim() + "#" + choice.actionKey().trim(), pol);
                }
            }
            root.set("writePolicies", policyNodes);
        }

        // Mark only the in-memory snapshot. Final persistence checks the locked revision.
        ArrayNode modules = ensureArray(root, "modules");
        int openedModules = 0;
        for (JsonNode node : modules) {
            if (node instanceof ObjectNode mod && mod.path("selected").asBoolean(false)) {
                mod.put("status", "OPENED");
                openedModules++;
            }
        }

        var alignment = alignModules(project, modules, accepted);
        var checked = catalog.methods(project.projectId(), root);
        if (!accepted.equals(checked)) throw new IllegalStateException("业务方法状态已变化，请重新核对");
        var publication = employee.prepare(project, root, command != null ? command.writeApprovalRequired() : null, checked);
        int count = openedModules;
        transactions.executeWithoutResult(status -> {
            alignment.lock().run();
            var current = OnboardingModuleReferences.lock(checkpointMapper, project.projectId(), project.projectCode());
            if (current == null || !Objects.equals(current.getId(), entity.getId()))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "接入批次已变化，请刷新后重试");
            checkExpectedRevision(current, expected);
            syncModulePagesToCatalog(project, root, policyMap, now, true);
            alignment.assignPages().run();
            var outcome = publication.get();
            if (!outcome.isEmpty()) root.set("employeeMcp", objectMapper.valueToTree(outcome));
            entity.setStage(STAGE_OPENED);
            entity.setOpenedBy(username);
            entity.setOpenedAt(now);
            appendWorkLog(root, "web-open-" + (expected + 1), now,
                    "已确认开放并对齐 " + count + " 个业务模块，请核实员工发布版本、角色权限和页面操作审核");
            persistEntity(entity, root, username, now);
        });
        return consoleView(actor, project, entity, now);
    }

    private ProjectOnboardingModulePort.Alignment alignModules(ProjectMeta project, ArrayNode modules, List<Map<String, Object>> accepted) {
        Map<String, String> refs = new LinkedHashMap<>();
        for (var method : accepted) {
            if (!"ACCEPTED".equals(method.get("state"))) continue;
            String name = OnboardingProjectCatalog.firstNonBlank(method.get("name"));
            String ref = OnboardingProjectCatalog.firstNonBlank(method.get("qualifiedName"));
            if (name == null || ref == null || refs.putIfAbsent(name, ref) != null) {
                throw new IllegalStateException("业务方法的来源标识缺失或重复，请重新核对");
            }
        }
        var selected = new ArrayList<ProjectOnboardingModulePort.Candidate>();
        for (var module : modules) {
            if (!module.path("selected").asBoolean()) continue;
            var pages = new LinkedHashSet<String>();
            var methods = new LinkedHashSet<String>();
            for (var page : module.path("pages")) pages.add(page.path("pageKey").asText());
            for (var cap : module.path("capabilities")) {
                String ref = refs.get(cap.path("name").asText());
                if (ref == null) throw new IllegalStateException("业务方法未接纳，请重新核对");
                methods.add(ref);
            }
            selected.add(new ProjectOnboardingModulePort.Candidate(module.path("moduleKey").asText(),
                    module.path("formalModuleKey").asText(null), module.path("moduleName").asText(),
                    module.path("description").asText(""), List.copyOf(pages), List.copyOf(methods)));
        }
        var alignment = modulePort.align(project.projectId(), project.projectCode(), selected);
        var bindings = alignment.bindings();
        for (var module : modules) {
            if (module instanceof ObjectNode node && node.path("selected").asBoolean()) {
                String key = bindings.get(node.path("moduleKey").asText());
                if (key == null || !key.matches("m_[0-9a-f]{32}")) {
                    throw new IllegalStateException("正式业务模块未对齐，请刷新后重试");
                }
                node.put("formalModuleKey", key);
            }
        }
        return alignment;
    }

    // =========================================================================
    // PLATFORM MCP OPERATIONS (CALLED BY WORKBUDDY / CODEX / CLAUDE CODE)
    // =========================================================================

    public Map<String, Object> readForMcp(ConnectionIdentity actor, String projectCode) {
        requireMcpPermission(actor, projectCode, false);
        ProjectMeta project = catalog.requireProject(projectCode);
        ProjectOnboardingCheckpointEntity entity = findByProjectId(project.projectId());
        return buildView(actor.session(), project, entity, LocalDateTime.now());
    }

    public Map<String, Object> reportFromMcp(ConnectionIdentity actor, Map<String, Object> command) {
        if (command == null) {
            throw new IllegalArgumentException("检查点汇报内容不能为空");
        }
        String projectCode = ProjectRetrofitRecordContract.requireCleanText(
                "projectCode", stringOrNull(command.get("projectCode")), 128);
        requireMcpPermission(actor, projectCode, false);
        requireMcpPermission(actor, projectCode, true);
        ProjectMeta project = catalog.requireProject(projectCode);

        LocalDateTime now = LocalDateTime.now();
        String username = actor.session().user().getUsername();
        ConnectionMeta connMeta = resolveConnectionMeta(actor, stringOrNull(command.get("clientTool")));

        ProjectOnboardingCheckpointEntity entity = findByProjectId(project.projectId());
        boolean isNew = entity == null;
        if (isNew) {
            entity = new ProjectOnboardingCheckpointEntity();
            entity.setProjectId(project.projectId());
            entity.setProjectCode(project.projectCode());
            entity.setStage(STAGE_CONNECTING);
            entity.setRevision(0);
            entity.setCreatedBy(username);
            entity.setCreatedAt(now);
        }
        if (command.containsKey("expectedRevision")) {
            if (!(command.get("expectedRevision") instanceof Number revision)
                    || !Integer.toString(revision.intValue()).equals(revision.toString()) || revision.intValue() < 0) {
                throw new IllegalArgumentException("expectedRevision 必须为有效的非负整数");
            }
            checkExpectedRevision(entity, revision.intValue());
        }

        ObjectNode root = parseRoot(entity.getCheckpointJson());
        root.put("schema", SCHEMA_VERSION);

        boolean previouslyOpen = STAGE_OPENED.equals(entity.getStage());
        boolean awaitingOpen = STAGE_READY_TO_OPEN.equals(entity.getStage());
        String requestedStage = stringOrNull(command.get("stage"));
        if (requestedStage != null) {
            String normalizedStage = requestedStage.toUpperCase(Locale.ROOT);
            if (!AI_REPORTABLE_STAGES.contains(normalizedStage)) {
                throw new IllegalArgumentException("AI 可汇报的阶段仅限：" + AI_REPORTABLE_STAGES + "（最终 OPENED 须由人在工作台确认开放）");
            }
            if (awaitingOpen && !Set.of(STAGE_READY_TO_OPEN, STAGE_AWAITING_RISK_CONFIRM).contains(normalizedStage)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "当前批次等待确认开放，请回读检查点，不要重置阶段");
            }
            if (STAGE_SELECTING_MODULES.equals(entity.getStage()) && !STAGE_SELECTING_MODULES.equals(normalizedStage)
                    && !root.path("selectionConfirmed").asBoolean()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "请先在工作台选择模块或用 reachai_onboarding_modules_select 提交已明确的接入范围");
            }
            if (root.path("selectionConfirmed").asBoolean()
                    && Set.of(STAGE_CONNECTING, STAGE_SELECTING_MODULES).contains(normalizedStage)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "本批范围已确认，请先回读接入检查点，增量接入可在开放后另选模块");
            }
            entity.setStage(normalizedStage);
        } else if (STAGE_NOT_STARTED.equals(entity.getStage())) {
            entity.setStage(STAGE_CONNECTING);
        }

        new OnboardingReport(objectMapper).merge(root, command);

        // Append work log entry if provided
        String logMessage = ProjectRetrofitRecordContract.optionalCleanText("logMessage", stringOrNull(command.get("logMessage")), 300);
        if (logMessage != null) {
            String eventId = ProjectRetrofitRecordContract.optionalCleanText("clientEventId", stringOrNull(command.get("clientEventId")), 128);
            appendWorkLog(root, eventId != null ? eventId : "ai-" + System.nanoTime(), now, logMessage);
        }

        boolean checkForOpening = !awaitingOpen || command.containsKey("modules");
        if (hasPendingRisk(root) && !STAGE_SELECTING_MODULES.equals(entity.getStage())) {
            entity.setStage(STAGE_AWAITING_RISK_CONFIRM);
        } else if (STAGE_AWAITING_RISK_CONFIRM.equals(entity.getStage())) {
            entity.setStage(awaitingOpen ? STAGE_READY_TO_OPEN : STAGE_RETROFITTING);
        }
        if (checkForOpening && STAGE_READY_TO_OPEN.equals(entity.getStage())
                && !Boolean.TRUE.equals(coverage(project, root).get("ready"))) {
            entity.setStage(STAGE_RETROFITTING);
            appendWorkLog(root, "coverage-" + entity.getRevision(), now, "业务覆盖检查未通过，请查看缺口并补齐后再申请开放");
        }
        var report = entity;
        transactions.executeWithoutResult(status -> {
            if (!isNew) {
                var current = OnboardingModuleReferences.lock(checkpointMapper, project.projectId(), project.projectCode());
                if (current == null || !Objects.equals(current.getId(), report.getId()))
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "接入批次已变化，请先回读");
                checkExpectedRevision(current, report.getRevision());
            }
            // Sync completed pages to Page Workbench catalog when requested or ready to open;
            // on initial module scan also sync scanned-only pages (AI_SCAN, 0 actions) so un-onboarded pages show clearly
            if (Boolean.TRUE.equals(command.get("syncPagesToCatalog")) || (checkForOpening && STAGE_READY_TO_OPEN.equals(report.getStage()))) {
                syncModulePagesToCatalog(project, root, Map.of(), now, true);
            } else if (STAGE_SELECTING_MODULES.equals(report.getStage()) && command.get("modules") instanceof List<?>) {
                syncModulePagesToCatalog(project, root, Map.of(), now, false);
            }

            report.setToolKind(connMeta.toolKind());
            report.setToolLabel(connMeta.toolLabel());
            report.setConnectionId(actor.connectionId());
            if (attribution != null && (isNew || (previouslyOpen && !STAGE_OPENED.equals(report.getStage())))) {
                attribution.start(report, root, actor.session().user().getId(), now);
            }
            report.setLastHeartbeatAt(now);
            report.setUpdatedBy(username);
            report.setUpdatedAt(now);
            report.setRevision((report.getRevision() == null ? 0 : report.getRevision()) + 1);
            report.setCheckpointJson(checkpointJson(root));

            try {
                if (isNew) {
                    checkpointMapper.insert(report);
                } else {
                    updateCheckpoint(report);
                }
            } catch (DataAccessException dbErr) {
                throw translateDbError(dbErr);
            }
            if (attribution != null) attribution.progress(report, root, now);
        });
        return buildView(actor.session(), project, report, now);
    }

    /** A wait observes one revision. No lock, transaction, progress write or heartbeat spans the wait. */
    public Map<String, Object> awaitDecisionFromMcp(ConnectionIdentity actor, String projectCode, int waitSeconds) {
        requireMcpPermission(actor, projectCode, false);
        ProjectMeta project = catalog.requireProject(projectCode);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(Math.max(0, Math.min(waitSeconds, 25)));
        var entity = findByProjectId(project.projectId());
        var initial = entity == null ? objectMapper.createObjectNode() : parseRoot(entity.getCheckpointJson());
        var awaiting = entity == null ? null : pendingDecision(entity.getStage(), initial);
        if (waitSeconds > 0 && awaiting != null && DECISION_WAITERS.tryAcquire()) {
            try {
                var revision = entity.getRevision();
                while (entity != null && Objects.equals(revision, entity.getRevision())) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) break;
                    TimeUnit.NANOSECONDS.sleep(Math.min(TimeUnit.SECONDS.toNanos(1), remaining));
                    entity = findByProjectId(project.projectId());
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            } finally {
                DECISION_WAITERS.release();
            }
        }
        Map<String, Object> view = buildView(actor.session(), project, entity, LocalDateTime.now());
        boolean sameBatch = Objects.equals(initial.path("personalBatchId").asText(null), view.get("batchId"));
        boolean advanced = STAGE_OPENED.equals(view.get("stage"))
                || (awaiting != DecisionKind.ONBOARDING_OPEN && STAGE_RETROFITTING.equals(view.get("stage"))
                    && (awaiting != DecisionKind.ONBOARDING_MODULES || Boolean.TRUE.equals(view.get("selectionConfirmed"))));
        view.put("decisionReady", sameBatch && advanced && !view.containsKey("decision"));
        return view;
    }

    // =========================================================================
    // INTERNAL HELPERS & PROJECTION
    // =========================================================================

    private static boolean hasPendingRisk(ObjectNode root) {
        for (JsonNode risk : root.path("pendingRiskItems")) {
            if ("PENDING".equals(textOrDefault(risk.get("resolution"), "PENDING"))) return true;
        }
        return false;
    }

    private enum DecisionKind { ONBOARDING_MODULES, ONBOARDING_RISK, ONBOARDING_OPEN }

    private static DecisionKind pendingDecision(String stage, ObjectNode root) {
        if (STAGE_SELECTING_MODULES.equals(stage) && !root.path("selectionConfirmed").asBoolean())
            return DecisionKind.ONBOARDING_MODULES;
        if (hasPendingRisk(root)) return DecisionKind.ONBOARDING_RISK;
        return STAGE_READY_TO_OPEN.equals(stage) ? DecisionKind.ONBOARDING_OPEN : null;
    }

    private static Map<String, Object> decisionView(DecisionKind kind, PlatformAuthenticatedSession actor,
                                                     String projectCode, String batchId, int revision) {
        String path = "/registry/projects/" + UriUtils.encodePathSegment(projectCode, StandardCharsets.UTF_8) + "/resources/onboarding";
        if (StringUtils.hasText(batchId)) path += "?workBatch=" + UriUtils.encode(batchId, StandardCharsets.UTF_8);
        var decision = McpDecisionView.pending(kind.name(), path, "reachai_onboarding_await_decision",
                Map.of("projectCode", projectCode, "waitSeconds", 15));
        decision.put("revision", revision);
        if (kind == DecisionKind.ONBOARDING_MODULES
                && actor.hasResourcePermission(PlatformPermissions.PLATFORM_WRITE, "PROJECT", null, projectCode)) {
            // The connection must supply the explicit choice, never pre-fill a suggested or approved scope.
            decision.put("submit", McpDecisionView.input("reachai_onboarding_modules_select",
                    Map.of("projectCode", projectCode, "expectedRevision", revision), "selectedModuleKeys"));
        }
        return decision;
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
                                effectivePolicy,
                                overridePolicy != null));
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

    private record ActionSeed(String actionKey, String title, String riskLevel, boolean confirmRequired, String submitPolicy) {
    }

    static boolean writeRisk(String risk) {
        return "WRITE".equalsIgnoreCase(risk) || "HIGH".equalsIgnoreCase(risk) || "IRREVERSIBLE".equalsIgnoreCase(risk);
    }

    private List<ActionSeed> extractPageActions(JsonNode page) {
        List<ActionSeed> seeds = new ArrayList<>();
        // A page or a writeOperation hint is not a declaration of a callable host action.
        for (JsonNode action : page.path("actions")) {
            String key = text(action.get("actionKey"));
            if (key.isEmpty()) continue;
            String risk = textOrDefault(action.get("riskLevel"), "READ");
            boolean writes = writeRisk(risk) || "submitForm".equals(key);
            String level = "IRREVERSIBLE".equalsIgnoreCase(risk) ? "IRREVERSIBLE" : writes ? "WRITE" : "READ";
            String policy = action.hasNonNull("submitPolicy") ? action.get("submitPolicy").asText() : null;
            // A code report may request confirmation, but only the human opening step may opt out.
            boolean confirmation = writes || action.path("confirmRequired").asBoolean(false);
            if (confirmation && (policy == null || "AUTO".equalsIgnoreCase(policy))) policy = "PAGE_CONFIRM";
            seeds.add(new ActionSeed(key, textOrDefault(action.get("title"), key), level, confirmation, policy));
        }
        return seeds;
    }

    private Map<String,Object> coverage(ProjectMeta project, ObjectNode root) {
        boolean hasInventory = false;
        for (JsonNode module : root.path("modules")) {
            if (module.path("selected").asBoolean() && !module.path("operations").isEmpty()) hasInventory = true;
        }
        return hasInventory ? coverage(project, root, catalog.methods(project.projectId(), root))
                : ProjectOperationCoverage.inspect(objectMapper, root.path("modules"), List.of(), ref -> null, List.of());
    }

    private Map<String,Object> coverage(ProjectMeta project, ObjectNode root, List<Map<String, Object>> accepted) {
        var modules = root.path("modules");
        var contracts = methodContracts.read(project, modules, accepted);
        return ProjectOperationCoverage.inspect(objectMapper, modules, accepted, contracts::get, employee.published(project));
    }

    private Map<String, Object> buildView(PlatformAuthenticatedSession actor, ProjectMeta project,
                                          ProjectOnboardingCheckpointEntity entity,
                                          LocalDateTime now) {
        return buildView(actor, project, entity, now, View.MCP);
    }

    private static boolean disconnected(ProjectOnboardingCheckpointEntity entity, String stage, LocalDateTime now) {
        if (entity == null || !(STAGE_CONNECTING.equals(stage) || STAGE_RETROFITTING.equals(stage))) return false;
        var lastHb = entity.getLastHeartbeatAt();
        return lastHb == null || Duration.between(lastHb, now).compareTo(DISCONNECT_TIMEOUT) >= 0;
    }

    private Map<String, Object> buildView(PlatformAuthenticatedSession actor, ProjectMeta project,
                                          ProjectOnboardingCheckpointEntity entity, LocalDateTime now, View view) {
        String stage = entity == null ? STAGE_NOT_STARTED : entity.getStage();
        ObjectNode root = entity == null ? objectMapper.createObjectNode() : parseRoot(entity.getCheckpointJson());

        LocalDateTime lastHb = entity == null ? null : entity.getLastHeartbeatAt();
        boolean disconnected = disconnected(entity, stage, now);
        boolean reportStage = STAGE_READY_TO_OPEN.equals(stage) || STAGE_OPENED.equals(stage);
        boolean summaryOnly = view == View.WORKBENCH && reportStage;

        List<Map<String, Object>> modules = summaryOnly
                ? OnboardingWorkbenchReport.moduleCards(root) : toMapList(root.get("modules"));
        List<Map<String, Object>> excludedItems = summaryOnly ? List.of() : toMapList(root.get("excludedItems"));
        List<Map<String, Object>> pendingRiskItems = toMapList(root.get("pendingRiskItems"));
        List<Map<String, Object>> workLogs = toMapList(root.get("workLogs"));
        List<Map<String, Object>> queueItems = OnboardingProgressView.buildEffectiveQueue(stage, disconnected, modules, pendingRiskItems, toMapList(root.get("queueItems")));
        var writeOperations = !summaryOnly
                ? OnboardingProgressView.buildWriteOperationsSummary(modules, toMapList(root.get("writePolicies"))) : List.of();

        int progressPercent = OnboardingProgressView.computeProgressPercent(stage, modules);
        Map<String, Object> scopeGuidance = OnboardingProjectScope.buildScopeGuidance(root, modules);
        String resumePrompt = OnboardingProgressView.buildResumePrompt(project.projectCode(), stage, modules);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("project", project.toMap());
        out.put("hasCheckpoint", entity != null);
        out.put("batchId", root.path("personalBatchId").asText(null));
        out.put("stage", stage);
        out.put("revision", entity == null ? 0 : entity.getRevision());
        var pending = pendingDecision(stage, root);
        if (pending != null && entity != null) {
            out.put("decision", decisionView(pending, actor, project.projectCode(),
                    root.path("personalBatchId").asText(null), entity.getRevision()));
        }
        out.put("toolKind", entity == null ? null : entity.getToolKind());
        out.put("toolLabel", entity == null ? null : entity.getToolLabel());
        out.put("lastHeartbeatAt", formatTime(lastHb));
        out.put("disconnected", disconnected);
        out.put("disconnectTimeoutMinutes", DISCONNECT_TIMEOUT.toMinutes());
        out.put("progressPercent", progressPercent);
        out.put("selectionConfirmed", root.path("selectionConfirmed").asBoolean(false));
        out.put("selectionSource", root.path("selectionSource").asText(null));
        out.put("selectionConfirmedBy", root.path("selectionConfirmedBy").asText(null));
        out.put("selectionConfirmedAt", root.path("selectionConfirmedAt").asText(null));
        out.put("selectionToolKind", root.path("selectionToolKind").asText(null));
        out.put("scopeGuidance", scopeGuidance);
        if (view != View.MCP && entity != null)
            out.put("myBatch", actor.user().getId().equals(root.path("personalBatchOwner").asLong(-1)));
        if (reportStage && view != View.MCP) {
            out.put(summaryOnly ? "reportSummary" : "moduleReport",
                    OnboardingWorkbenchReport.summarize(root, project.projectCode()));
        }
        if (!summaryOnly) out.put("coverage", coverage(project, root));
        out.put("repoContext", root.has("repoContext") ? objectMapper.convertValue(root.get("repoContext"), Map.class) : Map.of());
        out.put("modules", modules);
        out.put("excludedItems", excludedItems);
        out.put("pendingRiskItems", pendingRiskItems);
        out.put("queueItems", queueItems);
        out.put("recentLogs", workLogs.size() <= 4 ? workLogs : workLogs.subList(0, 4));
        out.put("workLogs", workLogs);
        out.put("writeOperations", writeOperations);
        out.put("resumePrompt", resumePrompt);
        out.put("startPrompt", OnboardingProgressView.buildStartPrompt(project.projectCode()));
        out.put("openedBy", entity == null ? null : entity.getOpenedBy());
        out.put("openedAt", entity == null ? null : formatTime(entity.getOpenedAt()));
        if (root.has("employeeMcp")) {
            out.put("employeeMcp", objectMapper.convertValue(root.get("employeeMcp"), Map.class));
        }
        return out;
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

    static String checkpointJson(ObjectNode root) {
        String json = root.toString();
        if (json.length() > MAX_CHECKPOINT_BYTES || json.getBytes(StandardCharsets.UTF_8).length > MAX_CHECKPOINT_BYTES)
            throw new IllegalArgumentException("业务资源接入检查点超过 " + MAX_CHECKPOINT_BYTES + " 字节，请精简说明和重复内容");
        return json;
    }

    private void persistEntity(ProjectOnboardingCheckpointEntity entity,
                               ObjectNode root,
                               String username,
                               LocalDateTime now) {
        root.put("schema", SCHEMA_VERSION);
        entity.setCheckpointJson(checkpointJson(root));
        entity.setRevision((entity.getRevision() == null ? 0 : entity.getRevision()) + 1);
        entity.setUpdatedBy(username);
        entity.setUpdatedAt(now);
        try {
            updateCheckpoint(entity);
            if (attribution != null) attribution.progress(entity, root, now);
        } catch (DataAccessException dbErr) {
            throw translateDbError(dbErr);
        }
    }

    private void updateCheckpoint(ProjectOnboardingCheckpointEntity entity) {
        int updated = checkpointMapper.update(entity, Wrappers.<ProjectOnboardingCheckpointEntity>lambdaUpdate()
                .eq(ProjectOnboardingCheckpointEntity::getId, entity.getId())
                .eq(ProjectOnboardingCheckpointEntity::getProjectId, entity.getProjectId())
                .eq(ProjectOnboardingCheckpointEntity::getRevision, entity.getRevision() - 1));
        if (updated != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "接入进度已变化，请刷新后重新核对");
        }
    }

    private ProjectOnboardingCheckpointEntity findByProjectId(long projectId) {
        return findByProjectId(projectId, false);
    }

    private ProjectOnboardingCheckpointEntity findByProjectId(long projectId, boolean headerOnly) {
        var query = Wrappers.<ProjectOnboardingCheckpointEntity>lambdaQuery()
                .eq(ProjectOnboardingCheckpointEntity::getProjectId, projectId).last("LIMIT 1");
        if (headerOnly) query.select(ProjectOnboardingCheckpointEntity::getProjectCode, ProjectOnboardingCheckpointEntity::getRevision,
                ProjectOnboardingCheckpointEntity::getStage, ProjectOnboardingCheckpointEntity::getLastHeartbeatAt);
        return checkpointMapper.selectOne(query);
    }

    private ProjectOnboardingCheckpointEntity lockByCode(String projectCode) {
        if (!StringUtils.hasText(projectCode)) return null;
        return checkpointMapper.selectOne(Wrappers.<ProjectOnboardingCheckpointEntity>lambdaQuery()
                .eq(ProjectOnboardingCheckpointEntity::getProjectCode, projectCode.trim()).last("FOR UPDATE"));
    }

    private ProjectOnboardingCheckpointEntity findByProjectCode(String projectCode) {
        if (!StringUtils.hasText(projectCode)) {
            return null;
        }
        return checkpointMapper.selectOne(Wrappers.<ProjectOnboardingCheckpointEntity>lambdaQuery()
                .eq(ProjectOnboardingCheckpointEntity::getProjectCode, projectCode.trim())
                .last("LIMIT 1"));
    }

    private ProjectOnboardingCheckpointEntity requireCheckpoint(ProjectMeta project) {
        ProjectOnboardingCheckpointEntity entity = findByProjectId(project.projectId());
        if (entity == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前项目尚未上报接入检查点，请先在 AI 编程工具中启动接入");
        }
        if (!project.projectCode().equals(entity.getProjectCode()) || !Objects.equals(project.projectId(), entity.getProjectId()))
            throw new IllegalStateException("接入检查点与当前项目不一致");
        return entity;
    }

    private static void checkExpectedRevision(ProjectOnboardingCheckpointEntity entity, Integer expectedRevision) {
        if (expectedRevision != null && !Objects.equals(expectedRevision, entity.getRevision())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "接入进度已更新，请先读取最新检查点并核对范围");
        }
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
        if (error instanceof org.springframework.dao.DuplicateKeyException)
            return new ResponseStatusException(HttpStatus.CONFLICT, "接入进度已变化，请刷新后重新核对");
        String msg = error.getMessage() == null ? "" : error.getMessage();
        if (msg.contains("control_project_onboarding_checkpoint") && (msg.contains("doesn't exist") || msg.contains("no such table"))) {
            return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "数据库尚未创建 control_project_onboarding_checkpoint 表，请按 sql/README.md 核对数据库版本和升级计划");
        }
        throw error;
    }

    static String stringOrNull(Object raw) {
        if (raw == null) return null;
        String t = String.valueOf(raw).trim();
        return t.isEmpty() ? null : t;
    }

    static String text(JsonNode node) {
        return node == null || node.isNull() ? "" : node.asText("").trim();
    }

    static String textOrDefault(JsonNode node, String fallback) {
        String v = text(node);
        return v.isEmpty() ? fallback : v;
    }

    private static String formatTime(LocalDateTime value) {
        return value == null ? null : value.withNano(0).toString();
    }

    private record ConnectionMeta(String toolKind, String toolLabel) {
    }

}
