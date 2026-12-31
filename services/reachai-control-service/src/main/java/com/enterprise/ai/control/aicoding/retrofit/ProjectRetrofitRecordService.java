package com.enterprise.ai.control.aicoding.retrofit;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.identity.PlatformAiConnectionService;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionView;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.aicoding.work.AiWorkAttribution;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.application.port.McpPublicationRepository;
import com.enterprise.ai.control.mcp.domain.publication.McpPublication;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationRevision;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import feign.FeignException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.enterprise.ai.control.aicoding.retrofit.ProjectRetrofitRecordContract.*;

/**
 * Application service for project AI transformation records ({@code control_project_retrofit_record}).
 *
 * <p>Combines AI-reported transformation snapshots with live platform truth from Capability Catalog
 * and MCP Hub publications, detecting unsynced declarations, pending reviews, and side-effect downgrades.</p>
 */
@Service
public class ProjectRetrofitRecordService {

    public static final String DELIVERY_PLAN_ONLY = "PLAN_ONLY";
    public static final String DELIVERY_WAITING_SYNC = "WAITING_SYNC";
    public static final String DELIVERY_PENDING_REVIEW = "PENDING_REVIEW";
    public static final String DELIVERY_READY_TO_OPEN = "READY_TO_OPEN";
    public static final String DELIVERY_LIVE = "LIVE";
    public static final String DELIVERY_DISABLED = "DISABLED";

    private final ProjectRetrofitRecordMapper recordMapper;
    private final CapabilityProjectOnboardingClient capabilityClient;
    private final ObjectMapper objectMapper;
    private final SecureRandom random = new SecureRandom();
    private McpPublicationRepository mcpPublicationRepository;
    private PlatformAiConnectionService connectionService;
    private ProjectRetrofitPageTruthPort pageTruthPort;

    @Autowired
    public ProjectRetrofitRecordService(ProjectRetrofitRecordMapper recordMapper,
                                        CapabilityProjectOnboardingClient capabilityClient,
                                        ObjectMapper objectMapper) {
        this.recordMapper = recordMapper;
        this.capabilityClient = capabilityClient;
        this.objectMapper = objectMapper;
    }

    @Autowired(required = false)
    void setMcpPublicationRepository(McpPublicationRepository mcpPublicationRepository) {
        this.mcpPublicationRepository = mcpPublicationRepository;
    }

    @Autowired(required = false)
    void setConnectionService(PlatformAiConnectionService connectionService) {
        this.connectionService = connectionService;
    }

    @Autowired(required = false)
    void setPageTruthPort(ProjectRetrofitPageTruthPort pageTruthPort) {
        this.pageTruthPort = pageTruthPort;
    }

    public record UpsertCommand(
            String projectCode,
            String recordCode,
            Integer expectedRevision,
            String clientRecordKey,
            String clientTool,
            String title,
            String objective,
            String stage,
            String mode,
            String planSummary,
            List<Map<String, Object>> capabilities,
            List<Map<String, Object>> excludedItems,
            List<Map<String, Object>> relatedAssets,
            List<String> changedFiles,
            String gitBranch,
            String gitCommit,
            List<Map<String, Object>> tests,
            Boolean triggerSdkSync) {
    }

    public record GovernancePatchCommand(
            String reviewerNote,
            Boolean clearReviewerNote,
            Boolean archived,
            Integer expectedRevision) {
    }

    public record ListQuery(
            boolean includeArchived,
            String stage,
            String deliveryStatus,
            String toolKind,
            String keyword,
            int limit) {
    }

    public Map<String, Object> listForConsole(PlatformAuthenticatedSession actor, String projectCode, ListQuery query) {
        requireProjectPermission(actor, projectCode, false);
        return listInternal(projectCode, query == null ? new ListQuery(false, null, null, null, null, 100) : query);
    }

    public Map<String, Object> detailForConsole(PlatformAuthenticatedSession actor, String projectCode, String recordCode) {
        requireProjectPermission(actor, projectCode, false);
        return detailInternal(projectCode, recordCode);
    }

