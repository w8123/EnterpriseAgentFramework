package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.agent.graph.BusinessReadBinding;
import com.enterprise.ai.common.workflow.WorkflowDeletionReceipts;
import com.enterprise.ai.runtime.execution.business.RuntimeBusinessReadService;
import com.enterprise.ai.runtime.execution.market.MarketBinding;
import com.enterprise.ai.runtime.execution.market.RuntimeMarketExecution;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDeletionReferences;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class RuntimeWorkflowDefinitionService {
    @org.springframework.beans.factory.annotation.Autowired
    private RuntimeBusinessReadService businessReads;


    private static final Pattern KEY_SLUG = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{1,127}");
    private static final ObjectMapper HOT_TUNE_JSON = new ObjectMapper();

    private final RuntimeWorkflowDefinitionMapper mapper;
    private final RuntimeWorkflowVersionMapper versionMapper;
    private final RuntimeWorkflowDeletionReferences workflowUsage;
    private final RuntimeWorkflowDocumentCanonicalizer documentCanonicalizer;
    private final RuntimeWorkflowResourceBindingService resourceBindingService;
    private final RuntimeWorkflowReferenceIndex referenceIndex;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private RuntimeMarketExecution market;

    public List<RuntimeWorkflowDefinitionEntity> list(Long projectId,
                                                       String projectCode,
                                                       String workflowKind,
                                                       String definitionAuthority,
                                                       String status) {
        var query = Wrappers.<RuntimeWorkflowDefinitionEntity>lambdaQuery()
                .orderByDesc(RuntimeWorkflowDefinitionEntity::getUpdatedAt);
        if (projectId != null) {
            query.eq(RuntimeWorkflowDefinitionEntity::getProjectId, projectId);
        }
        if (StringUtils.hasText(projectCode)) {
            query.eq(RuntimeWorkflowDefinitionEntity::getProjectCode, projectCode.trim());
        }
        if (StringUtils.hasText(workflowKind)) {
            query.eq(RuntimeWorkflowDefinitionEntity::getWorkflowKind,
                    WorkflowSemanticValues.normalizeWorkflowKind(workflowKind));
        }
        if (StringUtils.hasText(definitionAuthority)) {
            query.eq(RuntimeWorkflowDefinitionEntity::getDefinitionAuthority,
                    WorkflowSemanticValues.normalizeDefinitionAuthority(definitionAuthority));
        }
        if (StringUtils.hasText(status)) {
            query.eq(RuntimeWorkflowDefinitionEntity::getStatus, status.trim());
        }
        List<RuntimeWorkflowDefinitionEntity> items = mapper.selectList(query);
        var referenced = workflowUsage.referencedWorkflowIds(items.stream()
                .filter(item -> "DRAFT".equalsIgnoreCase(item.getStatus())).map(RuntimeWorkflowDefinitionEntity::getId).toList());
        for (RuntimeWorkflowDefinitionEntity item : items) item.setDeletable(
                deletableDraft(item) && !referenced.contains(item.getId()));
        return items;
    }

    public RuntimeWorkflowSearchPage search(Long projectId,
                                             String projectCode,
                                             String workflowKind,
                                             String definitionAuthority,
                                             String status,
                                             String keyword,
                                             int current,
                                             int size) {
        int safeCurrent = Math.max(current, 1);
        int safeSize = Math.min(Math.max(size, 1), 100);
        Long total = mapper.selectCount(searchQuery(
                projectId, projectCode, workflowKind, definitionAuthority, status, keyword));
        long totalCount = total == null ? 0L : total;
        if (totalCount == 0L) {
            return new RuntimeWorkflowSearchPage(List.of(), 0L, safeCurrent, safeSize);
        }
        long offset = (long) (safeCurrent - 1) * safeSize;
        List<RuntimeWorkflowDefinitionEntity> records = mapper.selectList(
                searchQuery(projectId, projectCode, workflowKind, definitionAuthority, status, keyword)
                        .orderByDesc(RuntimeWorkflowDefinitionEntity::getUpdatedAt)
                        .last("LIMIT " + offset + ", " + safeSize));
        return new RuntimeWorkflowSearchPage(records.stream().map(RuntimeWorkflowDefinitionView::fromEntity).toList(),
                totalCount, safeCurrent, safeSize);
    }

    private LambdaQueryWrapper<RuntimeWorkflowDefinitionEntity> searchQuery(Long projectId,
                                                                             String projectCode,
                                                                             String workflowKind,
                                                                             String definitionAuthority,
                                                                             String status,
                                                                             String keyword) {
        var query = Wrappers.<RuntimeWorkflowDefinitionEntity>lambdaQuery();
        if (projectId != null) {
            query.eq(RuntimeWorkflowDefinitionEntity::getProjectId, projectId);
        }
        if (StringUtils.hasText(projectCode)) {
            query.eq(RuntimeWorkflowDefinitionEntity::getProjectCode, projectCode.trim());
        }
        if (StringUtils.hasText(workflowKind)) {
            query.eq(RuntimeWorkflowDefinitionEntity::getWorkflowKind,
                    WorkflowSemanticValues.normalizeWorkflowKind(workflowKind));
        }
        if (StringUtils.hasText(definitionAuthority)) {
            query.eq(RuntimeWorkflowDefinitionEntity::getDefinitionAuthority,
                    WorkflowSemanticValues.normalizeDefinitionAuthority(definitionAuthority));
        }
        if (StringUtils.hasText(status)) {
            query.eq(RuntimeWorkflowDefinitionEntity::getStatus, status.trim());
        }
        if (StringUtils.hasText(keyword)) {
            String searchText = keyword.trim();
            query.and(nested -> nested
                    .like(RuntimeWorkflowDefinitionEntity::getName, searchText)
                    .or().like(RuntimeWorkflowDefinitionEntity::getKeySlug, searchText)
                    .or().like(RuntimeWorkflowDefinitionEntity::getDescription, searchText)
                    .or().like(RuntimeWorkflowDefinitionEntity::getProjectCode, searchText)
                    .or().like(RuntimeWorkflowDefinitionEntity::getWorkflowKind, searchText)
                    .or().like(RuntimeWorkflowDefinitionEntity::getCreationChannel, searchText));
        }
        return query;
    }

    public Optional<RuntimeWorkflowDefinitionEntity> findById(String id) {
        if (!StringUtils.hasText(id)) {
            return Optional.empty();
        }
        return Optional.ofNullable(mapper.selectById(id.trim()));
    }

    public Optional<RuntimeWorkflowDefinitionEntity> findByKeySlug(String keySlug) {
        if (!StringUtils.hasText(keySlug)) {
            return Optional.empty();
        }
        return Optional.ofNullable(mapper.selectOne(Wrappers.<RuntimeWorkflowDefinitionEntity>lambdaQuery()
                .eq(RuntimeWorkflowDefinitionEntity::getKeySlug, keySlug.trim())
                .last("LIMIT 1")));
    }

    /** Lightweight batched workflow lookup by keySlug (omits LONGTEXT graph/canvas JSON). */
    public List<WorkflowSummary> findSummariesByKeySlugs(java.util.Collection<String> keySlugs) {
        if (keySlugs == null || keySlugs.isEmpty()) return List.of();
        List<String> slugs = keySlugs.stream().filter(StringUtils::hasText).map(String::trim).distinct().toList();
        if (slugs.isEmpty()) return List.of();
        return mapper.selectList(Wrappers.<RuntimeWorkflowDefinitionEntity>lambdaQuery()
                        .select(RuntimeWorkflowDefinitionEntity::getId, RuntimeWorkflowDefinitionEntity::getProjectId,
                                RuntimeWorkflowDefinitionEntity::getKeySlug, RuntimeWorkflowDefinitionEntity::getName,
                                RuntimeWorkflowDefinitionEntity::getStatus, RuntimeWorkflowDefinitionEntity::getUpdatedAt,
                                RuntimeWorkflowDefinitionEntity::getExtraJson)
                        .in(RuntimeWorkflowDefinitionEntity::getKeySlug, slugs))
                .stream()
                .map(WorkflowSummary::from)
                .toList();
    }

    /** Lightweight batched workflow lookup by ID (omits LONGTEXT graph/canvas JSON). */
    public List<WorkflowSummary> findSummariesByIds(java.util.Collection<String> workflowIds) {
        if (workflowIds == null || workflowIds.isEmpty()) return List.of();
        List<String> ids = workflowIds.stream().filter(StringUtils::hasText).map(String::trim).distinct().toList();
        if (ids.isEmpty()) return List.of();
        return mapper.selectList(Wrappers.<RuntimeWorkflowDefinitionEntity>lambdaQuery()
                        .select(RuntimeWorkflowDefinitionEntity::getId, RuntimeWorkflowDefinitionEntity::getProjectId,
                                RuntimeWorkflowDefinitionEntity::getKeySlug, RuntimeWorkflowDefinitionEntity::getName,
                                RuntimeWorkflowDefinitionEntity::getStatus, RuntimeWorkflowDefinitionEntity::getUpdatedAt,
                                RuntimeWorkflowDefinitionEntity::getExtraJson)
                        .in(RuntimeWorkflowDefinitionEntity::getId, ids))
                .stream()
                .map(WorkflowSummary::from)
                .toList();
    }

    public record WorkflowSummary(String id, Long projectId, String keySlug, String name, String status,
                                  String revision, List<String> learnedRefs) {
        private static WorkflowSummary from(RuntimeWorkflowDefinitionEntity workflow) {
            return new WorkflowSummary(workflow.getId(), workflow.getProjectId(), workflow.getKeySlug(),
                    workflow.getName(), workflow.getStatus(),
                    workflow.getUpdatedAt() == null ? null : workflow.getUpdatedAt().toString(),
                    RuntimeWorkflowDraftOrigin.refs(workflow.getExtraJson()));
        }
    }

    @Transactional
    public RuntimeWorkflowDefinitionEntity create(RuntimeWorkflowDefinitionEntity entity) {
        if (entity == null) {
            throw new IllegalArgumentException("workflow is required");
        }
        normalizeForCreate(entity);
        validateApplicationBindings(entity, null);
        assertKeySlugAvailable(entity.getKeySlug(), null);
        try {
            mapper.insert(entity);
        } catch (DuplicateKeyException ex) {
            // The preflight check makes the common path clear; the database remains the
            // authoritative guard when two requests race to create the same key.
            throw new RuntimeWorkflowKeySlugConflictException(entity.getKeySlug());
        }
        referenceIndex.indexDraft(entity);
        return entity;
    }

    /** Recheck ownership under the same lock as the draft update. */
    @Transactional
    public RuntimeWorkflowDefinitionEntity updateUserEditable(String id, RuntimeWorkflowDefinitionEntity update,
                                                               String baseRevision) {
        RuntimeWorkflowEditingPolicy.requireUserEditable(lockForWrite(id));
        return update(id, update, baseRevision);
    }

    /**
     * Exposes the Workflow-owned resource scope to Runtime collaborators
     * without bypassing the binding service or its ACTIVE-row semantics.
     */
    public List<RuntimeWorkflowResourceBindingService.BindingView> listResourceBindings(
            String workflowId) {
        return resourceBindingService.list(workflowId);
    }

    /** Keep Studio's reviewed draft and target binding in the same locked transaction. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void ensureReviewedPageTarget(String workflowId, String pageKey) {
        RuntimeWorkflowDefinitionEntity workflow = lockForWrite(workflowId);
        RuntimeWorkflowEditingPolicy.requireUserEditable(workflow);
        if (!WorkflowSemanticValues.KIND_PAGE_ASSISTANT.equals(workflow.getWorkflowKind())) {
            throw new RuntimeWorkflowEditingException("WORKFLOW_PAGE_DRAFT_INVALID", "受限页面草稿只能用于页面助手 Workflow");
        }
        resourceBindingService.ensureReviewedTarget(workflow, pageKey);
    }

    @Transactional
    public RuntimeWorkflowDefinitionEntity update(String id,
                                                  RuntimeWorkflowDefinitionEntity update,
                                                  String baseRevision) {
        RuntimeWorkflowDefinitionEntity current = findById(id)
                .orElseThrow(() -> new IllegalArgumentException("workflow not found: " + id));
        LocalDateTime persistedRevision = current.getUpdatedAt();
        LocalDateTime expectedRevision = parseBaseRevision(baseRevision);
        assertRevision(current, baseRevision, expectedRevision);
        merge(current, update);
        if (update != null && update.getGraphSpecJson() != null) validateApplicationBindings(current, baseRevision);
        // SDK sync replaces its declaration. Missing optional values clear the prior release's draft fields.
        boolean sdkReplacement = WorkflowSemanticValues.AUTHORITY_SDK.equals(update.getDefinitionAuthority())
                && WorkflowSemanticValues.CHANNEL_SDK_SYNC.equals(update.getCreationChannel()) && update.getGraphSpecJson() != null;
        if (sdkReplacement) {
            current.setDescription(update.getDescription());
            current.setInputSchemaJson(update.getInputSchemaJson());
            current.setDefaultModelInstanceId(update.getDefaultModelInstanceId());
            current.setOutputSchemaJson(update.getOutputSchemaJson());
        }
        assertKeySlugAvailable(current.getKeySlug(), current.getId());
        current.setUpdatedAt(nextRevision(persistedRevision));
        int updated;
        try {
            var target = Wrappers.<RuntimeWorkflowDefinitionEntity>lambdaUpdate()
                    .eq(RuntimeWorkflowDefinitionEntity::getId, current.getId())
                    .eq(RuntimeWorkflowDefinitionEntity::getUpdatedAt, expectedRevision)
                    .set(sdkReplacement && current.getDescription() == null, RuntimeWorkflowDefinitionEntity::getDescription, null)
                    .set(sdkReplacement && current.getInputSchemaJson() == null, RuntimeWorkflowDefinitionEntity::getInputSchemaJson, null)
                    .set(sdkReplacement && current.getOutputSchemaJson() == null, RuntimeWorkflowDefinitionEntity::getOutputSchemaJson, null)
                    .set(sdkReplacement && current.getDefaultModelInstanceId() == null, RuntimeWorkflowDefinitionEntity::getDefaultModelInstanceId, null);
            updated = mapper.update(current, target);
        } catch (DuplicateKeyException ex) {
            throw new RuntimeWorkflowKeySlugConflictException(current.getKeySlug());
        }
        if (updated <= 0) {
            RuntimeWorkflowDefinitionEntity latest = findById(id).orElse(current);
            throw revisionConflict(id, baseRevision, latest.getUpdatedAt());
        }
        referenceIndex.indexDraft(current);
        return current;
    }

    /**
     * Applies governed non-structural parameter hot-tuning overrides to an SDK-defined Workflow while
     * keeping its code-owned skeleton, edges, tool refs, and resource bindings immutable.
     */
    @Transactional
    public RuntimeWorkflowDefinitionEntity applySdkParamOverrides(String id,
                                                                  Map<String, Map<String, Object>> overrides,
                                                                  String baseRevision) {
        RuntimeWorkflowDefinitionEntity current = lockForRelease(id, baseRevision);
        if (!WorkflowSemanticValues.AUTHORITY_SDK.equals(current.getDefinitionAuthority())) {
            throw new IllegalArgumentException("仅代码定义（SDK）的 Workflow 使用参数热调接口");
        }
        Map<String, Object> extra = RuntimeSdkWorkflowHotTuneSupport.parseExtra(current.getExtraJson(), HOT_TUNE_JSON);
        String baseGraph = extra.get(RuntimeSdkWorkflowHotTuneSupport.BASE_GRAPH_KEY) instanceof String raw && StringUtils.hasText(raw)
                ? raw
                : current.getGraphSpecJson();
        Map<String, Map<String, Object>> normalizedOverrides =
                RuntimeSdkWorkflowHotTuneSupport.normalizeOverrides(overrides);
        String mergedGraph = RuntimeSdkWorkflowHotTuneSupport.validateAndApply(baseGraph, normalizedOverrides, HOT_TUNE_JSON);
        mergedGraph = documentCanonicalizer.canonicalizeGraphSpecJson(mergedGraph);
        if (normalizedOverrides.isEmpty()) {
            extra.remove(RuntimeSdkWorkflowHotTuneSupport.EXTRA_KEY);
            extra.remove(RuntimeSdkWorkflowHotTuneSupport.BASE_GRAPH_KEY);
        } else {
            if (StringUtils.hasText(baseGraph)) {
                extra.put(RuntimeSdkWorkflowHotTuneSupport.BASE_GRAPH_KEY, baseGraph);
            }
            extra.put(RuntimeSdkWorkflowHotTuneSupport.EXTRA_KEY, normalizedOverrides);
        }
        try {
            current.setExtraJson(HOT_TUNE_JSON.writeValueAsString(extra));
        } catch (Exception ex) {
            throw new IllegalArgumentException("无法序列化 SDK 热调参数", ex);
        }
        current.setGraphSpecJson(mergedGraph);
        current.setUpdatedAt(nextRevision(current.getUpdatedAt()));
        mapper.updateById(current);
        referenceIndex.indexDraft(current);
        return current;
    }

    private void validateApplicationBindings(RuntimeWorkflowDefinitionEntity workflow, String baseRevision) {
        String graph = workflow.getGraphSpecJson();
        if (!StringUtils.hasText(graph) || (!graph.contains("marketBinding")
                && !graph.contains("businessBinding") && !graph.contains("INTERNAL_READ") && !graph.contains("\\u"))) return;
        try {
            var spec = HOT_TUNE_JSON.readValue(graph, com.enterprise.ai.agent.graph.GraphSpec.class);
            if (spec.getNodes() == null) return;
            for (var node : spec.getNodes()) {
                if (BusinessReadBinding.present(node)) {
                    if (businessReads == null || !StringUtils.hasText(baseRevision) || workflow.getProjectId() != null
                            || StringUtils.hasText(workflow.getProjectCode()) || "SDK".equals(workflow.getDefinitionAuthority())) {
                        throw new IllegalArgumentException("请先保存独立工作流，再基于最新草稿选择业务系统");
                    }
                    businessReads.verify(workflow.getId(), node);
                    continue;
                }
                if (node == null || !MarketBinding.present(node.getConfig())) continue;
                if (market == null || !StringUtils.hasText(baseRevision)
                        || workflow.getProjectId() != null || StringUtils.hasText(workflow.getProjectCode())
                        || "SDK".equals(workflow.getDefinitionAuthority())
                        || !"HTTP_REQUEST".equals(com.enterprise.ai.agent.graph.AgentGraphNodeType.normalize(node.getType()))) {
                    throw new IllegalArgumentException("请先保存独立工作流，再基于最新草稿选择市场操作");
                }
                market.requireWorkflow(workflow.getId(), node.getConfig());
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalArgumentException("请核对工作流市场操作配置");
        }
    }

    public void assertRevision(RuntimeWorkflowDefinitionEntity workflow, String baseRevision) {
        assertRevision(workflow, baseRevision, parseBaseRevision(baseRevision));
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public RuntimeWorkflowDefinitionEntity lockForWrite(String id) {
        RuntimeWorkflowDefinitionEntity workflow = mapper.selectForRelease(id);
        if (workflow == null) throw new IllegalArgumentException("workflow not found: " + id);
        return workflow;
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public RuntimeWorkflowDefinitionEntity lockForRelease(String id, String baseRevision) {
        if (!StringUtils.hasText(baseRevision)) {
            throw new IllegalArgumentException("WORKFLOW_REVISION_REQUIRED: 发布或回滚必须携带已读取的草稿修订");
        }
        RuntimeWorkflowDefinitionEntity workflow = lockForWrite(id);
        assertRevision(workflow, baseRevision);
        return workflow;
    }

    @Transactional
    public void delete(String id) {
        if (!StringUtils.hasText(id)) {
            throw new IllegalArgumentException("workflow id is required");
        }
        String workflowId = id.trim();
        RuntimeWorkflowDefinitionEntity workflow = lockForWrite(workflowId);
        if (WorkflowSemanticValues.AUTHORITY_SDK.equals(workflow.getDefinitionAuthority())) {
            throw new RuntimeWorkflowEditingException("WORKFLOW_DEFINITION_READ_ONLY", "代码维护的 Workflow 不能在平台删除");
        }
        if (!"DRAFT".equalsIgnoreCase(workflow.getStatus())) {
            throw new IllegalArgumentException("仅草稿状态的 Workflow 可删除");
        }
        if (!workflowUsage.referencedWorkflowIds(List.of(workflowId)).isEmpty()) {
            throw new IllegalArgumentException("该 Workflow 仍被 Agent 配置为 Workflow-as-Tool，请先从 Agent 配置中移除后再删除");
        }
        versionMapper.delete(Wrappers.<RuntimeWorkflowVersionEntity>lambdaQuery()
                .eq(RuntimeWorkflowVersionEntity::getWorkflowId, workflowId));
        resourceBindingService.deleteForWorkflow(workflowId);
        referenceIndex.delete(workflowId);
        if (mapper.deleteById(workflowId) <= 0) {
            throw new IllegalArgumentException("workflow not found: " + id);
        }
        // Cleanup by Control must remain recoverable even when the DELETE response is lost.
        if (mapper.recordDeletion(workflow.getId()) != 1) {
            throw new IllegalStateException("workflow deletion receipt was not recorded");
        }
    }

    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public WorkflowDeletionReceipts pendingDeletionReceipts() {
        return new WorkflowDeletionReceipts(mapper.pendingDeletionIds(WorkflowDeletionReceipts.BATCH_SIZE));
    }

    @Transactional
    public boolean acknowledgeDeletions(WorkflowDeletionReceipts receipts) {
        if (receipts == null || !receipts.validBatch()) return false;
        mapper.acknowledgeDeletions(receipts.workflowIds());
        return true;
    }

    public boolean isDeletable(String id) {
        if (!StringUtils.hasText(id)) {
            return false;
        }
        return isDeletable(mapper.selectById(id.trim()));
    }

    private boolean isDeletable(RuntimeWorkflowDefinitionEntity workflow) {
        if (workflow == null || !StringUtils.hasText(workflow.getId())) {
            return false;
        }
        return deletableDraft(workflow) && workflowUsage.referencedWorkflowIds(List.of(workflow.getId())).isEmpty();
    }

    private boolean deletableDraft(RuntimeWorkflowDefinitionEntity workflow) {
        return "DRAFT".equalsIgnoreCase(workflow.getStatus())
                && !WorkflowSemanticValues.AUTHORITY_SDK.equals(workflow.getDefinitionAuthority());
    }

    private void normalizeForCreate(RuntimeWorkflowDefinitionEntity entity) {
        if (!StringUtils.hasText(entity.getId())) {
            entity.setId(newId());
        }
        requireValidKeySlug(entity.getKeySlug());
        if (!StringUtils.hasText(entity.getName())) {
            throw new IllegalArgumentException("workflow name is required");
        }
        applySemantics(entity, null);
        canonicalizeDocuments(entity);
        if (!StringUtils.hasText(entity.getStatus())) {
            entity.setStatus("DRAFT");
        }
        LocalDateTime now = LocalDateTime.now().withNano(0);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
    }

    private void merge(RuntimeWorkflowDefinitionEntity current, RuntimeWorkflowDefinitionEntity update) {
        if (update == null) {
            return;
        }
        if (StringUtils.hasText(update.getKeySlug())) {
            requireValidKeySlug(update.getKeySlug());
            current.setKeySlug(update.getKeySlug().trim());
        }
        if (StringUtils.hasText(update.getName())) current.setName(update.getName().trim());
        if (update.getDescription() != null) current.setDescription(update.getDescription());
        if (update.getProjectId() != null) current.setProjectId(update.getProjectId());
        if (StringUtils.hasText(update.getProjectCode())) current.setProjectCode(update.getProjectCode().trim());
        if (hasSemanticInput(update)) {
            applySemantics(update, semanticsOf(current));
            current.setWorkflowKind(update.getWorkflowKind());
            current.setExecutionEngine(update.getExecutionEngine());
            current.setDefinitionAuthority(update.getDefinitionAuthority());
            current.setCreationChannel(update.getCreationChannel());
        }
        if (update.getGraphSpecJson() != null) {
            current.setGraphSpecJson(documentCanonicalizer.canonicalizeGraphSpecJson(update.getGraphSpecJson()));
        }
        if (update.getCanvasJson() != null) {
            current.setCanvasJson(documentCanonicalizer.canonicalizeCanvasJson(update.getCanvasJson()));
        }
        if (update.getInputSchemaJson() != null) current.setInputSchemaJson(update.getInputSchemaJson());
        if (update.getOutputSchemaJson() != null) current.setOutputSchemaJson(update.getOutputSchemaJson());
        if (update.getDefaultModelInstanceId() != null) current.setDefaultModelInstanceId(update.getDefaultModelInstanceId());
        if (update.getDefaultResourceConfigJson() != null) current.setDefaultResourceConfigJson(update.getDefaultResourceConfigJson());
        if (StringUtils.hasText(update.getStatus())) current.setStatus(update.getStatus().trim());
        if (update.getExtraJson() != null) current.setExtraJson(update.getExtraJson());
    }

    private void canonicalizeDocuments(RuntimeWorkflowDefinitionEntity workflow) {
        if (workflow.getGraphSpecJson() != null) {
            workflow.setGraphSpecJson(documentCanonicalizer.canonicalizeGraphSpecJson(workflow.getGraphSpecJson()));
        }
        if (workflow.getCanvasJson() != null) {
            workflow.setCanvasJson(documentCanonicalizer.canonicalizeCanvasJson(workflow.getCanvasJson()));
        }
    }

    private void applySemantics(RuntimeWorkflowDefinitionEntity workflow,
                                WorkflowSemanticValues.Resolved fallback) {
        WorkflowSemanticValues.Resolved resolved = WorkflowSemanticValues.resolve(
                workflow.getWorkflowKind(),
                workflow.getExecutionEngine(),
                workflow.getDefinitionAuthority(),
                workflow.getCreationChannel(),
                fallback);
        workflow.setWorkflowKind(resolved.workflowKind());
        workflow.setExecutionEngine(resolved.executionEngine());
        workflow.setDefinitionAuthority(resolved.definitionAuthority());
        workflow.setCreationChannel(resolved.creationChannel());
    }

    private WorkflowSemanticValues.Resolved semanticsOf(RuntimeWorkflowDefinitionEntity workflow) {
        return new WorkflowSemanticValues.Resolved(
                workflow.getWorkflowKind(),
                workflow.getExecutionEngine(),
                workflow.getDefinitionAuthority(),
                workflow.getCreationChannel());
    }

    private boolean hasSemanticInput(RuntimeWorkflowDefinitionEntity workflow) {
        return StringUtils.hasText(workflow.getWorkflowKind())
                || StringUtils.hasText(workflow.getExecutionEngine())
                || StringUtils.hasText(workflow.getDefinitionAuthority())
                || StringUtils.hasText(workflow.getCreationChannel());
    }

    void requireValidKeySlug(String keySlug) {
        if (!StringUtils.hasText(keySlug) || !KEY_SLUG.matcher(keySlug.trim()).matches()) {
            throw new IllegalArgumentException("invalid workflow keySlug: " + keySlug);
        }
    }

    private void assertKeySlugAvailable(String keySlug, String excludedWorkflowId) {
        RuntimeWorkflowDefinitionEntity existing = mapper.selectOne(
                Wrappers.<RuntimeWorkflowDefinitionEntity>lambdaQuery()
                        .eq(RuntimeWorkflowDefinitionEntity::getKeySlug, keySlug.trim())
                        .last("LIMIT 1"));
        if (existing != null && !existing.getId().equals(excludedWorkflowId)) {
            throw new RuntimeWorkflowKeySlugConflictException(keySlug.trim());
        }
    }

    private void assertRevision(RuntimeWorkflowDefinitionEntity workflow,
                                String baseRevision,
                                LocalDateTime expectedRevision) {
        LocalDateTime currentRevision = workflow == null ? null : workflow.getUpdatedAt();
        if (!expectedRevision.equals(currentRevision)) {
            throw revisionConflict(workflow == null ? null : workflow.getId(), baseRevision, currentRevision);
        }
    }

    private LocalDateTime parseBaseRevision(String baseRevision) {
        if (!StringUtils.hasText(baseRevision)) {
            throw new IllegalArgumentException("WORKFLOW_REVISION_REQUIRED: 更新工作流必须携带已读取的草稿修订");
        }
        try {
            return LocalDateTime.parse(baseRevision.trim());
        } catch (DateTimeParseException ex) {
            throw new RuntimeWorkflowRevisionFormatException(
                    "baseRevision must be an ISO-8601 workflow updatedAt value", ex);
        }
    }

    private LocalDateTime nextRevision(LocalDateTime currentRevision) {
        LocalDateTime now = LocalDateTime.now().withNano(0);
        if (currentRevision != null && !now.isAfter(currentRevision)) {
            return currentRevision.plusSeconds(1).withNano(0);
        }
        return now;
    }

    private RuntimeWorkflowRevisionConflictException revisionConflict(String workflowId,
                                                                      String baseRevision,
                                                                      LocalDateTime currentRevision) {
        return new RuntimeWorkflowRevisionConflictException(
                workflowId,
                baseRevision,
                currentRevision == null ? null : currentRevision.toString());
    }

    private String newId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }
}
