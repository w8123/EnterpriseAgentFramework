package com.enterprise.ai.capability.registry;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectMapper;
import com.enterprise.ai.agent.registry.CapabilityDiffItemEntity;
import com.enterprise.ai.agent.registry.CapabilityDiffItemMapper;
import com.enterprise.ai.agent.registry.CapabilitySnapshotEntity;
import com.enterprise.ai.agent.registry.CapabilitySnapshotMapper;
import com.enterprise.ai.agent.registry.ProjectInstanceEntity;
import com.enterprise.ai.agent.registry.RegistryContracts.CapabilityDiffItemDTO;
import com.enterprise.ai.agent.registry.RegistryContracts.CapabilityRegistration;
import com.enterprise.ai.agent.registry.RegistryContracts.CapabilityReviewRequest;
import com.enterprise.ai.agent.registry.RegistryContracts.CapabilitySnapshotDTO;
import com.enterprise.ai.agent.registry.RegistryContracts.CapabilitySyncRequest;
import com.enterprise.ai.agent.registry.RegistryContracts.CapabilitySyncResponse;
import com.enterprise.ai.agent.registry.RegistryContracts.InstanceHeartbeatRequest;
import com.enterprise.ai.agent.registry.RegistryContracts.InstanceHeartbeatResponse;
import com.enterprise.ai.agent.registry.RegistryContracts.ProjectRegisterRequest;
import com.enterprise.ai.agent.registry.RegistryContracts.RegistryProjectResponse;
import com.enterprise.ai.agent.registry.RegistrySecurityService;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class CapabilityRegistryService {

    private final ScanProjectMapper scanProjectMapper;
    private final CapabilitySnapshotMapper snapshotMapper;
    private final CapabilityDiffItemMapper diffItemMapper;
    private final RegistrySecurityService registrySecurityService;
    private final RegistryProjectRegistrationService projectRegistration;
    private final ObjectMapper objectMapper;
    private final CapabilityChangePolicy changePolicy;
    private final CapabilityChangeLifecycle changeLifecycle;
    private final CapabilityCatalogProjectionStore catalogProjectionStore;
    private final RegistryInstanceLifecycleService instanceLifecycle;
    private final CapabilitySourceIntakeService sourceIntake;
    private final CapabilityReviewEvidenceStore reviewEvidence;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RegistryProjectResponse registerProject(ProjectRegisterRequest request,
                                                   String enrollmentToken,
                                                   RegistrySecurityService.RegistrySignatureHeaders signatureHeaders) {
        return projectRegistration.registerProject(request, enrollmentToken, signatureHeaders);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public InstanceHeartbeatResponse heartbeat(String projectCode, InstanceHeartbeatRequest request,
                                               RegistrySecurityService.RegistrySignatureHeaders signatureHeaders) {
        // The heartbeat sets the instance base URL that business-method calls are routed to.
        registrySecurityService.verifyRequired(projectCode, signatureHeaders);
        ScanProjectEntity project = getProject(projectCode, true);
        String serviceCode = ServicePartitionSupport.fromMetadataMap(request == null ? null : request.metadata());
        ServicePartitionSupport.bindProjectMode(scanProjectMapper, project, serviceCode);
        return instanceLifecycle.heartbeat(project, request);
    }

    public List<ProjectInstanceEntity> listInstances(String projectCode, boolean onlineOnly) {
        return instanceLifecycle.listInstances(getProject(projectCode), onlineOnly);
    }

    @Transactional
    public void offline(String projectCode, String instanceId,
                        RegistrySecurityService.RegistrySignatureHeaders signatureHeaders) {
        registrySecurityService.verifyRequired(projectCode, signatureHeaders);
        instanceLifecycle.offline(getProject(projectCode), instanceId);
    }

    @Transactional
    public ProjectInstanceEntity updateInstanceStatus(String projectCode, String instanceId, String status) {
        return instanceLifecycle.updateInstanceStatus(getProject(projectCode), instanceId, status);
    }

    @Transactional
    public int purgeOfflineInstances(String projectCode, int minIdleMinutes) {
        return instanceLifecycle.purgeOfflineInstances(getProject(projectCode), minIdleMinutes);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CapabilitySyncResponse diff(String projectCode, CapabilitySyncRequest request) {
        return sourceIntake.diagnose(getProject(projectCode, true), request);
    }

    /** Signed Starter entry begins HTTP source observation at the required current-read isolation. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CapabilitySyncResponse syncFromProject(
            String projectCode,
            CapabilitySyncRequest request,
            RegistrySecurityService.RegistrySignatureHeaders signatureHeaders) {
        registrySecurityService.verifyRequired(projectCode, signatureHeaders);
        ScanProjectEntity project = getProject(projectCode, true);
        String serviceCode = ServicePartitionSupport.normalizeServiceCode(request == null ? null : request.serviceCode());
        ServicePartitionSupport.bindProjectMode(scanProjectMapper, project, serviceCode);
        return sourceIntake.receiveSource(project, request);
    }

    public List<CapabilitySnapshotDTO> listSnapshots(String projectCode) {
        ScanProjectEntity project = getProject(projectCode);
        // Even a WHERE expression on payload_json can put multi-MB rows into a MySQL filesort.
        // Page by ID, then check only empty method receipts for independent HTTP declarations.
        var result = new ArrayList<CapabilitySnapshotDTO>(100);
        Long before = null;
        while (result.size() < 100) {
            var page = snapshotMapper.selectList(Wrappers.<CapabilitySnapshotEntity>query()
                    .select("id", "project_id", "project_code", "sync_id", "source", "status", "received",
                            "added", "changed", "unchanged", "deleted", "created_at", "updated_at")
                    .eq("project_id", project.getId()).eq("project_code", project.getProjectCode())
                    .lt(before != null, "id", before).orderByDesc("id").last("limit 100"));
            var empty = page.stream().filter(s -> s.getReceived() == 0 && s.getDeleted() == 0)
                    .map(CapabilitySnapshotEntity::getId).collect(java.util.stream.Collectors.toSet());
            if (!empty.isEmpty()) {
                var http = snapshotMapper.selectList(Wrappers.<CapabilitySnapshotEntity>query().select("id")
                        .eq("project_id", project.getId()).eq("project_code", project.getProjectCode())
                        .in("id", empty).apply("payload_json LIKE '%\"httpApis\"%[{%'"));
                http.forEach(s -> empty.remove(s.getId()));
            }
            for (var snapshot : page) {
                if (!empty.contains(snapshot.getId())) result.add(toSnapshotDto(snapshot));
                if (result.size() == 100) break;
            }
            if (page.size() < 100) break;
            before = page.get(page.size() - 1).getId();
        }
        return List.copyOf(result);
    }

    public List<CapabilityDiffItemDTO> listDiffItems(String projectCode, Long snapshotId) {
        ScanProjectEntity project = getProject(projectCode);
        CapabilitySnapshotEntity snapshot = requireProjectSnapshot(project, snapshotId);
        List<CapabilityDiffItemEntity> items = diffItemMapper.selectList(
                Wrappers.<CapabilityDiffItemEntity>lambdaQuery()
                        .eq(CapabilityDiffItemEntity::getSnapshotId, snapshot.getId())
                        .eq(CapabilityDiffItemEntity::getProjectId, project.getId())
                        .eq(CapabilityDiffItemEntity::getProjectCode, project.getProjectCode())
                        .orderByAsc(CapabilityDiffItemEntity::getId));
        items.forEach(item -> requireDiffItemOwnership(project, snapshot, item));
        return items.stream()
                .map(this::toDiffItemDto)
                .toList();
    }

    public CapabilityChangePage listChanges(String projectCode, String state, String keyword, int current, int size,
                                             String qualifiedName, boolean includePending) {
        ScanProjectEntity project = getProject(projectCode);
        if (!Set.of("PENDING", "PROCESSED", "ALL").contains(state)) {
            throw new IllegalArgumentException("变化筛选状态无效");
        }
        var query = Wrappers.<CapabilityDiffItemEntity>lambdaQuery()
                .eq(CapabilityDiffItemEntity::getProjectId, project.getId())
                .eq(CapabilityDiffItemEntity::getIntakeMode, "SOURCE")
                .eq(qualifiedName != null, CapabilityDiffItemEntity::getQualifiedName, qualifiedName);
        if ("PENDING".equals(state)) query.eq(CapabilityDiffItemEntity::getReviewStatus, "PENDING");
        // Unchanged declarations belong to the source snapshot, not the method's decision history.
        if ("PROCESSED".equals(state)) query.notIn(CapabilityDiffItemEntity::getReviewStatus, "PENDING", "UNCHANGED");
        if (StringUtils.hasText(keyword)) query.and(filter -> filter.like(CapabilityDiffItemEntity::getName, keyword.trim())
                .or().like(CapabilityDiffItemEntity::getQualifiedName, keyword.trim())
                .or().like(CapabilityDiffItemEntity::getImpactJson, keyword.trim()));
        // Pending badges cover the whole project, independent of the history filters and page.
        var pendingQuery = Wrappers.<CapabilityDiffItemEntity>lambdaQuery()
                .eq(CapabilityDiffItemEntity::getProjectId, project.getId())
                .eq(CapabilityDiffItemEntity::getIntakeMode, "SOURCE")
                .eq(CapabilityDiffItemEntity::getReviewStatus, "PENDING");
        List<PendingMethod> pendingMethods = includePending ? diffItemMapper.selectList(pendingQuery
                .select(CapabilityDiffItemEntity::getId, CapabilityDiffItemEntity::getQualifiedName,
                        CapabilityDiffItemEntity::getName, CapabilityDiffItemEntity::getChangeType,
                        CapabilityDiffItemEntity::getFieldDiffJson, CapabilityDiffItemEntity::getImpactJson)
                .orderByDesc(CapabilityDiffItemEntity::getId)).stream().map(this::pendingMethod).toList() : null;
        long pending = includePending ? pendingMethods.size() : diffItemMapper.selectCount(pendingQuery);
        long automated = diffItemMapper.selectCount(Wrappers.<CapabilityDiffItemEntity>lambdaQuery()
                .eq(CapabilityDiffItemEntity::getProjectId, project.getId())
                .eq(CapabilityDiffItemEntity::getReviewStatus, "AUTO_APPLIED"));
        if (size == 0) {
            long total = "PENDING".equals(state) && qualifiedName == null && !StringUtils.hasText(keyword)
                    ? pending : diffItemMapper.selectCount(query);
            return new CapabilityChangePage(List.of(), total, Math.max(1, current), 0, pending, automated, pendingMethods);
        }
        query.orderByDesc(CapabilityDiffItemEntity::getId);
        var page = diffItemMapper.selectPage(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(
                Math.max(1, current), Math.min(50, Math.max(1, size))), query);
        return new CapabilityChangePage(pageItems(project.getId(), page.getRecords()),
                page.getTotal(), page.getCurrent(), page.getSize(), pending, automated, pendingMethods);
    }

    private List<CapabilityDiffItemDTO> pageItems(Long projectId, List<CapabilityDiffItemEntity> items) {
        if (items.isEmpty()) return List.of();
        var sources = changeLifecycle.sourceStates(items.stream().map(CapabilityDiffItemEntity::getQualifiedName)
                .distinct().toList());
        var candidates = items.stream().filter(this::hasRollbackState)
                .map(CapabilityDiffItemEntity::getQualifiedName).distinct().toList();
        // Look beyond the current page before offering rollback of a historical revision.
        Set<Long> latestApplied = candidates.isEmpty() ? Set.of() : diffItemMapper.selectList(
                Wrappers.<CapabilityDiffItemEntity>query().select("MAX(id) AS id")
                        .eq("project_id", projectId).in("qualified_name", candidates)
                        .in("review_status", "APPLIED", "AUTO_APPLIED").groupBy("qualified_name"))
                .stream().map(CapabilityDiffItemEntity::getId).collect(java.util.stream.Collectors.toSet());
        return items.stream().map(item -> toDiffItemDto(item, sources.get(item.getQualifiedName()),
                hasRollbackState(item) && latestApplied.contains(item.getId()))).toList();
    }

    public record CapabilityChangePage(List<CapabilityDiffItemDTO> records, long total, long current,
                                       long size, long pending, long automated,
                                       @JsonInclude(JsonInclude.Include.NON_NULL) List<PendingMethod> pendingMethods) { }

    public record PendingMethod(Long id, String qualifiedName, String name, String title,
                                String changeType, List<String> fields, String riskLevel) { }

    private PendingMethod pendingMethod(CapabilityDiffItemEntity item) {
        try {
            JsonNode candidate = StringUtils.hasText(item.getImpactJson())
                    ? objectMapper.readTree(item.getImpactJson()).path("candidate")
                    : objectMapper.missingNode();
            String riskLevel = switch (candidate.path("sideEffect").asText("")) {
                case "READ_ONLY", "READ", "NONE" -> "READ";
                case "WRITE", "IDEMPOTENT_WRITE" -> "WRITE";
                case "IRREVERSIBLE" -> "IRREVERSIBLE";
                default -> "UNKNOWN";
            };
            List<String> fields = new ArrayList<>();
            if (StringUtils.hasText(item.getFieldDiffJson())) {
                for (JsonNode diff : objectMapper.readTree(item.getFieldDiffJson())) {
                    String field = diff.path("field").textValue();
                    if (StringUtils.hasText(field)) fields.add(field);
                }
            }
            return new PendingMethod(item.getId(), item.getQualifiedName(), item.getName(),
                    candidate.path("title").asText(item.getName()), item.getChangeType(), fields, riskLevel);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("业务方法变更摘要无法读取", invalid);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CapabilityDiffItemDTO reviewDiffItem(String projectCode,
                                                Long diffItemId,
                                                CapabilityReviewRequest request) {
        ScanProjectEntity project = getProject(projectCode, true);
        CapabilityDiffItemEntity item = requireProjectDiffItem(project, diffItemId);
        CapabilitySnapshotEntity snapshot = requireProjectSnapshot(project, item.getSnapshotId());
        requireDiffItemOwnership(project, snapshot, item);
        if (request == null || !StringUtils.hasText(request.action())) {
            throw new IllegalArgumentException("评审动作不能为空");
        }
        String action = request.action().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("APPLY", "IGNORE").contains(action)) {
            throw new IllegalArgumentException("不支持的评审动作: " + action);
        }
        if (!"PENDING".equalsIgnoreCase(item.getReviewStatus())) {
            throw new IllegalArgumentException("只有待评审的差异项可以应用或忽略");
        }
        changeLifecycle.assertCurrent(item);
        if (!"IGNORE".equals(action)) {
            catalogProjectionStore.assertCatalogStateUnchanged(project, item);
            if ("DELETED".equalsIgnoreCase(item.getChangeType())) {
                catalogProjectionStore.markCatalogRowRemoved(project, item);
                // The caller receives a one-shot acknowledgement. No persisted decision may restore the method.
                item.setReviewStatus("APPLIED");
                item.setReviewNote(request == null ? null : request.note());
                reviewEvidence.refreshSnapshotReviewStatus(requireProjectSnapshot(project, item.getSnapshotId()));
                return toDiffItemDto(item, null, false);
            }
            CapabilityRegistration registration = findRegistration(snapshot, item.getQualifiedName());
            if (registration == null) {
                throw new IllegalArgumentException("快照中找不到能力: " + item.getQualifiedName());
            }
            catalogProjectionStore.applySdkCapabilityCatalogRow(project, registration, item);
            changeLifecycle.updateAccepted(item.getQualifiedName(), changePolicy.contractHash(registration));
            item.setReviewStatus("APPLIED");
            item.setReviewNote(request == null ? null : request.note());
            item.setUpdatedAt(LocalDateTime.now());
            diffItemMapper.updateById(item);
            reviewEvidence.recordReviewDecision(snapshot.getId(), item.getId(), item.getSyncId(), project, item.getQualifiedName(),
                    "APPLY", "SUCCESS", defaultString(request == null ? null : request.operator(), "system"),
                    request == null ? null : request.note());
            reviewEvidence.refreshSnapshotReviewStatus(snapshot);
            return toDiffItemDto(item);
        }
        String operator = defaultString(request == null ? null : request.operator(), "system");
        String note = request == null ? null : request.note();
        item.setReviewStatus("IGNORED");
        item.setReviewNote(note);
        item.setUpdatedAt(LocalDateTime.now());
        diffItemMapper.updateById(item);
        reviewEvidence.recordReviewDecision(snapshot.getId(), item.getId(), item.getSyncId(), project, item.getQualifiedName(),
                "IGNORE", "SUCCESS", operator, note);
        reviewEvidence.refreshSnapshotReviewStatus(snapshot);
        return toDiffItemDto(item);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CapabilityDiffItemDTO rollbackDiffItem(String projectCode,
                                                  Long diffItemId,
                                                  CapabilityReviewRequest request) {
        ScanProjectEntity project = getProject(projectCode, true);
        CapabilityDiffItemEntity item = requireProjectDiffItem(project, diffItemId);
        CapabilitySnapshotEntity snapshot = requireProjectSnapshot(project, item.getSnapshotId());
        requireDiffItemOwnership(project, snapshot, item);
        if ("DELETED".equals(item.getChangeType())) {
            throw new IllegalArgumentException("已确认下线的方法不可回滚，请重新上报");
        }
        if (!Set.of("APPLIED", "AUTO_APPLIED").contains(item.getReviewStatus())) {
            throw new IllegalArgumentException("只有已应用的评审项可以回滚");
        }
        if (!StringUtils.hasText(item.getBeforeStateJson())) {
            throw new IllegalArgumentException("该评审项创建时未保存回滚状态，请重新生成差异后再应用");
        }
        CapabilityDiffItemEntity latestApplied = diffItemMapper.selectOne(
                Wrappers.<CapabilityDiffItemEntity>lambdaQuery()
                        .eq(CapabilityDiffItemEntity::getQualifiedName, item.getQualifiedName())
                        .eq(CapabilityDiffItemEntity::getProjectId, project.getId())
                        .eq(CapabilityDiffItemEntity::getProjectCode, project.getProjectCode())
                        .in(CapabilityDiffItemEntity::getReviewStatus, List.of("APPLIED", "AUTO_APPLIED"))
                        .orderByDesc(CapabilityDiffItemEntity::getId)
                        .last("limit 1"));
        if (latestApplied != null && !Objects.equals(latestApplied.getId(), item.getId())) {
            throw new IllegalArgumentException("该能力已有更新的已应用变更，不能覆盖式回滚旧快照");
        }

        catalogProjectionStore.restoreCatalogState(project, item);
        changeLifecycle.updateAccepted(item.getQualifiedName(),
                catalogProjectionStore.acceptedContractHash(item.getQualifiedName()));

        String operator = defaultString(request == null ? null : request.operator(), "system");
        String note = request == null ? null : request.note();
        item.setReviewStatus("ROLLED_BACK");
        item.setReviewNote(note);
        item.setUpdatedAt(LocalDateTime.now());
        diffItemMapper.updateById(item);
        reviewEvidence.recordReviewDecision(snapshot.getId(), item.getId(), item.getSyncId(), project, item.getQualifiedName(),
                "ROLLBACK", "SUCCESS", operator, note);
        reviewEvidence.refreshSnapshotReviewStatus(snapshot);
        return toDiffItemDto(item);
    }

    private ScanProjectEntity getProject(String projectCode) {
        return getProject(projectCode, false);
    }

    /** All registry mutations of the capability inventory start with the same current, locked project row. */
    private ScanProjectEntity getProject(String projectCode, boolean forUpdate) {
        String normalized = normalizeCode(projectCode);
        ScanProjectEntity project = scanProjectMapper.selectOne(Wrappers.<ScanProjectEntity>lambdaQuery()
                .eq(ScanProjectEntity::getProjectCode, normalized)
                .last(forUpdate, "FOR UPDATE"));
        if (project == null) {
            throw new IllegalArgumentException("项目不存在: " + normalized);
        }
        return project;
    }

    private CapabilitySnapshotEntity requireProjectSnapshot(ScanProjectEntity project, Long snapshotId) {
        if (snapshotId == null) {
            throw new IllegalArgumentException("snapshotId 不能为空");
        }
        CapabilitySnapshotEntity snapshot = snapshotMapper.selectById(snapshotId);
        if (snapshot == null) {
            throw new IllegalArgumentException("快照不存在: " + snapshotId);
        }
        requireProjectOwnership(project, snapshot.getProjectId(), snapshot.getProjectCode(), "快照", snapshotId);
        return snapshot;
    }

    private CapabilityDiffItemEntity requireProjectDiffItem(ScanProjectEntity project, Long diffItemId) {
        if (diffItemId == null) {
            throw new IllegalArgumentException("diffItemId 不能为空");
        }
        CapabilityDiffItemEntity item = diffItemMapper.selectById(diffItemId);
        if (item == null) {
            throw new IllegalArgumentException("评审项不存在: " + diffItemId);
        }
        requireProjectOwnership(project, item.getProjectId(), item.getProjectCode(), "评审项", diffItemId);
        return item;
    }

    private void requireDiffItemOwnership(ScanProjectEntity project,
                                          CapabilitySnapshotEntity snapshot,
                                          CapabilityDiffItemEntity item) {
        requireProjectOwnership(project, item.getProjectId(), item.getProjectCode(), "评审项", item.getId());
        if (!Objects.equals(snapshot.getId(), item.getSnapshotId())) {
            throw new IllegalArgumentException("评审项不属于快照: " + item.getId());
        }
    }

    private void requireProjectOwnership(ScanProjectEntity project,
                                         Long resourceProjectId,
                                         String resourceProjectCode,
                                         String resourceName,
                                         Long resourceId) {
        if (!Objects.equals(project.getId(), resourceProjectId)
                || !Objects.equals(project.getProjectCode(), resourceProjectCode)) {
            throw new IllegalArgumentException(resourceName + "不属于项目 "
                    + project.getProjectCode() + ": " + resourceId);
        }
    }

    private CapabilitySnapshotDTO toSnapshotDto(CapabilitySnapshotEntity entity) {
        return new CapabilitySnapshotDTO(entity.getId(), entity.getProjectId(), entity.getProjectCode(),
                entity.getSyncId(), entity.getSource(), entity.getStatus(), entity.getReceived(), entity.getAdded(),
                entity.getChanged(), entity.getUnchanged(), entity.getDeleted(), String.valueOf(entity.getCreatedAt()),
                String.valueOf(entity.getUpdatedAt()));
    }

    private CapabilityDiffItemDTO toDiffItemDto(CapabilityDiffItemEntity entity) {
        CapabilitySourceStateEntity source = "SOURCE".equals(entity.getIntakeMode())
                ? changeLifecycle.sourceState(entity.getQualifiedName()) : null;
        return toDiffItemDto(entity, source, canRollback(entity));
    }

    private CapabilityDiffItemDTO toDiffItemDto(CapabilityDiffItemEntity entity, CapabilitySourceStateEntity source,
                                                boolean rollbackAvailable) {
        String impactJson = entity.getImpactJson();
        if ("SOURCE".equals(entity.getIntakeMode())) {
            try {
                Map<String, Object> impact = StringUtils.hasText(impactJson)
                        ? objectMapper.readValue(impactJson, new com.fasterxml.jackson.core.type.TypeReference<>() { })
                        : new LinkedHashMap<>();
                impact.put("sourceAvailability", source == null ? "SOURCE_UNKNOWN" : source.getAvailability());
                impact.put("currentCandidate", source != null && Objects.equals(source.getDiffItemId(), entity.getId()));
                impactJson = writeJson(impact);
            } catch (Exception invalid) { throw new IllegalStateException("能力变化证据无法读取", invalid); }
        }
        return new CapabilityDiffItemDTO(entity.getId(), entity.getSnapshotId(), entity.getSyncId(),
                entity.getProjectCode(), entity.getQualifiedName(), entity.getName(), entity.getStorageName(),
                entity.getChangeType(), entity.getExistingToolId(), entity.getFieldDiffJson(), impactJson,
                entity.getReviewStatus(), entity.getReviewNote(), rollbackAvailable);
    }

    private boolean hasRollbackState(CapabilityDiffItemEntity item) {
        return !"DELETED".equals(item.getChangeType()) && StringUtils.hasText(item.getBeforeStateJson())
                && Set.of("APPLIED", "AUTO_APPLIED").contains(item.getReviewStatus());
    }

    private boolean canRollback(CapabilityDiffItemEntity item) {
        return hasRollbackState(item)
                && diffItemMapper.selectCount(Wrappers.<CapabilityDiffItemEntity>lambdaQuery()
                    .eq(CapabilityDiffItemEntity::getProjectId, item.getProjectId())
                    .eq(CapabilityDiffItemEntity::getQualifiedName, item.getQualifiedName())
                    .in(CapabilityDiffItemEntity::getReviewStatus, List.of("APPLIED", "AUTO_APPLIED"))
                    .gt(CapabilityDiffItemEntity::getId, item.getId())) == 0;
    }

    private CapabilityRegistration findRegistration(CapabilitySnapshotEntity snapshot, String qualifiedName) {
        try {
            CapabilitySyncRequest request = readSnapshotSyncRequest(snapshot);
            if (request.capabilities() == null) {
                return null;
            }
            return request.capabilities().stream()
                    .filter(registration -> (snapshot.getProjectCode() + ":" + normalizeCapabilityName(registration.name()))
                            .equals(qualifiedName))
                    .findFirst()
                    .orElse(null);
        } catch (Exception ex) {
            return null;
        }
    }

    private CapabilitySyncRequest readSnapshotSyncRequest(CapabilitySnapshotEntity snapshot) {
        if (snapshot == null || !StringUtils.hasText(snapshot.getPayloadJson())) {
            throw new IllegalArgumentException("SDK 同步快照无法解析");
        }
        try {
            CapabilitySyncRequest request = objectMapper.readValue(snapshot.getPayloadJson(), CapabilitySyncRequest.class);
            if (request == null) {
                throw new IllegalArgumentException("SDK 同步快照无法解析");
            }
            return request;
        } catch (Exception ex) {
            throw new IllegalArgumentException("SDK 同步快照无法解析", ex);
        }
    }

    private String writeJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            return null;
        }
    }

    private String normalizeCode(String value) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException("projectCode 不能为空");
        }
        return value.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_-]+", "-")
                .replaceAll("-+", "-")
                .replaceAll("^-|-$", "");
    }

    private String normalizeCapabilityName(String value) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException("能力名称不能为空");
        }
        return value.trim();
    }

    private String defaultString(String value, String fallback) {
        return StringUtils.hasText(value) ? value.trim() : fallback;
    }

}