    public Map<String, Object> listOrDetailForMcp(ConnectionIdentity actor, String projectCode, String recordCode, ListQuery query) {
        if (actor == null || actor.session() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "需要有效的平台 AI 连接");
        }
        requireProjectPermission(actor.session(), projectCode, false);
        if (StringUtils.hasText(recordCode)) {
            return detailInternal(projectCode, recordCode.trim());
        }
        return listInternal(projectCode, query == null ? new ListQuery(false, null, null, null, null, 50) : query);
    }

    private AiWorkAttribution attribution;

    @Autowired
    void setAttribution(AiWorkAttribution attribution) {
        this.attribution = attribution;
    }

    public Map<String, Object> upsertFromMcp(ConnectionIdentity actor, UpsertCommand command) {
        if (actor == null || actor.session() == null || actor.session().user() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "需要有效的平台 AI 连接");
        }
        if (command == null || !StringUtils.hasText(command.projectCode())) {
            throw new IllegalArgumentException("projectCode 不能为空");
        }
        String code = command.projectCode().trim();
        requireProjectPermission(actor.session(), code, true);

        ProjectMeta project = requireProject(code);
        String username = actor.session().user().getUsername();
        if (!StringUtils.hasText(username)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "当前连接未关联有效的平台用户名");
        }

        String stage = normalizeStage(command.stage());
        String mode = normalizeMode(command.mode());
        String title = requireCleanText("title", command.title(), 200);
        String objective = requireCleanText("objective", command.objective(), 2000);
        String planSummary = requireCleanText("planSummary", command.planSummary(), 12000);
        String clientKey = normalizeClientRecordKey(command.clientRecordKey());

        ConnectionMeta connMeta = resolveConnectionMeta(actor, command.clientTool());
        LocalDateTime now = LocalDateTime.now();

        ProjectRetrofitRecordEntity entity;
        boolean idempotentReplay = false;
        boolean createdNew = false;

        try {
            if (StringUtils.hasText(command.recordCode())) {
                String targetCode = command.recordCode().trim();
                entity = findByProjectAndCode(project.projectId(), targetCode);
                if (entity == null) {
                    throw new ResponseStatusException(HttpStatus.NOT_FOUND, "未找到改造记录：" + targetCode);
                }
                if (!username.equals(entity.getCreatedBy())) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                            "只能更新你自己提交的改造记录；团队成员请在管理端页面补充评审备注");
                }
                if (Boolean.TRUE.equals(entity.getArchived())) {
                    throw new IllegalStateException("该改造记录已归档，请先在页面取消归档或新建一条改造记录");
                }
                if (command.expectedRevision() != null && !Objects.equals(command.expectedRevision(), entity.getRevision())) {
                    throw new IllegalStateException("改造记录已被修改（当前 revision=" + entity.getRevision()
                            + "），请先用 reachai_retrofit_records 读取最新内容后再更新");
                }
                JsonNode previousDetail = parseDetail(entity.getDetailJson());
                ObjectNode normalizedDetail = normalizeDetail(objectMapper, stage, mode,
                        command.capabilities(), command.excludedItems(), command.relatedAssets(),
                        command.changedFiles(), command.gitBranch(), command.gitCommit(), command.tests(),
                        previousDetail.get("lastSdkSync"));
                entity.setTitle(title);
                entity.setObjective(objective);
                entity.setStage(stage);
                entity.setMode(mode);
                entity.setPlanSummary(planSummary);
                entity.setDetailJson(normalizedDetail.toString());
                entity.setToolKind(connMeta.toolKind());
                entity.setToolLabel(connMeta.toolLabel());
                entity.setConnectionId(actor.connectionId());
                entity.setRevision((entity.getRevision() == null ? 1 : entity.getRevision()) + 1);
                entity.setUpdatedBy(username);
                entity.setUpdatedAt(now);
                recordMapper.updateById(entity);
            } else {
                String keyHash = clientKeyHash(project.projectId(), username, clientKey);
                if (keyHash != null) {
                    ProjectRetrofitRecordEntity existing = findByClientKeyHash(keyHash);
                    if (existing != null) {
                        entity = existing;
                        idempotentReplay = true;
                    } else {
                        entity = insertNewRecord(project, username, title, objective, stage, mode, planSummary,
                                command, connMeta, actor.connectionId(), clientKey, keyHash, now, actor.session().user().getId());
                        createdNew = !Objects.equals(entity.getClientKeyHash(), keyHash) || entity.getRevision() == 1;
                    }
                } else {
                    entity = insertNewRecord(project, username, title, objective, stage, mode, planSummary,
                            command, connMeta, actor.connectionId(), null, null, now, actor.session().user().getId());
                    createdNew = true;
                }
            }
        } catch (DataAccessException dbError) {
            throw translateDbError(dbError);
        }

        Map<String, Object> sdkSyncOutcome = null;
        if (Boolean.TRUE.equals(command.triggerSdkSync()) && STAGE_IMPLEMENTED.equals(entity.getStage())) {
            sdkSyncOutcome = executeAndPersistSdkSync(project.projectId(), entity);
        }

        LiveProjectFacts liveFacts = loadLiveProjectFacts(
                project, collectBusinessMethodNames(List.of(entity)), hasPageRelatedAssets(List.of(entity)));
        Map<String, Object> recordView = buildRecordView(entity, project, liveFacts, true);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("recordCode", entity.getRecordCode());
        response.put("revision", entity.getRevision());
        response.put("created", createdNew && !idempotentReplay);
        response.put("idempotentReplay", idempotentReplay);
        if (sdkSyncOutcome != null) {
            response.put("sdkSync", sdkSyncOutcome);
        }
        response.put("record", recordView);
        response.put("nextStep", buildAiNextStepMessage(project, recordView, sdkSyncOutcome));
        return response;
    }

    public Map<String, Object> updateGovernance(PlatformAuthenticatedSession actor,
                                                String projectCode,
                                                String recordCode,
                                                GovernancePatchCommand patch) {
        requireProjectPermission(actor, projectCode, true);
        if (patch == null) {
            throw new IllegalArgumentException("修改内容不能为空");
        }
        ProjectMeta project = requireProject(projectCode);
        String username = actor.user().getUsername();
        LocalDateTime now = LocalDateTime.now();

        ProjectRetrofitRecordEntity entity;
        try {
            entity = findByProjectAndCode(project.projectId(), recordCode);
            if (entity == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "未找到改造记录：" + recordCode);
            }
            if (patch.expectedRevision() != null && !Objects.equals(patch.expectedRevision(), entity.getRevision())) {
                throw new IllegalStateException("该改造记录已被其他人或 AI 更新，请刷新后再试");
            }
            boolean touched = false;
            if (Boolean.TRUE.equals(patch.clearReviewerNote())) {
                entity.setReviewerNote(null);
                entity.setReviewerUpdatedBy(username);
                entity.setReviewerUpdatedAt(now);
                touched = true;
            } else if (patch.reviewerNote() != null) {
                String cleaned = optionalCleanText("reviewerNote", patch.reviewerNote(), 2000);
                entity.setReviewerNote(cleaned);
                entity.setReviewerUpdatedBy(username);
                entity.setReviewerUpdatedAt(now);
                touched = true;
            }
            if (patch.archived() != null && !Objects.equals(patch.archived(), Boolean.TRUE.equals(entity.getArchived()))) {
                entity.setArchived(patch.archived());
                entity.setArchivedBy(patch.archived() ? username : null);
                entity.setArchivedAt(patch.archived() ? now : null);
                touched = true;
            }
            if (touched) {
                entity.setRevision((entity.getRevision() == null ? 1 : entity.getRevision()) + 1);
                entity.setUpdatedBy(username);
                entity.setUpdatedAt(now);
                recordMapper.updateById(entity);
            }
        } catch (DataAccessException dbError) {
            throw translateDbError(dbError);
        }

        LiveProjectFacts liveFacts = loadLiveProjectFacts(
                project, collectBusinessMethodNames(List.of(entity)), hasPageRelatedAssets(List.of(entity)));
        return buildRecordView(entity, project, liveFacts, true);
    }

    public Map<String, Object> triggerProjectSdkSync(PlatformAuthenticatedSession actor,
                                                     String projectCode,
                                                     String recordCode) {
        requireProjectPermission(actor, projectCode, true);
        ProjectMeta project = requireProject(projectCode);

        ProjectRetrofitRecordEntity entity = null;
        if (StringUtils.hasText(recordCode)) {
            try {
                entity = findByProjectAndCode(project.projectId(), recordCode.trim());
            } catch (DataAccessException dbError) {
                throw translateDbError(dbError);
            }
        }

        Map<String, Object> syncOutcome;
        if (entity != null) {
            syncOutcome = executeAndPersistSdkSync(project.projectId(), entity);
        } else {
            syncOutcome = triggerSdkSyncRaw(project.projectId());
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sdkSync", syncOutcome);
        if (entity != null) {
            LiveProjectFacts liveFacts = loadLiveProjectFacts(
                    project, collectBusinessMethodNames(List.of(entity)), hasPageRelatedAssets(List.of(entity)));
            result.put("record", buildRecordView(entity, project, liveFacts, true));
        }
        return result;
    }

    private Map<String, Object> listInternal(String projectCode, ListQuery query) {
        ProjectMeta project = requireProject(projectCode);
        int boundedLimit = Math.max(1, Math.min(query.limit() <= 0 ? 100 : query.limit(), 200));

        List<ProjectRetrofitRecordEntity> allRows;
        try {
            allRows = recordMapper.selectList(Wrappers.<ProjectRetrofitRecordEntity>query()
                    .eq("project_id", project.projectId())
                    .orderByDesc("updated_at")
                    .orderByDesc("id")
                    .last("LIMIT 200"));
        } catch (DataAccessException dbError) {
            throw translateDbError(dbError);
        }

        LiveProjectFacts liveFacts = loadLiveProjectFacts(
                project, collectBusinessMethodNames(allRows), hasPageRelatedAssets(allRows));

        int totalActive = 0;
        int actionRequiredCount = 0;
        int liveCount = 0;
        int planOnlyCount = 0;
        int archivedCount = 0;
        Set<String> availableTools = new LinkedHashSet<>();

        List<Map<String, Object>> filteredItems = new ArrayList<>();
        for (ProjectRetrofitRecordEntity row : allRows) {
            boolean isArchived = Boolean.TRUE.equals(row.getArchived());
            if (isArchived) {
                archivedCount++;
                if (!query.includeArchived()) {
                    continue;
                }
            }
            Map<String, Object> view = buildRecordView(row, project, liveFacts, true);
            String deliveryStatus = String.valueOf(view.get("deliveryStatus"));
            String toolKind = String.valueOf(view.get("toolKind"));
            if (StringUtils.hasText(toolKind)) {
                availableTools.add(toolKind);
            }
            if (!isArchived) {
                totalActive++;
                if (DELIVERY_LIVE.equals(deliveryStatus)) {
                    liveCount++;
                } else if (DELIVERY_PLAN_ONLY.equals(deliveryStatus)) {
                    planOnlyCount++;
                } else if (DELIVERY_WAITING_SYNC.equals(deliveryStatus)
                        || DELIVERY_PENDING_REVIEW.equals(deliveryStatus)
                        || DELIVERY_READY_TO_OPEN.equals(deliveryStatus)) {
                    actionRequiredCount++;
                }
            }

            if (matchesFilters(row, view, query)) {
                if (filteredItems.size() < boundedLimit) {
                    filteredItems.add(view);
                }
            }
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", totalActive);
        summary.put("actionRequired", actionRequiredCount);
        summary.put("live", liveCount);
        summary.put("planOnly", planOnlyCount);
        summary.put("archived", archivedCount);
        summary.put("availableTools", List.copyOf(availableTools));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("project", project.toMap());
        body.put("summary", summary);
        body.put("items", filteredItems);
        return body;
    }

    private Map<String, Object> detailInternal(String projectCode, String recordCode) {
        ProjectMeta project = requireProject(projectCode);
        ProjectRetrofitRecordEntity entity;
        try {
            entity = findByProjectAndCode(project.projectId(), recordCode);
        } catch (DataAccessException dbError) {
            throw translateDbError(dbError);
        }
        if (entity == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "未找到改造记录：" + recordCode);
        }
        LiveProjectFacts liveFacts = loadLiveProjectFacts(
                project, collectBusinessMethodNames(List.of(entity)), hasPageRelatedAssets(List.of(entity)));
        Map<String, Object> view = buildRecordView(entity, project, liveFacts, true);
        view.put("project", project.toMap());
        return view;
    }

    private boolean matchesFilters(ProjectRetrofitRecordEntity row, Map<String, Object> view, ListQuery query) {
        if (StringUtils.hasText(query.stage())
                && !query.stage().trim().equalsIgnoreCase(row.getStage())) {
            return false;
        }
        if (StringUtils.hasText(query.toolKind())
                && !query.toolKind().trim().equalsIgnoreCase(row.getToolKind())) {
            return false;
        }
        if (StringUtils.hasText(query.deliveryStatus())) {
            String filter = query.deliveryStatus().trim().toUpperCase(Locale.ROOT);
            String actual = String.valueOf(view.get("deliveryStatus"));
            if ("ACTION_REQUIRED".equals(filter)) {
                if (!(DELIVERY_WAITING_SYNC.equals(actual)
                        || DELIVERY_PENDING_REVIEW.equals(actual)
                        || DELIVERY_READY_TO_OPEN.equals(actual))) {
                    return false;
                }
            } else if (!filter.equals(actual)) {
                return false;
            }
        }
        if (StringUtils.hasText(query.keyword())) {
            String kw = query.keyword().trim().toLowerCase(Locale.ROOT);
            boolean hit = containsIgnoreCase(row.getTitle(), kw)
                    || containsIgnoreCase(row.getObjective(), kw)
                    || containsIgnoreCase(row.getPlanSummary(), kw)
                    || containsIgnoreCase(row.getCreatedBy(), kw)
                    || containsIgnoreCase(row.getToolKind(), kw)
                    || containsIgnoreCase(row.getToolLabel(), kw)
                    || containsIgnoreCase(row.getRecordCode(), kw)
                    || containsIgnoreCase(row.getDetailJson(), kw)
                    || containsIgnoreCase(row.getReviewerNote(), kw);
            return hit;
        }
        return true;
    }

    private static boolean containsIgnoreCase(String text, String needleLower) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(needleLower);
    }

    private ProjectRetrofitRecordEntity insertNewRecord(
            ProjectMeta project,
            String username,
            String title,
            String objective,
            String stage,
            String mode,
            String planSummary,
            UpsertCommand command,
            ConnectionMeta connMeta,
            Long connectionId,
            String clientKey,
            String keyHash,
            LocalDateTime now,
            Long ownerId) {
        ObjectNode normalizedDetail = normalizeDetail(objectMapper, stage, mode,
                command.capabilities(), command.excludedItems(), command.relatedAssets(),
                command.changedFiles(), command.gitBranch(), command.gitCommit(), command.tests(),
                null);
        ProjectRetrofitRecordEntity entity = new ProjectRetrofitRecordEntity();
        entity.setRecordCode(generateRecordCode());
        entity.setProjectId(project.projectId());
        entity.setProjectCode(project.projectCode());
        entity.setTitle(title);
        entity.setObjective(objective);
        entity.setStage(stage);
        entity.setMode(mode);
        entity.setPlanSummary(planSummary);
        entity.setDetailJson(normalizedDetail.toString());
        entity.setToolKind(connMeta.toolKind());
        entity.setToolLabel(connMeta.toolLabel());
        entity.setConnectionId(connectionId);
        entity.setClientRecordKey(clientKey);
        entity.setClientKeyHash(keyHash);
        entity.setRevision(1);
        entity.setArchived(false);
        entity.setCreatedBy(username);
        entity.setUpdatedBy(username);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        try {
            if (attribution == null) recordMapper.insert(entity);
            else attribution.retrofit(entity.getRecordCode(), project.projectId(), project.projectCode(), ownerId, now,
                    () -> recordMapper.insert(entity));
        } catch (DuplicateKeyException race) {
            if (keyHash != null) {
                ProjectRetrofitRecordEntity winner = findByClientKeyHash(keyHash);
                if (winner != null) {
                    return winner;
                }
            }
            throw race;
        }
        return entity;
    }

    private Map<String, Object> executeAndPersistSdkSync(long projectId, ProjectRetrofitRecordEntity entity) {
        Map<String, Object> syncOutcome = triggerSdkSyncRaw(projectId);
        try {
            JsonNode current = parseDetail(entity.getDetailJson());
            ObjectNode mutable = current.isObject() ? ((ObjectNode) current).deepCopy() : objectMapper.createObjectNode();
            mutable.set("lastSdkSync", objectMapper.valueToTree(syncOutcome));
            entity.setDetailJson(mutable.toString());
            entity.setUpdatedAt(LocalDateTime.now());
            recordMapper.updateById(entity);
        } catch (DataAccessException ignored) {
            // Sync outcome is still returned directly to the caller even if metadata persistence fails.
        }
        return syncOutcome;
    }

    private Map<String, Object> triggerSdkSyncRaw(long projectId) {
        Map<String, Object> outcome = new LinkedHashMap<>();
        outcome.put("syncedAt", LocalDateTime.now().toString());
        try {
            Map<String, Object> reply = capabilityClient.triggerSdkSync(projectId);
            outcome.put("status", "PASS");
            outcome.put("message", "已触发签名 SDK 同步，请核对最新能力状态");
            if (reply != null) {
                outcome.put("detail", reply);
            }
        } catch (FeignException ex) {
            outcome.put("status", "FAIL");
            outcome.put("httpStatus", ex.status());
            outcome.put("message", "SDK 同步未成功（状态码 " + ex.status() + "），请确认业务服务已用新代码启动且实例心跳在线");
        } catch (RuntimeException ex) {
            outcome.put("status", "FAIL");
            outcome.put("message", "SDK 同步调用失败：" + (ex.getMessage() == null ? "请检查能力服务与业务实例状态" : ex.getMessage()));
        }
        return outcome;
    }

    private Map<String, Object> buildRecordView(ProjectRetrofitRecordEntity entity,
                                                ProjectMeta project,
                                                LiveProjectFacts liveFacts,
                                                boolean includeFullDetails) {
        JsonNode detail = parseDetail(entity.getDetailJson());
        List<Map<String, Object>> enrichedCapabilities = new ArrayList<>();

        int totalCaps = 0;
        int readCount = 0;
        int writeCount = 0;
        int irreversibleCount = 0;
        int syncedCount = 0;
        int pendingReviewCount = 0;
        int acceptedCount = 0;
        int disabledCount = 0;
        int publishedCount = 0;
        int mismatchCount = 0;
        int riskDowngradeCount = 0;

        for (JsonNode cap : detail.path("capabilities")) {
            if (cap == null || !cap.isObject()) continue;
            totalCaps++;
            String name = text(cap.get("name"));
            String kind = textOrDefault(cap.get("kind"), KIND_BUSINESS_METHOD);
            String reportedSideEffect = textOrDefault(cap.get("sideEffect"), "READ");

            if ("IRREVERSIBLE".equals(reportedSideEffect)) irreversibleCount++;
            else if ("WRITE".equals(reportedSideEffect)) writeCount++;
            else readCount++;

            LiveCapResolution live = resolveCapabilityTruth(project, liveFacts, kind, name, reportedSideEffect);
            if (!"NOT_SYNCED".equals(live.state()) && !"UNKNOWN".equals(live.state())) {
                syncedCount++;
            }
            if ("PENDING_REVIEW".equals(live.state())) pendingReviewCount++;
            if ("ACCEPTED".equals(live.state())) acceptedCount++;
            if ("DISABLED".equals(live.state())) disabledCount++;
            if (!live.publishedMcps().isEmpty()) publishedCount++;
            if (live.contractMismatch()) mismatchCount++;
            if (live.riskDowngrade()) riskDowngradeCount++;

            if (includeFullDetails) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("name", name);
                row.put("kind", kind);
                row.put("title", text(cap.get("title")));
                row.put("description", nullableText(cap.get("description")));
                row.put("sideEffect", reportedSideEffect);
                row.put("businessIdentityRequired",
                        cap.has("businessIdentityRequired") && !cap.get("businessIdentityRequired").isNull()
                                ? cap.get("businessIdentityRequired").asBoolean() : null);
                row.put("sourceFile", nullableText(cap.get("sourceFile")));
                row.put("symbol", nullableText(cap.get("symbol")));
                row.put("httpMethod", nullableText(cap.get("httpMethod")));
                row.put("path", nullableText(cap.get("path")));
                row.put("designNote", nullableText(cap.get("designNote")));
                row.put("risk", nullableText(cap.get("risk")));

                row.put("platformState", live.state());
                row.put("actualTitle", live.actualTitle());
                row.put("actualSideEffect", live.actualSideEffect());
                row.put("qualifiedName", live.qualifiedName());
                row.put("catalogToolName", live.catalogToolName());
                row.put("contractMismatch", live.contractMismatch());
                row.put("riskDowngrade", live.riskDowngrade());
                row.put("mismatchMessage", live.mismatchMessage());
                row.put("publishedMcps", live.publishedMcps());
                enrichedCapabilities.add(row);
            }
        }

        List<Map<String, Object>> enrichedRelatedAssets = new ArrayList<>();
        int totalPageAssets = 0;
        int syncedPageAssets = 0;
        int pendingReviewPageAssets = 0;
        int disabledPageAssets = 0;
        int verifiedPageAssets = 0;
        for (JsonNode asset : detail.path("relatedAssets")) {
            if (asset == null || !asset.isObject()) continue;
            String kind = textOrDefault(asset.get("kind"), "OTHER");
            String key = text(asset.get("key"));
            Map<String, Object> assetRow = new LinkedHashMap<>();
            assetRow.put("kind", kind);
            assetRow.put("key", key);
            assetRow.put("title", nullableText(asset.get("title")));
            assetRow.put("note", nullableText(asset.get("note")));
            if ("EMBED_PAGE".equals(kind) || "PAGE_ACTION".equals(kind)) {
                totalPageAssets++;
                LivePageAssetResolution pageLive = resolvePageAssetTruth(liveFacts.activePages(), kind, key);
                if (!"NOT_SYNCED".equals(pageLive.state())) {
                    syncedPageAssets++;
                }
                if ("PENDING_REVIEW".equals(pageLive.state())) {
                    pendingReviewPageAssets++;
                }
                if ("DISABLED".equals(pageLive.state())) {
                    disabledPageAssets++;
                }
                if ("VERIFIED".equals(pageLive.state())) {
                    verifiedPageAssets++;
                }
                assetRow.put("platformState", pageLive.state());
                assetRow.put("actualTitle", pageLive.actualTitle());
                assetRow.put("matchedPageId", pageLive.pageId());
                assetRow.put("matchedPageKey", pageLive.pageKey());
                assetRow.put("matchedActionKey", pageLive.actionKey());
                assetRow.put("reviewStatus", pageLive.reviewStatus());
                assetRow.put("verificationState", pageLive.verificationState());
            }
            if (includeFullDetails) {
                enrichedRelatedAssets.add(assetRow);
            }
        }

        String deliveryStatus = deriveDeliveryStatus(entity.getStage(), totalCaps, syncedCount,
                pendingReviewCount, acceptedCount, disabledCount, publishedCount, riskDowngradeCount,
                totalPageAssets, syncedPageAssets, pendingReviewPageAssets, disabledPageAssets, verifiedPageAssets);

        List<String> changedFiles = jsonStringList(detail.get("changedFiles"));
        JsonNode excludedNode = detail.path("excludedItems");
        int excludedCount = excludedNode.isArray() ? excludedNode.size() : 0;

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalCapabilities", totalCaps);
        stats.put("readCount", readCount);
        stats.put("writeCount", writeCount);
        stats.put("irreversibleCount", irreversibleCount);
        stats.put("syncedCount", syncedCount);
        stats.put("pendingReviewCount", pendingReviewCount);
        stats.put("acceptedCount", acceptedCount);
        stats.put("disabledCount", disabledCount);
        stats.put("publishedCount", publishedCount);
        stats.put("mismatchCount", mismatchCount);
        stats.put("riskDowngradeCount", riskDowngradeCount);
        stats.put("totalPageAssets", totalPageAssets);
        stats.put("syncedPageAssets", syncedPageAssets);
        stats.put("pendingReviewPageAssets", pendingReviewPageAssets);
        stats.put("verifiedPageAssets", verifiedPageAssets);
        stats.put("excludedCount", excludedCount);
        stats.put("changedFileCount", changedFiles.size());

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("recordCode", entity.getRecordCode());
        view.put("projectId", entity.getProjectId());
        view.put("projectCode", entity.getProjectCode());
        view.put("title", entity.getTitle());
        view.put("objective", entity.getObjective());
        view.put("stage", entity.getStage());
        view.put("mode", entity.getMode());
        view.put("deliveryStatus", deliveryStatus);
        view.put("hasContractMismatch", mismatchCount > 0);
        view.put("hasRiskDowngrade", riskDowngradeCount > 0);
        view.put("planSummary", entity.getPlanSummary());
        view.put("toolKind", entity.getToolKind());
        view.put("toolLabel", entity.getToolLabel());
        view.put("revision", entity.getRevision() == null ? 1 : entity.getRevision());
        view.put("reviewerNote", entity.getReviewerNote());
        view.put("reviewerUpdatedBy", entity.getReviewerUpdatedBy());
        view.put("reviewerUpdatedAt", formatTime(entity.getReviewerUpdatedAt()));
        view.put("archived", Boolean.TRUE.equals(entity.getArchived()));
        view.put("archivedBy", entity.getArchivedBy());
        view.put("archivedAt", formatTime(entity.getArchivedAt()));
        view.put("createdBy", entity.getCreatedBy());
        view.put("updatedBy", entity.getUpdatedBy());
        view.put("createdAt", formatTime(entity.getCreatedAt()));
        view.put("updatedAt", formatTime(entity.getUpdatedAt()));
        view.put("stats", stats);

        if (includeFullDetails) {
            view.put("capabilities", enrichedCapabilities);
            view.put("excludedItems", toList(detail.get("excludedItems")));
            view.put("relatedAssets", enrichedRelatedAssets);
            view.put("changedFiles", changedFiles);
            view.put("gitBranch", nullableText(detail.get("gitBranch")));
            view.put("gitCommit", nullableText(detail.get("gitCommit")));
            view.put("tests", toList(detail.get("tests")));
            view.put("lastSdkSync", detail.has("lastSdkSync") && detail.get("lastSdkSync").isObject()
                    ? objectMapper.convertValue(detail.get("lastSdkSync"), Map.class) : null);
            view.put("nextAction", computeNextAction(project, entity.getMode(), deliveryStatus,
                    totalCaps - syncedCount, pendingReviewCount, riskDowngradeCount, acceptedCount - publishedCount,
                    totalCaps, totalPageAssets, totalPageAssets - syncedPageAssets, pendingReviewPageAssets,
                    syncedPageAssets - disabledPageAssets - verifiedPageAssets));
        }
        return view;
    }

    static String deriveDeliveryStatus(String stage,
                                       int totalCaps,
                                       int syncedCount,
                                       int pendingReviewCount,
                                       int acceptedCount,
                                       int disabledCount,
                                       int publishedCount,
                                       int riskDowngradeCount,
                                       int totalPageAssets,
                                       int syncedPageAssets,
                                       int pendingReviewPageAssets,
                                       int disabledPageAssets,
                                       int verifiedPageAssets) {
        if (STAGE_PLANNED.equals(stage) || (totalCaps == 0 && totalPageAssets == 0)) {
            return DELIVERY_PLAN_ONLY;
        }
        if (syncedCount < totalCaps || syncedPageAssets < totalPageAssets) {
            return DELIVERY_WAITING_SYNC;
        }
        if (pendingReviewCount > 0 || riskDowngradeCount > 0 || pendingReviewPageAssets > 0) {
            return DELIVERY_PENDING_REVIEW;
        }
        if (totalCaps > 0 && disabledCount == totalCaps && (totalPageAssets == 0 || disabledPageAssets == totalPageAssets)) {
            return DELIVERY_DISABLED;
        }
        if (totalCaps == 0) {
            if (disabledPageAssets == totalPageAssets) {
                return DELIVERY_DISABLED;
            }
            int activePages = totalPageAssets - disabledPageAssets;
            return activePages > 0 && verifiedPageAssets >= activePages ? DELIVERY_LIVE : DELIVERY_READY_TO_OPEN;
        }
        if (acceptedCount > 0 && publishedCount >= acceptedCount
                && (totalPageAssets == 0 || verifiedPageAssets >= (totalPageAssets - disabledPageAssets))) {
            return DELIVERY_LIVE;
        }
        return DELIVERY_READY_TO_OPEN;
    }

    private Map<String, Object> computeNextAction(ProjectMeta project,
                                                  String mode,
                                                  String deliveryStatus,
                                                  int unsyncedCount,
                                                  int pendingReviewCount,
                                                  int riskDowngradeCount,
                                                  int unpublishedAcceptedCount,
                                                  int totalCaps,
                                                  int totalPageAssets,
                                                  int unsyncedPageAssets,
                                                  int pendingReviewPageAssets,
                                                  int unverifiedPageAssets) {
        Map<String, Object> action = new LinkedHashMap<>();
        switch (deliveryStatus) {
            case DELIVERY_PLAN_ONLY -> {
                action.put("kind", "IMPLEMENT_IN_AI");
                action.put("tone", "info");
                action.put("message", "当前为方案评估记录。确认方案后，可在 AI 编程工具中引用该记录编号实施代码改造并更新汇报。");
            }
            case DELIVERY_WAITING_SYNC -> {
                if (unsyncedCount == 0 && unsyncedPageAssets > 0) {
                    action.put("kind", "REVIEW_PAGES");
                    action.put("tone", "warning");
                    action.put("message", "有 " + unsyncedPageAssets + " 项前端页面或动作尚未上报到平台目录，请启动业务前端或在「页面管理」核对登记。");
                } else if (MODE_OPENAPI.equals(mode) && !project.sdkBacked()) {
                    action.put("kind", "IMPORT_HTTP_API");
                    action.put("tone", "warning");
                    action.put("message", "有 " + unsyncedCount + " 项 HTTP API 尚未在平台目录中找到，请前往「业务能力 → HTTP API」导入并接纳。");
                } else {
                    action.put("kind", "TRIGGER_SDK_SYNC");
                    action.put("tone", "warning");
                    action.put("message", "有 " + unsyncedCount + " 项业务能力尚未同步到平台。请确认业务服务已用新代码重启（实例状态："
                            + (project.instanceOnline() ? "在线" : "未在线") + "），再触发 SDK 同步。");
                }
            }
            case DELIVERY_PENDING_REVIEW -> {
                if (riskDowngradeCount > 0) {
                    action.put("kind", "FIX_CONTRACT_MISMATCH");
                    action.put("tone", "error");
                    action.put("message", "检测到 " + riskDowngradeCount + " 项能力的平台实际读写级别低于 AI 汇报预期（可能漏标写操作/不可逆声明），请修正代码或核对契约后再开放。");
                } else if (pendingReviewCount == 0 && pendingReviewPageAssets > 0) {
                    action.put("kind", "REVIEW_PAGES");
                    action.put("tone", "warning");
                    action.put("message", "有 " + pendingReviewPageAssets + " 项前端页面动作等待审核操作效果，请前往「页面管理」核对效果声明。");
                } else {
                    action.put("kind", "REVIEW_CAPABILITIES");
                    action.put("tone", "warning");
                    action.put("message", "有 " + pendingReviewCount + " 项新增或变更能力等待人工核对接纳"
                            + (pendingReviewPageAssets > 0 ? "（另有 " + pendingReviewPageAssets + " 项页面动作待审核）" : "")
                            + "，核对无误后即可开放给员工。");
                }
            }
            case DELIVERY_READY_TO_OPEN -> {
                if (totalCaps == 0 || (unpublishedAcceptedCount <= 0 && unverifiedPageAssets > 0)) {
                    action.put("kind", "VERIFY_PAGES");
                    action.put("tone", "info");
                    action.put("message", "涉及页面动作已完成效果审核（共 " + Math.max(unverifiedPageAssets, 1) + " 项待真实验证），可在「页面管理」打开真实页面调试验证。");
                } else {
                    action.put("kind", "PUBLISH_TO_MCP");
                    action.put("tone", "info");
                    action.put("message", "能力已全部核对接纳（共 " + unpublishedAcceptedCount + " 项待开放），可直接在下方加入员工 MCP 服务并发布新版本，或前往编排 Workflow。");
                }
            }
            case DELIVERY_LIVE -> {
                action.put("kind", "NONE");
                action.put("tone", "success");
                action.put("message", totalCaps > 0 && totalPageAssets > 0
                        ? "本次改造声明的业务能力已开放，前端页面动作也已全部完成审核与真实验证。"
                        : totalCaps == 0
                        ? "本次改造涉及的前端页面与动作已全部完成审核与真实验证。"
                        : "本次改造声明的能力已全部核对接纳并发布到员工 MCP 服务。");
            }
            default -> {
                action.put("kind", "NONE");
                action.put("tone", "neutral");
                action.put("message", "当前记录涉及的资源均处于停用状态。");
            }
        }
        return action;
    }

    private String buildAiNextStepMessage(ProjectMeta project, Map<String, Object> recordView, Map<String, Object> sdkSyncOutcome) {
        String code = String.valueOf(recordView.get("recordCode"));
        String status = String.valueOf(recordView.get("deliveryStatus"));
        boolean hasDowngrade = Boolean.TRUE.equals(recordView.get("hasRiskDowngrade"));
        String syncHint = sdkSyncOutcome != null && "FAIL".equals(sdkSyncOutcome.get("status"))
                ? "（注意：" + sdkSyncOutcome.get("message") + "）" : "";
        if (hasDowngrade) {
            return "改造记录 " + code + " 已保存，但平台核对发现实际同步的读写级别低于汇报预期，请检查代码的 sideEffect 声明并重新同步后再更新记录。" + syncHint;
        }
        return switch (status) {
            case DELIVERY_PLAN_ONLY -> "评估方案已存档（记录编号：" + code + "）。后续实施代码改造后，可传入同一 recordCode 将 stage 更新为 IMPLEMENTED。";
            case DELIVERY_WAITING_SYNC -> "改造记录已存档（编号：" + code + "），当前部分能力尚未同步到平台。" + syncHint
                    + (project.sdkBacked()
                    ? "请确认业务服务已用新代码启动且心跳在线，然后在 ReachAI「AI 改造记录」页点「触发 SDK 同步」（或再次调用本工具设 triggerSdkSync=true）。"
                    : "请引导开发者在 ReachAI「业务能力 → HTTP API」完成接口导入。");
            case DELIVERY_PENDING_REVIEW -> "改造记录已存档且能力已同步到平台（编号：" + code + "）。请告知开发者前往项目「AI 改造记录」核对接纳新能力，并一键发布给员工 AI 工具。";
            case DELIVERY_READY_TO_OPEN -> "改造记录已存档（编号：" + code + "），涉及能力均已接纳，可在「AI 改造记录」页面一键加入员工 MCP 服务发布或编排 Workflow。";
            case DELIVERY_LIVE -> "改造记录已存档（编号：" + code + "），涉及能力均已接纳并开放至员工 MCP 服务。";
            default -> "改造记录已存档（编号：" + code + "）。";
        };
    }

    private LiveCapResolution resolveCapabilityTruth(ProjectMeta project,
                                                     LiveProjectFacts facts,
                                                     String kind,
                                                     String name,
                                                     String reportedSideEffect) {
        String state = "NOT_SYNCED";
        String actualTitle = null;
        String actualSideEffect = null;
        String qualifiedName = null;
        Map<String, Object> catalogTool = null;
        String catalogToolName = null;

        if (KIND_HTTP_API.equals(kind)) {
            Map<String, Object> tool = findHttpApiTool(facts.projectTools(), project.projectCode(), name);
            catalogTool = tool;
            if (tool != null) {
                String status = stringVal(tool.get("status"));
                state = "ACTIVE".equalsIgnoreCase(status) ? "ACCEPTED"
                        : ("PENDING_REVIEW".equalsIgnoreCase(status) ? "PENDING_REVIEW" : "DISABLED");
                actualTitle = stringVal(tool.get("title"));
                actualSideEffect = ownerSideEffect(stringVal(tool.get("sideEffect")));
                qualifiedName = stringVal(tool.get("qualifiedName"));
                catalogToolName = stringVal(tool.get("name"));
            }
        } else {
            Map<String, Object> bm = facts.businessMethodStates().get(name);
            if (bm != null) {
                state = firstNonBlank(bm.get("state"), "NOT_SYNCED");
                actualTitle = stringVal(bm.get("title"));
                actualSideEffect = ownerSideEffect(stringVal(bm.get("sideEffect")));
                qualifiedName = stringVal(bm.get("qualifiedName"));
            }
            catalogTool = matchBusinessMethodTool(facts.projectTools(), project.projectCode(), qualifiedName);
            if (catalogTool != null) {
                catalogToolName = stringVal(catalogTool.get("name"));
                if (bm == null || !StringUtils.hasText(stringVal(bm.get("sideEffect")))) {
                    actualSideEffect = ownerSideEffect(stringVal(catalogTool.get("sideEffect")));
                }
                if (actualTitle == null) {
                    actualTitle = stringVal(catalogTool.get("title"));
                }
            }
        }

        boolean contractMismatch = false;
        boolean riskDowngrade = false;
        String mismatchMessage = null;
        if ("ACCEPTED".equals(state) || "PENDING_REVIEW".equals(state)) {
            int reportedRank = sideEffectRank(reportedSideEffect);
            int actualRank = sideEffectRank(actualSideEffect);
            if (reportedRank == 0 || actualRank == 0) {
                contractMismatch = true;
                mismatchMessage = "无法核对能力读写级别，请检查平台契约";
                state = "PENDING_REVIEW";
            } else if (reportedRank != actualRank) {
                contractMismatch = true;
                if (actualRank < reportedRank) {
                    riskDowngrade = true;
                    mismatchMessage = "汇报为 " + sideEffectZh(reportedSideEffect)
                            + "，但平台同步契约为 " + sideEffectZh(actualSideEffect) + "（可能漏标写操作/不可逆声明）";
                } else {
                    mismatchMessage = "汇报为 " + sideEffectZh(reportedSideEffect)
                            + "，平台同步契约为更严格的 " + sideEffectZh(actualSideEffect);
                }
            }
        }

        List<Map<String, Object>> publishedMcps = List.of();
        if ("ACCEPTED".equals(state) && catalogTool != null && "ACTIVE".equals(catalogTool.get("status"))
                && StringUtils.hasText(qualifiedName) && actualSideEffect != null
                && actualSideEffect.equals(ownerSideEffect(stringVal(catalogTool.get("sideEffect"))))) {
            String hash = stringVal(catalogTool.get("contractHash"));
            if (hash != null && hash.matches("[a-f0-9]{64}")) {
                var source = new PublishedSource(KIND_HTTP_API.equals(kind) ? McpPublicationItemKind.HTTP_API
                        : McpPublicationItemKind.CAPABILITY, qualifiedName, hash, actualSideEffect);
                publishedMcps = facts.mcpBySourceRef().getOrDefault(source, List.of());
            }
        }

        return new LiveCapResolution(state, actualTitle, actualSideEffect, qualifiedName,
                catalogToolName, contractMismatch, riskDowngrade, mismatchMessage, publishedMcps);
    }

    private static String sideEffectZh(String sideEffect) {
        return switch (sideEffect == null ? "" : sideEffect) {
            case "READ" -> "只读";
            case "WRITE" -> "写操作";
            case "IRREVERSIBLE" -> "不可逆";
            default -> sideEffect;
        };
    }

    static String ownerSideEffect(String value) {
        if (value == null) return null;
        return switch (value) {
            case "READ_ONLY", "NONE", "READ" -> "READ";
            case "IDEMPOTENT_WRITE", "WRITE" -> "WRITE";
            case "IRREVERSIBLE" -> "IRREVERSIBLE";
            default -> null;
        };
    }

    private record PublishedSource(McpPublicationItemKind kind, String ref, String hash, String minimumRisk) { }

    private static Map<String, Object> findHttpApiTool(List<Map<String, Object>> tools, String projectCode, String name) {
        if (!StringUtils.hasText(name)) return null;
        var matches = tools.stream().filter(tool -> "HTTP_API".equals(tool.get("assetType"))
                && projectCode.equals(tool.get("projectCode"))
                && name.equals(tool.get("name"))).toList();
        return matches.size() == 1 ? matches.get(0) : null;
    }

    private static Map<String, Object> matchBusinessMethodTool(List<Map<String, Object>> tools,
                                                               String projectCode, String qualifiedName) {
        if (!StringUtils.hasText(qualifiedName)) return null;
        var matches = tools.stream().filter(tool -> "BUSINESS_METHOD".equals(tool.get("assetType"))
                && projectCode.equals(tool.get("projectCode"))
                && qualifiedName.equals(tool.get("qualifiedName"))).toList();
        return matches.size() == 1 ? matches.get(0) : null;
    }

    private LiveProjectFacts loadLiveProjectFacts(ProjectMeta project,
                                                  Set<String> businessMethodNames,
                                                  boolean includePages) {
        Map<String, Map<String, Object>> bmStates = new LinkedHashMap<>();
        if (!businessMethodNames.isEmpty()) {
            try {
                Map<String, Object> body = capabilityClient.getBusinessMethodStates(
                        project.projectId(), List.copyOf(businessMethodNames));
                Object items = body == null ? null : body.get("items");
                if (items instanceof List<?> list) {
                    for (Object raw : list) {
                        if (raw instanceof Map<?, ?> map) {
                            Map<String, Object> copy = toStringKeyMap(map);
                            String name = stringVal(copy.get("name"));
                            if (StringUtils.hasText(name)) {
                                bmStates.put(name, copy);
                            }
                        }
                    }
                }
            } catch (RuntimeException unavailable) {
                for (String name : businessMethodNames) {
                    bmStates.put(name, Map.of("name", name, "state", "UNKNOWN"));
                }
            }
        }

        List<Map<String, Object>> projectTools = List.of();
        try {
            List<Map<String, Object>> fetched = capabilityClient.listProjectTools(project.projectId());
            if (fetched != null) {
                projectTools = fetched;
            }
        } catch (RuntimeException ignored) {
            projectTools = List.of();
        }

        Map<PublishedSource, List<Map<String, Object>>> mcpBySourceRef = loadPublishedMcpIndex();
        List<ProjectRetrofitPageTruthPort.PageTruth> activePages = List.of();
        if (includePages && pageTruthPort != null) {
            try {
                List<ProjectRetrofitPageTruthPort.PageTruth> pages = pageTruthPort.listActivePages(project.projectCode());
                if (pages != null) {
                    activePages = pages;
                }
            } catch (RuntimeException ignored) {
                activePages = List.of();
            }
        }
        return new LiveProjectFacts(bmStates, projectTools, mcpBySourceRef, activePages);
    }

    private Map<PublishedSource, List<Map<String, Object>>> loadPublishedMcpIndex() {
        if (mcpPublicationRepository == null) return Map.of();
        Map<PublishedSource, List<Map<String, Object>>> index = new LinkedHashMap<>();
        try {
            int offset = 0;
            while (true) {
                var page = mcpPublicationRepository.findPage(null, "PUBLISHED", 200, offset);
                if (page == null || page.items().isEmpty()) break;
                var revisions = new LinkedHashMap<Long, McpPublicationRevision>();
                mcpPublicationRepository.currentRevisions(page.items().stream()
                        .filter(pub -> pub.id() != null && pub.currentRevisionId() != null)
                        .map(McpPublication::id).toList()).forEach(rev -> revisions.put(rev.publicationId(), rev));
                for (McpPublication pub : page.items()) {
                    McpPublicationRevision revision = revisions.get(pub.id());
                    if (revision == null || pub.currentRevisionId() == null || !pub.currentRevisionId().equals(revision.id())) continue;
                    Map<String, Object> ref = Map.of("id", pub.id(), "name", pub.name());
                    for (McpToolProjection tool : revision.tools()) {
                        if (!tool.hasTrustedRiskContract() || !StringUtils.hasText(tool.sourceRef())
                                || tool.capabilityContractHash() == null
                                || (tool.sourceKind() != McpPublicationItemKind.CAPABILITY
                                && tool.sourceKind() != McpPublicationItemKind.HTTP_API)) continue;
                        var key = new PublishedSource(tool.sourceKind(), tool.sourceRef(),
                                tool.capabilityContractHash(), tool.minimumRiskLevel());
                        var matches = index.computeIfAbsent(key, ignored -> new ArrayList<>());
                        if (!matches.contains(ref)) matches.add(ref);
                    }
                }
                offset += page.items().size();
                if (offset >= page.total()) break;
            }
            return index;
        } catch (RuntimeException unavailable) {
            return Map.of();
        }
    }

    private boolean hasPageRelatedAssets(Collection<ProjectRetrofitRecordEntity> records) {
        for (ProjectRetrofitRecordEntity row : records) {
            JsonNode detail = parseDetail(row.getDetailJson());
            for (JsonNode asset : detail.path("relatedAssets")) {
                String kind = text(asset.get("kind"));
                if ("EMBED_PAGE".equalsIgnoreCase(kind)
                        || "PAGE_ACTION".equalsIgnoreCase(kind)) {
                    return true;
                }
            }
        }
        return false;
    }

    private LivePageAssetResolution resolvePageAssetTruth(
            List<ProjectRetrofitPageTruthPort.PageTruth> pages,
            String kind,
            String key) {
        if (!StringUtils.hasText(key) || pages == null || pages.isEmpty()) {
            return LivePageAssetResolution.notSynced();
        }
        String trimmed = key.trim();
        if ("EMBED_PAGE".equals(kind)) {
            ProjectRetrofitPageTruthPort.PageTruth matched = null;
            for (ProjectRetrofitPageTruthPort.PageTruth page : pages) {
                if (trimmed.equals(page.pageKey()) || (StringUtils.hasText(page.routePattern()) && trimmed.equals(page.routePattern()))) {
                    matched = page;
                    break;
                }
            }
            if (matched == null) {
                return LivePageAssetResolution.notSynced();
            }
            List<ProjectRetrofitPageTruthPort.ActionTruth> activeActions = matched.actions() == null ? List.of()
                    : matched.actions().stream().filter(a -> "ACTIVE".equalsIgnoreCase(a.status())).toList();
            if (activeActions.isEmpty()) {
                return new LivePageAssetResolution("DISCOVERED", matched.title(), matched.pageId(),
                        matched.pageKey(), null, null, null);
            }
            boolean anyUnapproved = activeActions.stream().anyMatch(a -> !"APPROVED".equalsIgnoreCase(a.reviewStatus()));
            if (anyUnapproved) {
                return new LivePageAssetResolution("PENDING_REVIEW", matched.title(), matched.pageId(),
                        matched.pageKey(), null, "PENDING", null);
            }
            boolean allVerified = activeActions.stream().allMatch(a -> "SUCCESS".equalsIgnoreCase(a.verificationState()));
            return new LivePageAssetResolution(allVerified ? "VERIFIED" : "APPROVED", matched.title(),
                    matched.pageId(), matched.pageKey(), null, "APPROVED", allVerified ? "SUCCESS" : null);
        }

        // PAGE_ACTION: support "pageKey:actionKey", "pageKey#actionKey", "pageKey/actionKey", or unique bare "actionKey".
        String candidatePageKey = null;
        String candidateActionKey = trimmed;
        int sep = trimmed.indexOf(':');
        if (sep < 0) sep = trimmed.indexOf('#');
        if (sep < 0 && !trimmed.startsWith("/")) sep = trimmed.lastIndexOf('/');
        if (sep > 0 && sep < trimmed.length() - 1) {
            candidatePageKey = trimmed.substring(0, sep).trim();
            candidateActionKey = trimmed.substring(sep + 1).trim();
        }
        ProjectRetrofitPageTruthPort.PageTruth matchedPage = null;
        ProjectRetrofitPageTruthPort.ActionTruth matchedAction = null;
        int bareMatches = 0;
        for (ProjectRetrofitPageTruthPort.PageTruth page : pages) {
            if (candidatePageKey != null
                    && !candidatePageKey.equals(page.pageKey())
                    && !(StringUtils.hasText(page.routePattern()) && candidatePageKey.equals(page.routePattern()))) {
                continue;
            }
            if (page.actions() == null) continue;
            for (ProjectRetrofitPageTruthPort.ActionTruth action : page.actions()) {
                if (candidateActionKey.equals(action.actionKey())) {
                    matchedPage = page;
                    matchedAction = action;
                    bareMatches++;
                    if (candidatePageKey != null) break;
                }
            }
            if (candidatePageKey != null && matchedAction != null) break;
        }
        if (matchedAction == null || (candidatePageKey == null && bareMatches > 1)) {
            return LivePageAssetResolution.notSynced();
        }
        String state;
        if (!"ACTIVE".equalsIgnoreCase(matchedAction.status())) {
            state = "DISABLED";
        } else if (!"APPROVED".equalsIgnoreCase(matchedAction.reviewStatus())) {
            state = "PENDING_REVIEW";
        } else if ("SUCCESS".equalsIgnoreCase(matchedAction.verificationState())) {
            state = "VERIFIED";
        } else {
            state = "APPROVED";
        }
        return new LivePageAssetResolution(
                state,
                matchedAction.title(),
                matchedPage.pageId(),
                matchedPage.pageKey(),
                matchedAction.actionKey(),
                matchedAction.reviewStatus(),
                matchedAction.verificationState());
    }

    private Set<String> collectBusinessMethodNames(Collection<ProjectRetrofitRecordEntity> records) {
        Set<String> names = new LinkedHashSet<>();
        for (ProjectRetrofitRecordEntity row : records) {
            JsonNode detail = parseDetail(row.getDetailJson());
            for (JsonNode cap : detail.path("capabilities")) {
                String kind = textOrDefault(cap.get("kind"), KIND_BUSINESS_METHOD);
                String name = text(cap.get("name"));
                if (KIND_BUSINESS_METHOD.equals(kind) && StringUtils.hasText(name)) {
                    names.add(name);
                }
            }
        }
        return names;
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
        Long projectId = CapabilityProjectOnboardingClient.summaryProjectId(raw);
        if (projectId == null || !trimmed.equals(raw.get("projectCode"))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "没有找到项目：" + trimmed);
        }
        String name = firstNonBlank(raw.get("name"), trimmed);
        String regStatus = firstNonBlank(raw.get("sdkRegistrationStatus"), "");
        String sdkLanguage = firstNonBlank(raw.get("sdkLanguage"), "");

        Map<String, Object> readiness = Map.of();
        try {
            Map<String, Object> fetched = capabilityClient.getReadinessFacts(projectId);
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
                || StringUtils.hasText(regStatus);

        return new ProjectMeta(projectId, trimmed, name, sdkBacked,
                StringUtils.hasText(sdkLanguage) ? sdkLanguage : null, online, lastHeartbeat);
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
        String resolvedKind = resolveToolKind(actor.toolKind(), connectionLabel, clientToolHint);
        return new ConnectionMeta(resolvedKind, connectionLabel);
    }

    private ProjectRetrofitRecordEntity findByProjectAndCode(long projectId, String recordCode) {
        if (!StringUtils.hasText(recordCode)) return null;
        return recordMapper.selectOne(Wrappers.<ProjectRetrofitRecordEntity>query()
                .eq("project_id", projectId)
                .eq("record_code", recordCode.trim())
                .last("LIMIT 1"));
    }

    private ProjectRetrofitRecordEntity findByClientKeyHash(String clientKeyHash) {
        if (!StringUtils.hasText(clientKeyHash)) return null;
        return recordMapper.selectOne(Wrappers.<ProjectRetrofitRecordEntity>query()
                .eq("client_key_hash", clientKeyHash)
                .last("LIMIT 1"));
    }

    static void requireProjectPermission(PlatformAuthenticatedSession session, String projectCode, boolean write) {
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

    private JsonNode parseDetail(String rawJson) {
        if (!StringUtils.hasText(rawJson)) {
            return objectMapper.createObjectNode();
        }
        try {
            JsonNode node = objectMapper.readTree(rawJson);
            return node != null && node.isObject() ? node : objectMapper.createObjectNode();
        } catch (Exception ignored) {
            return objectMapper.createObjectNode();
        }
    }

    private List<Map<String, Object>> toList(JsonNode arrayNode) {
        if (arrayNode == null || !arrayNode.isArray()) {
            return List.of();
        }
        List<Map<String, Object>> list = new ArrayList<>(arrayNode.size());
        for (JsonNode item : arrayNode) {
            if (item != null && item.isObject()) {
                @SuppressWarnings("unchecked")
                Map<String, Object> converted = objectMapper.convertValue(item, Map.class);
                list.add(converted);
            }
        }
        return list;
    }

    private static Map<String, Object> toStringKeyMap(Map<?, ?> raw) {
        Map<String, Object> copy = new LinkedHashMap<>();
        raw.forEach((k, v) -> copy.put(String.valueOf(k), v));
        return copy;
    }

    private String generateRecordCode() {
        byte[] bytes = new byte[10];
        random.nextBytes(bytes);
        return "rf_" + HexFormat.of().formatHex(bytes);
    }

    private static ResponseStatusException translateDbError(DataAccessException error) {
        String msg = error.getMessage() == null ? "" : error.getMessage();
        if (msg.contains("control_project_retrofit_record") && (msg.contains("doesn't exist") || msg.contains("no such table"))) {
            return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "数据库尚未创建 control_project_retrofit_record 表，请按 sql/README.md 核对数据库版本和升级计划");
        }
        throw error;
    }

    private static String text(JsonNode node) {
        return node == null || node.isNull() ? "" : node.asText("").trim();
    }

    private static String nullableText(JsonNode node) {
        String val = text(node);
        return val.isEmpty() ? null : val;
    }

    private static String textOrDefault(JsonNode node, String fallback) {
        String val = text(node);
        return val.isEmpty() ? fallback : val;
    }

    private static String firstNonBlank(Object... candidates) {
        for (Object candidate : candidates) {
            if (candidate != null) {
                String str = String.valueOf(candidate).trim();
                if (!str.isEmpty() && !"null".equalsIgnoreCase(str)) {
                    return str;
                }
            }
        }
        return null;
    }

    private static String formatTime(LocalDateTime value) {
        return value == null ? null : value.withNano(0).toString();
    }

    private record ProjectMeta(long projectId, String projectCode, String projectName,
                               boolean sdkBacked, String sdkLanguage,
                               boolean instanceOnline, String lastHeartbeatAt) {
        Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("projectId", projectId);
            map.put("projectCode", projectCode);
            map.put("projectName", projectName);
            map.put("sdkBacked", sdkBacked);
            map.put("sdkLanguage", sdkLanguage);
            map.put("instanceOnline", instanceOnline);
            map.put("lastHeartbeatAt", lastHeartbeatAt);
            return map;
        }
    }

    private record ConnectionMeta(String toolKind, String toolLabel) {
    }

    private record LiveProjectFacts(
            Map<String, Map<String, Object>> businessMethodStates,
            List<Map<String, Object>> projectTools,
            Map<PublishedSource, List<Map<String, Object>>> mcpBySourceRef,
            List<ProjectRetrofitPageTruthPort.PageTruth> activePages) {
    }

    private record LivePageAssetResolution(
            String state,
            String actualTitle,
            Long pageId,
            String pageKey,
            String actionKey,
            String reviewStatus,
            String verificationState) {
        static LivePageAssetResolution notSynced() {
            return new LivePageAssetResolution("NOT_SYNCED", null, null, null, null, null, null);
        }
    }

    private record LiveCapResolution(
            String state,
            String actualTitle,
            String actualSideEffect,
            String qualifiedName,
            String catalogToolName,
            boolean contractMismatch,
            boolean riskDowngrade,
            String mismatchMessage,
            List<Map<String, Object>> publishedMcps) {
    }
}
