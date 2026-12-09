package com.enterprise.ai.control.aicoding.onboarding;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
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
    private static final int MAX_MODULES = 40;
    private static final int MAX_WORK_LOGS = 50;
    private static final DateTimeFormatter TIME_HM = DateTimeFormatter.ofPattern("HH:mm");

    private final ProjectOnboardingCheckpointMapper checkpointMapper;
    private final CapabilityProjectOnboardingClient capabilityClient;
    private final ProjectOnboardingPageCatalogPort pageCatalogPort;
    private final ObjectMapper objectMapper;
    private PlatformAiConnectionService connectionService;
    private McpEmployeeAccessService employeeAccessService;
    private McpPublicationApplicationService publicationService;
    private McpPublicationRepository publicationRepository;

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

    public record ModuleSelectionCommand(List<String> selectedModuleKeys, Boolean confirmStart, Integer expectedRevision) {
    }

    public record RiskDecisionCommand(String itemKey, String resolution, Integer expectedRevision) {
    }

    public record OpenConfirmationCommand(List<WritePolicyChoice> writePolicies, Boolean writeApprovalRequired, Integer expectedRevision) {
    }

    public record WritePolicyChoice(String targetKey, String targetKind, String pageKey, String actionKey, String policy) {
    }

    // =========================================================================
    // CONSOLE OPERATIONS
    // =========================================================================

    public Map<String, Object> getForConsole(PlatformAuthenticatedSession actor, String projectCode) {
        requireProjectPermission(actor, projectCode, false);
        ProjectMeta project = requireProject(projectCode);
        ProjectOnboardingCheckpointEntity entity = findByProjectIdSafe(project.projectId());
        return buildView(project, entity, LocalDateTime.now());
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
            throw new IllegalStateException("WorkBuddy 尚未汇报业务模块，暂时无法选择");
        }
        List<String> selectedNames = new ArrayList<>();
        for (JsonNode item : modules) {
            if (item instanceof ObjectNode mod) {
                String modKey = text(mod.get("moduleKey"));
                boolean picked = selectedSet.contains(modKey);
                mod.put("selected", picked);
                if (picked) {
                    selectedNames.add(textOrDefault(mod.get("moduleName"), modKey));
                    if ("DISCOVERED".equals(text(mod.get("status"))) || "SKIPPED".equals(text(mod.get("status")))) {
                        mod.put("status", Boolean.TRUE.equals(command.confirmStart()) ? "QUEUED" : "DISCOVERED");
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
            }
            appendWorkLog(root, "web-sel-" + now.toEpochSecond(java.time.ZoneOffset.UTC), now,
                    "在页面确认接入模块（共 " + selectedNames.size() + " 个）：" + String.join("、", selectedNames));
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

    public synchronized Map<String, Object> confirmAndOpen(PlatformAuthenticatedSession actor,
                                                           String projectCode,
                                                           OpenConfirmationCommand command) {
        requireProjectPermission(actor, projectCode, true);
        ProjectMeta project = requireProject(projectCode);
        ProjectOnboardingCheckpointEntity entity = requireCheckpoint(project);
        if (command != null) {
            checkExpectedRevision(entity, command.expectedRevision());
        }
        if (!Set.of(STAGE_READY_TO_OPEN, STAGE_OPENED, STAGE_RETROFITTING).contains(entity.getStage())) {
            throw new IllegalStateException("当前模块尚未完成接入对账，请等模块就绪后再确认开放");
        }

        ObjectNode root = parseRoot(entity.getCheckpointJson());
        LocalDateTime now = LocalDateTime.now();
        String username = actor.user().getUsername();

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

        // 2. Sync selected modules' pages & Page Bridge actions into control_project_page / control_page_action
        syncSelectedModulePagesToCatalog(project, root, policyMap, now);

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
                project, command != null ? command.writeApprovalRequired() : null);
        if (!mcpOutcome.isEmpty()) {
            root.set("employeeMcp", objectMapper.valueToTree(mcpOutcome));
        }

        entity.setStage(STAGE_OPENED);
        entity.setOpenedBy(username);
        entity.setOpenedAt(now);
        appendWorkLog(root, "web-open-" + (entity.getRevision() == null ? 1 : entity.getRevision() + 1), now,
                "已确认开放 " + openedModules + " 个业务模块，员工 MCP 服务与页面操作正式生效");

        persistEntity(entity, root, username, now);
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

        // Merge reported modules while preserving existing human selection when not explicitly set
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
            for (Object item : rawModules) {
                if (!(item instanceof Map<?, ?> modMap)) {
                    throw new IllegalArgumentException("modules[] 必须是对象");
                }
                nextModules.add(normalizeModuleNode(modMap, previousByKey, selectionAlreadyConfirmed));
            }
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
                    JsonNode prev = existingRisks.get(itemKey);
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

        // Sync completed pages to Page Workbench catalog when requested or when ready to open
        if (Boolean.TRUE.equals(command.get("syncPagesToCatalog")) || STAGE_READY_TO_OPEN.equals(entity.getStage())) {
            syncSelectedModulePagesToCatalog(project, root, Map.of(), now);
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
        boolean selected;
        if (selectionAlreadyConfirmed && prev != null && prev.has("selected")) {
            selected = prev.get("selected").asBoolean(true);
        } else if (modMap.get("selected") instanceof Boolean explicitSel) {
            selected = explicitSel;
        } else if (prev != null && prev.has("selected")) {
            selected = prev.get("selected").asBoolean(true);
        } else {
            selected = true;
        }

        String status = stringOrNull(modMap.get("status"));
        String normalizedStatus = status == null
                ? (prev != null ? textOrDefault(prev.get("status"), "DISCOVERED") : "DISCOVERED")
                : status.toUpperCase(Locale.ROOT);

        ObjectNode modNode = objectMapper.createObjectNode();
        modNode.put("moduleKey", moduleKey);
        modNode.put("moduleName", moduleName);
        if (description != null) modNode.put("description", description);
        modNode.put("selected", selected);
        modNode.put("status", normalizedStatus);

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
        modNode.set("pages", pagesArr);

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
        modNode.set("capabilities", capsArr);
        return modNode;
    }

    private void syncSelectedModulePagesToCatalog(ProjectMeta project,
                                                  ObjectNode root,
                                                  Map<String, String> policyOverrides,
                                                  LocalDateTime now) {
        if (pageCatalogPort == null) {
            return;
        }
        List<PageSyncSpec> specs = new ArrayList<>();
        ArrayNode modules = ensureArray(root, "modules");
        for (JsonNode mNode : modules) {
            if (!mNode.path("selected").asBoolean(false)) continue;
            String moduleKey = text(mNode.get("moduleKey"));
            String moduleName = text(mNode.get("moduleName"));
            for (JsonNode pNode : mNode.path("pages")) {
                String pageKey = text(pNode.get("pageKey"));
                String title = text(pNode.get("title"));
                if (pageKey.isEmpty() || title.isEmpty()) continue;

                List<ActionSyncSpec> actionSpecs = new ArrayList<>();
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
                specs.add(new PageSyncSpec(
                        moduleKey,
                        moduleName,
                        pageKey,
                        title,
                        pNode.hasNonNull("routePattern") ? pNode.get("routePattern").asText() : null,
                        pNode.hasNonNull("componentPath") ? pNode.get("componentPath").asText() : null,
                        actionSpecs));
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

    private Map<String, Object> ensureEmployeeMcpEnabled(ProjectMeta project, Boolean writeApprovalRequired) {
        if (employeeAccessService == null || publicationService == null || publicationRepository == null) {
            return Map.of();
        }
        try {
            Optional<McpEmployeeAccess> existingAccess = employeeAccessService.findByProjectCode(project.projectCode());
            McpPublication publication = null;
            if (existingAccess.isPresent()) {
                publication = publicationRepository.findById(existingAccess.get().publicationId()).orElse(null);
            }
            if (publication == null) {
                String candidateName = project.projectCode() + "-employee";
                McpPublicationRepository.Page found = publicationRepository.findPage(candidateName, null, 20, 0);
                publication = found.items().stream()
                        .filter(p -> candidateName.equalsIgnoreCase(p.name()))
                        .findFirst()
                        .orElse(null);
                if (publication == null) {
                    publication = publicationService.create(candidateName, project.projectName() + " 员工 AI 工具服务");
                }
            }

            // Attach accepted project capabilities if not already present
            Set<String> existingRefs = new LinkedHashSet<>();
            for (McpPublicationItem item : publicationRepository.findItems(publication.id())) {
                existingRefs.add(item.sourceRef());
            }
            List<Map<String, Object>> tools = loadProjectAcceptedTools(project.projectId());
            for (Map<String, Object> tool : tools) {
                String toolName = firstNonBlank(tool.get("toolName"), tool.get("name"));
                String risk = firstNonBlank(tool.get("riskLevel"), tool.get("sideEffect"), "READ");
                if (toolName != null && !existingRefs.contains(toolName) && !"IRREVERSIBLE".equalsIgnoreCase(risk)) {
                    try {
                        publicationService.addItem(publication.id(), McpPublicationItemKind.CAPABILITY, toolName, null, null, null);
                        existingRefs.add(toolName);
                    } catch (RuntimeException ignored) {
                    }
                }
            }
            if (!existingRefs.isEmpty()) {
                try {
                    publicationService.publish(publication.id(), false);
                } catch (RuntimeException ignored) {
                }
            }
            McpEmployeeAccess saved = employeeAccessService.save(
                    publication.id(),
                    project.projectId(),
                    project.projectCode(),
                    project.projectName(),
                    true,
                    writeApprovalRequired != null ? writeApprovalRequired : Boolean.TRUE);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("publicationId", publication.id());
            out.put("publicationName", publication.name());
            out.put("employeeAccessEnabled", saved.enabled());
            out.put("writeApprovalRequired", saved.writeApprovalRequired());
            return out;
        } catch (RuntimeException ignored) {
            return Map.of();
        }
    }

    private List<Map<String, Object>> loadProjectAcceptedTools(long projectId) {
        try {
            List<Map<String, Object>> rows = capabilityClient.listProjectTools(projectId);
            return rows == null ? List.of() : rows;
        } catch (RuntimeException ignored) {
        }
        return List.of();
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
        String resumePrompt = buildResumePrompt(project.projectCode(), stage);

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
        out.put("repoContext", root.has("repoContext") ? objectMapper.convertValue(root.get("repoContext"), Map.class) : Map.of());
        out.put("modules", modules);
        out.put("excludedItems", excludedItems);
        out.put("pendingRiskItems", pendingRiskItems);
        out.put("queueItems", queueItems);
        out.put("recentLogs", workLogs.size() <= 4 ? workLogs : workLogs.subList(0, 4));
        out.put("workLogs", workLogs);
        out.put("writeOperations", writeOperations);
        out.put("resumePrompt", resumePrompt);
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
            } else if ("IN_PROGRESS".equals(mst)) {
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
                    if (po instanceof Map<?, ?> pm && Boolean.TRUE.equals(pm.get("writeOperation"))) {
                        String pk = String.valueOf(pm.get("pageKey"));
                        String pt = String.valueOf(pm.get("title"));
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
                    if (co instanceof Map<?, ?> cm && "WRITE".equalsIgnoreCase(String.valueOf(cm.get("sideEffect")))) {
                        String cn = String.valueOf(cm.get("name"));
                        String ct = String.valueOf(cm.get("title"));
                        String targetKey = "cap:" + cn;
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("targetKey", targetKey);
                        row.put("targetKind", "CAPABILITY");
                        row.put("moduleKey", modKey);
                        row.put("moduleName", modName);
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

    private static String buildStartPrompt(String projectCode) {
        return "帮我把当前仓库接入 ReachAI 项目 " + projectCode
                + "：先完成 SDK 与前端页面桥底座连接，再扫描业务模块并汇报到平台检查点（reachai_onboarding_checkpoint_report），按确认的模块分批接入页面操作与后端接口。";
    }

    private static String buildResumePrompt(String projectCode, String stage) {
        if (STAGE_NOT_STARTED.equals(stage)) {
            return buildStartPrompt(projectCode);
        }
        return "继续接入 ReachAI 项目 " + projectCode
                + "：请先调用 reachai_onboarding_checkpoint 读取平台已保存的进度与模块选择，从断点处继续完成剩余模块，不要重复扫描已完成的模块。";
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
        Object idObj = raw == null ? null : raw.get("id");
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
