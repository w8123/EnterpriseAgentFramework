package com.enterprise.ai.capability.registry;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectToolMapper;
import com.enterprise.ai.agent.capability.catalog.tool.definition.ToolDefinitionMapper;
import com.enterprise.ai.agent.registry.CapabilityDiffItemEntity;
import com.enterprise.ai.agent.registry.CapabilityDiffItemMapper;
import com.enterprise.ai.agent.registry.CapabilitySnapshotEntity;
import com.enterprise.ai.agent.registry.CapabilitySnapshotMapper;
import com.enterprise.ai.agent.registry.CapabilitySyncLogEntity;
import com.enterprise.ai.agent.registry.CapabilitySyncLogMapper;
import com.enterprise.ai.agent.registry.RegistryContracts.CapabilityDiffItem;
import com.enterprise.ai.agent.registry.RegistryContracts.CapabilityRegistration;
import com.enterprise.ai.agent.registry.RegistryContracts.CapabilitySyncRequest;
import com.enterprise.ai.agent.registry.RegistryContracts.CapabilitySyncResponse;
import com.enterprise.ai.agent.registry.RegistryContracts.FieldDiff;
import com.enterprise.ai.agent.registry.RegistryContracts.HttpApiSyncSummary;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodAssetStore;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodAssetStore.ProjectionSource;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodAssetEntity;
import com.enterprise.ai.capability.catalog.businessmethod.CapabilityIntakeCatalog;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Receives complete source or diagnostic inventories within the project-locked Registry transaction. */
@Service
@RequiredArgsConstructor
public class CapabilitySourceIntakeService {
    private final ScanProjectToolMapper scanProjectToolMapper;
    private final ToolDefinitionMapper toolDefinitionMapper;
    private final CapabilitySyncLogMapper syncLogMapper;
    private final CapabilitySnapshotMapper snapshotMapper;
    private final CapabilityDiffItemMapper diffItemMapper;
    private final ObjectMapper objectMapper;
    private final CapabilityChangePolicy changePolicy;
    private final CapabilityChangeLifecycle changeLifecycle;
    private final CapabilityCatalogProjectionStore catalogProjectionStore;
    private final CapabilityReviewEvidenceStore reviewEvidence;
    private final StarterMvcHttpApiIntakeService httpApiIntake;
    private final BusinessMethodAssetStore businessMethods;

    @Transactional(propagation = Propagation.MANDATORY)
    public CapabilitySyncResponse receiveSource(ScanProjectEntity project, CapabilitySyncRequest request) {
        return syncInternal(project, request, "SOURCE");
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public CapabilitySyncResponse diagnose(ScanProjectEntity project, CapabilitySyncRequest request) {
        return syncInternal(project, request, "DIAGNOSTIC");
    }

    private CapabilitySyncResponse syncInternal(ScanProjectEntity project, CapabilitySyncRequest request, String intakeMode) {
        String serviceCode = ServicePartitionSupport.normalizeServiceCode(request == null ? null : request.serviceCode());
        List<CapabilityRegistration> capabilities = changePolicy.normalize(project,
                request == null ? null : request.capabilities());
        if (capabilities.stream()
                .anyMatch(item -> CapabilityAssetType.HTTP_API.equals(changePolicy.assetType(item)))) {
            throw new IllegalArgumentException("HTTP API 必须通过 httpApis 同步，不能放入 capabilities");
        }
        String syncId = StringUtils.hasText(request == null ? null : request.syncId())
                ? request.syncId().trim()
                : UUID.randomUUID().toString();
        var registrations = request == null ? null : request.httpApis();
        var httpApis = httpApiIntake.prepare(project, syncId, serviceCode, registrations);
        String contentHash = syncContentHash(project, serviceCode, capabilities, httpApis);
        var receipt = changeLifecycle.existingReceipt(project.getId(), syncId, intakeMode, contentHash);
        if (receipt != null) return savedResponse(project, syncId);

        var assets = businessMethods.projectAssets(project.getId());
        var inventoryMethods = assets.values().stream()
                .filter(asset -> asset.getAcceptedRevisionId() != null && "ACCEPTED".equals(asset.getStatus())).toList();
        List<CapabilitySourceStateEntity> sourceStates = changeLifecycle.projectSourceStates(project.getId());
        if (sourceStates == null) sourceStates = List.of();
        Map<String, String> methodOwners = resolveMethodServiceOwners(sourceStates, inventoryMethods);
        validateMethodOwners(project.getProjectCode(), serviceCode, capabilities, methodOwners, sourceStates, inventoryMethods);
        var states = sourceStates.stream().collect(Collectors.toMap(CapabilitySourceStateEntity::getQualifiedName, Function.identity()));
        var partition = inventoryMethods.stream()
                .filter(method -> Objects.equals(serviceCode, methodOwners.get(method.getQualifiedName()))).toList();
        var accepted = businessMethods.acceptedSources(partition);
        var catalog = new CapabilityIntakeCatalog(project, capabilities, scanProjectToolMapper, toolDefinitionMapper);
        var repeated = changeLifecycle.findRepeat(project.getId(), intakeMode, contentHash, serviceCode);
        if (repeated != null) {
            var original = savedResponse(project, repeated.getSyncId());
            repairRepeatedAcceptedSourceProjection(project, intakeMode, capabilities, repeated, catalog, assets, accepted, states);
            var summary = observeHttpApis(intakeMode, httpApis);
            var response = new CapabilitySyncResponse(original.syncId(), original.projectId(), original.projectCode(),
                    original.received(), original.added(), original.changed(), original.unchanged(), 0,
                    original.items(), summary);
            changeLifecycle.recordSyncIdentity(project.getId(), syncId, repeated);
            writeSyncLog(project, syncId, request.source(), repeated.getStatus(), response);
            return response;
        }

        int added = 0;
        int changed = 0;
        int unchanged = 0;
        int applied = 0;
        List<CapabilityDiffItem> items = new ArrayList<>();
        CapabilitySnapshotEntity snapshot = createSnapshot(project, syncId, request, serviceCode, capabilities,
                httpApis, intakeMode, contentHash);
        changeLifecycle.recordSyncIdentity(project.getId(), syncId, snapshot);
        if ("SOURCE".equals(intakeMode)) {
            changeLifecycle.beginSourceObservation(project.getId(), serviceCode);
        }
        Map<String, List<CapabilityDiffItemEntity>> previous = "SOURCE".equals(intakeMode)
                ? changeLifecycle.previousCandidates(project.getId()) : Map.of();
        var automatic = new LinkedHashMap<Long, CapabilityRegistration>();
        var pending = new ArrayList<Observation>();
        Set<String> reportedQualifiedNames = capabilities.stream()
                .map(registration -> project.getProjectCode() + ":" + normalizeCapabilityName(registration.name()))
                .collect(Collectors.toSet());
        for (CapabilityRegistration registration : capabilities) {
            String capabilityName = normalizeCapabilityName(registration.name());
            String storageName = BusinessMethodAssetStore.invocationName(project.getProjectCode(), capabilityName);
            String qualifiedName = project.getProjectCode() + ":" + capabilityName;
            var asset = assets.get(qualifiedName);
            var prior = asset == null ? null : accepted.get(asset.getId());
            var projection = catalog.lookup(qualifiedName, storageName, false);
            List<FieldDiff> fieldDiffs = prior == null ? List.of() : fieldDiffsFromMethod(prior.declaration(), registration);
            Long existingToolId = projection.toolId();
            String changeType;
            if (prior == null) {
                changeType = "ADDED";
                added++;
            } else if (fieldDiffs.isEmpty()) {
                changeType = "UNCHANGED";
                unchanged++;
            } else {
                changeType = "CHANGED";
                changed++;
            }
            CapabilityChangePolicy.Decision decision = changePolicy.decide(changeType, registration, fieldDiffs);
            Map<String, Object> impact = changeLifecycle.decisionImpact(decision);
            impact.put("candidate", registration);
            items.add(new CapabilityDiffItem(qualifiedName, capabilityName, changeType,
                    existingToolId, storageName, fieldDiffs, impact));
            CapabilityDiffItemEntity diffItem = createDiffItem(snapshot, project, syncId, qualifiedName, capabilityName, storageName,
                    changeType, existingToolId, fieldDiffs, impact, catalogProjectionStore.captureState(
                            businessMethods.captureAsset(asset), projection.scan(), projection.tool()));
            changeLifecycle.prepareCandidate(snapshot, diffItem, registration, previous.getOrDefault(qualifiedName, List.of()));
            diffItemMapper.insert(diffItem);
            if ("SOURCE".equals(intakeMode)) {
                if (decision.automatic()) {
                    changePolicy.requireComplete(registration);
                    automatic.put(diffItem.getId(), registration);
                }
                pending.add(new Observation(diffItem, projection, decision, changePolicy.contractHash(registration),
                        prior == null ? null : prior.revision().getInvocationHash()));
            }
        }

        // Verify persisted decisions against the immutable source once before projecting the accepted methods.
        var appliedMethods = businessMethods.acceptBatch(project, snapshot.getId(), automatic);
        for (var observation : pending) {
            var diffItem = observation.diff();
            var qualifiedName = diffItem.getQualifiedName();
            var decision = observation.decision();
            if (decision.automatic()) {
                var projection = observation.projection();
                catalogProjectionStore.writeProjection(project, ProjectionSource.from(appliedMethods.get(qualifiedName)),
                        automatic.get(diffItem.getId()), projection.scan(), projection.tool(), null, null);
                if (!"UNCHANGED".equals(diffItem.getChangeType())) {
                    diffItem.setReviewStatus("AUTO_APPLIED");
                    diffItem.setReviewNote(decision.reason());
                    diffItemMapper.updateById(diffItem);
                    reviewEvidence.recordReviewDecision(snapshot.getId(), diffItem.getId(), syncId, project, qualifiedName,
                            "AUTO_APPLY", "SUCCESS", CapabilityChangePolicy.VERSION, decision.reason());
                    applied++;
                }
            }
            changeLifecycle.observeSource(project, snapshot, diffItem, observation.sourceHash(),
                    decision.automatic() ? observation.sourceHash() : observation.previousHash(), states.get(qualifiedName));
        }

        int deleted = 0;
        for (BusinessMethodAssetEntity method : partition) {
            String name = method.getQualifiedName();
            if (reportedQualifiedNames.contains(name)) continue;
            var projection = catalog.lookup(name, method.getInvocationName(), true);
            deleted++;
            Map<String, Object> impact = changeLifecycle.decisionImpact(changePolicy.decide("DELETED", null, List.of()));
            items.add(new CapabilityDiffItem(name, method.getMethodCode(), "DELETED", projection.toolId(),
                    method.getInvocationName(), List.of(), impact));
            var diff = createDiffItem(snapshot, project, syncId, name, method.getMethodCode(), method.getInvocationName(),
                    "DELETED", projection.toolId(), List.of(), impact, catalogProjectionStore.captureState(
                            businessMethods.captureAsset(method), projection.scan(), projection.tool()));
            changeLifecycle.prepareCandidate(snapshot, diff, null, previous.getOrDefault(name, List.of()));
            diffItemMapper.insert(diff);
            if ("SOURCE".equals(intakeMode)) {
                changeLifecycle.observeSource(project, snapshot, diff, null,
                        accepted.get(method.getId()).revision().getInvocationHash(), states.get(name));
            }
        }
        if ("SOURCE".equals(intakeMode)) {
            changeLifecycle.finishSourceObservation(project.getId(), snapshot, serviceCode);
        }
        HttpApiSyncSummary httpApiSummary = observeHttpApis(intakeMode, httpApis);
        updateSnapshotSummary(snapshot, capabilities.size(), added, changed, unchanged, deleted, applied);
        reviewEvidence.refreshSnapshotReviewStatus(snapshot);
        CapabilitySyncResponse response = new CapabilitySyncResponse(syncId, project.getId(), project.getProjectCode(),
                capabilities.size(), added, changed, unchanged, applied, items, httpApiSummary);
        writeSyncLog(project, syncId, request == null ? null : request.source(), snapshot.getStatus(), response);
        return response;
    }

    private Map<String, String> resolveMethodServiceOwners(List<CapabilitySourceStateEntity> sourceStates,
                                                            List<BusinessMethodAssetEntity> inventoryMethods) {
        Map<String, Long> snapshotByMethod = new HashMap<>();
        for (CapabilitySourceStateEntity state : sourceStates) {
            if (state.getSnapshotId() != null) snapshotByMethod.put(state.getQualifiedName(), state.getSnapshotId());
        }
        // An accepted revision retains ownership even if its current source observation is missing.
        for (BusinessMethodAssetEntity asset : inventoryMethods) {
            if (snapshotByMethod.containsKey(asset.getQualifiedName())) continue;
            var revision = businessMethods.acceptedRevision(asset);
            if (revision != null && revision.getSnapshotId() != null) {
                snapshotByMethod.put(asset.getQualifiedName(), revision.getSnapshotId());
            }
        }
        if (snapshotByMethod.isEmpty()) return Map.of();
        List<CapabilitySnapshotEntity> snapshots = RegistryQueryBatches.load(new HashSet<>(snapshotByMethod.values()),
                ids -> snapshotMapper.selectList(
                Wrappers.<CapabilitySnapshotEntity>lambdaQuery()
                        .select(CapabilitySnapshotEntity::getId, CapabilitySnapshotEntity::getServiceCode)
                        .in(CapabilitySnapshotEntity::getId, ids)));
        if (snapshots == null) snapshots = List.of();
        Map<Long, String> snapshotServiceCodes = new HashMap<>();
        for (CapabilitySnapshotEntity snapshot : snapshots) {
            snapshotServiceCodes.put(snapshot.getId(),
                    snapshot.getServiceCode());
        }
        Map<String, String> owners = new HashMap<>();
        snapshotByMethod.forEach((name, id) -> {
            if (!snapshotServiceCodes.containsKey(id)) throw new IllegalStateException("业务方法缺少所属快照");
            owners.put(name, snapshotServiceCodes.get(id));
        });
        return owners;
    }

    private void validateMethodOwners(String projectCode, String serviceCode, List<CapabilityRegistration> capabilities,
                                      Map<String, String> owners, List<CapabilitySourceStateEntity> sourceStates,
                                      List<BusinessMethodAssetEntity> inventoryMethods) {
        Set<String> active = inventoryMethods.stream().map(BusinessMethodAssetEntity::getQualifiedName)
                .collect(Collectors.toSet());
        for (CapabilitySourceStateEntity source : sourceStates) {
            if (!"SOURCE_MISSING".equals(source.getAvailability())) active.add(source.getQualifiedName());
        }
        for (CapabilityRegistration registration : capabilities) {
            String name = normalizeCapabilityName(registration.name());
            String qualifiedName = projectCode + ":" + name;
            String owner = owners.get(qualifiedName);
            if (!Objects.equals(owner, serviceCode) && active.contains(qualifiedName)) {
                throw new IllegalArgumentException("同一项目下不同微服务不能声明重名业务方法: " + name
                        + "（已归属服务 " + owner + "）");
            }
        }
    }

    private record Observation(CapabilityDiffItemEntity diff, CapabilityIntakeCatalog.Projection projection,
                               CapabilityChangePolicy.Decision decision, String sourceHash, String previousHash) { }

    /**
     * A repeated receipt deliberately avoids a new source observation, snapshot, candidate and
     * apply record. It can nevertheless repair a derived type column when the source state still
     * proves that this exact already-accepted contract is current.
     */
    private void repairRepeatedAcceptedSourceProjection(ScanProjectEntity project, String intakeMode,
                                                         List<CapabilityRegistration> capabilities,
                                                         CapabilitySnapshotEntity repeated, CapabilityIntakeCatalog catalog,
                                                         Map<String, BusinessMethodAssetEntity> assets,
                                                         Map<Long, BusinessMethodAssetStore.AcceptedSource> accepted,
                                                         Map<String, CapabilitySourceStateEntity> states) {
        if (!"SOURCE".equals(intakeMode)) return;
        var decisions = diffItemMapper.selectList(Wrappers.<CapabilityDiffItemEntity>lambdaQuery()
                .select(CapabilityDiffItemEntity::getId, CapabilityDiffItemEntity::getSnapshotId,
                        CapabilityDiffItemEntity::getQualifiedName, CapabilityDiffItemEntity::getReviewStatus)
                .eq(CapabilityDiffItemEntity::getSnapshotId, repeated.getId())
                .eq(CapabilityDiffItemEntity::getProjectId, project.getId())).stream()
                .collect(Collectors.toMap(CapabilityDiffItemEntity::getQualifiedName, Function.identity()));
        for (CapabilityRegistration registration : capabilities) {
            String capabilityName = normalizeCapabilityName(registration.name());
            String storageName = BusinessMethodAssetStore.invocationName(project.getProjectCode(), capabilityName);
            String qualifiedName = project.getProjectCode() + ":" + capabilityName;
            CapabilityDiffItemEntity repeatedItem = decisions.get(qualifiedName);
            if (!isAcceptedRepeatedSourceItem(repeatedItem)) {
                continue;
            }
            BusinessMethodAssetEntity method = assets.get(qualifiedName);
            var prior = method == null ? null : accepted.get(method.getId());
            CapabilitySourceStateEntity source = states.get(qualifiedName);
            if (prior != null && "ACCEPTED".equals(method.getStatus()) && method.getAcceptedRevisionId() != null
                    && Objects.equals(method.getProjectId(), project.getId()) && source != null
                    && Objects.equals(source.getSnapshotId(), repeatedItem.getSnapshotId())
                    && Objects.equals(source.getDiffItemId(), repeatedItem.getId())
                    && Objects.equals(source.getSourceContractHash(), source.getAcceptedContractHash())
                    && Objects.equals(source.getAcceptedContractHash(), prior.revision().getInvocationHash())
                    && "READY".equals(source.getAvailability())
                    && changePolicy.hash(prior.declaration()).equals(changePolicy.hash(registration))) {
                changePolicy.requireComplete(prior.declaration());
                var projection = catalog.lookup(qualifiedName, storageName, false);
                catalogProjectionStore.writeProjection(project, ProjectionSource.from(method), prior.declaration(),
                        projection.scan(), projection.tool(), null, null);
            }
        }
    }

    private boolean isAcceptedRepeatedSourceItem(CapabilityDiffItemEntity item) {
        return item != null && Set.of("AUTO_APPLIED", "APPLIED", "UNCHANGED").contains(item.getReviewStatus());
    }

    private CapabilitySyncResponse savedResponse(ScanProjectEntity project, String syncId) {
        var log = syncLogMapper.selectOne(Wrappers.<CapabilitySyncLogEntity>lambdaQuery()
                .eq(CapabilitySyncLogEntity::getProjectId, project.getId())
                .eq(CapabilitySyncLogEntity::getSyncId, syncId));
        if (log == null || log.getSummaryJson() == null) throw new IllegalStateException("缺少原始同步回执");
        try {
            var response = objectMapper.readValue(log.getSummaryJson(), CapabilitySyncResponse.class);
            if (!Objects.equals(project.getId(), response.projectId())
                    || !Objects.equals(project.getProjectCode(), response.projectCode())) {
                throw new IllegalStateException("同步回执与项目不一致");
            }
            return response;
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalStateException("已保存的同步回执无法读取", invalid);
        }
    }

    private CapabilitySnapshotEntity createSnapshot(ScanProjectEntity project,
                                                     String syncId,
                                                     CapabilitySyncRequest request,
                                                     String serviceCode,
                                                     List<CapabilityRegistration> capabilities,
                                                    StarterMvcHttpApiIntakeService.Plan httpApis,
                                                    String intakeMode, String contentHash) {
        CapabilitySnapshotEntity snapshot = new CapabilitySnapshotEntity();
        snapshot.setProjectId(project.getId());
        snapshot.setProjectCode(project.getProjectCode());
        snapshot.setSyncId(syncId);
        snapshot.setServiceCode(serviceCode);
        snapshot.setSource(defaultString(request == null ? null : request.source(), "SDK"));
        snapshot.setIntakeMode(intakeMode);
        snapshot.setContentHash(contentHash);
        snapshot.setReportCount(1);
        snapshot.setLastSeenAt(LocalDateTime.now());
        snapshot.setStatus("PENDING");
        snapshot.setPayloadJson(writeJson(new CapabilitySyncRequest(syncId,
                request == null ? null : request.source(),
                serviceCode,
                capabilities,
                httpApis.supported() ? httpApis.snapshotRegistrations() : null)));
        snapshot.setReceived(capabilities.size());
        snapshot.setAdded(0);
        snapshot.setChanged(0);
        snapshot.setUnchanged(0);
        snapshot.setDeleted(0);
        snapshot.setCreatedAt(LocalDateTime.now());
        snapshot.setUpdatedAt(LocalDateTime.now());
        snapshotMapper.insert(snapshot);
        return snapshot;
    }

    private String syncContentHash(ScanProjectEntity project, String serviceCode, List<CapabilityRegistration> capabilities,
                                   StarterMvcHttpApiIntakeService.Plan httpApis) {
        Map<String, Object> content = new java.util.LinkedHashMap<>();
        content.put("environment", ScanProjectEntity.normalizeEnvironment(project.getEnvironment()));
        if (serviceCode != null) content.put("serviceCode", serviceCode);
        content.put("capabilities", capabilities);
        content.put("httpApis", httpApis.supported() ? httpApis.snapshotRegistrations() : null);
        return changePolicy.hash(content);
    }

    private HttpApiSyncSummary observeHttpApis(String intakeMode, StarterMvcHttpApiIntakeService.Plan httpApis) {
        if (!"SOURCE".equals(intakeMode)) {
            return new HttpApiSyncSummary(httpApis.supported(), httpApis.operations().size(), 0, 0);
        }
        return httpApiIntake.observe(httpApis);
    }

    private CapabilityDiffItemEntity createDiffItem(CapabilitySnapshotEntity snapshot,
                                                    ScanProjectEntity project,
                                                    String syncId,
                                                    String qualifiedName,
                                                    String name,
                                                    String storageName,
                                                    String changeType,
                                                    Long existingToolId,
                                                    List<FieldDiff> fieldDiffs,
                                                    Map<String, Object> impact,
                                                    String beforeStateJson) {
        CapabilityDiffItemEntity item = new CapabilityDiffItemEntity();
        item.setSnapshotId(snapshot.getId());
        item.setSyncId(syncId);
        item.setProjectId(project.getId());
        item.setProjectCode(project.getProjectCode());
        item.setQualifiedName(qualifiedName);
        item.setName(name);
        item.setStorageName(storageName);
        item.setChangeType(changeType);
        item.setExistingToolId(existingToolId);
        item.setFieldDiffJson(writeJson(fieldDiffs));
        item.setImpactJson(writeJson(impact));
        item.setBeforeStateJson(beforeStateJson);
        item.setReviewStatus("UNCHANGED".equals(changeType) ? "UNCHANGED" : "PENDING");
        item.setCreatedAt(LocalDateTime.now());
        item.setUpdatedAt(LocalDateTime.now());
        return item;
    }

    private void updateSnapshotSummary(CapabilitySnapshotEntity snapshot,
                                       int received,
                                       int added,
                                       int changed,
                                       int unchanged,
                                       int deleted,
                                       int applied) {
        snapshot.setReceived(received);
        snapshot.setAdded(added);
        snapshot.setChanged(changed);
        snapshot.setUnchanged(unchanged);
        snapshot.setDeleted(deleted);
        snapshot.setStatus("DIAGNOSTIC".equals(snapshot.getIntakeMode()) ? "DIAGNOSTIC"
                : applied >= added + changed + deleted ? "APPLIED" : "PENDING");
        snapshot.setUpdatedAt(LocalDateTime.now());
        snapshotMapper.updateById(snapshot);
    }

    private List<FieldDiff> fieldDiffsFromMethod(CapabilityRegistration accepted, CapabilityRegistration candidate) {
        List<FieldDiff> diffs = new ArrayList<>();
        com.fasterxml.jackson.databind.JsonNode before = objectMapper.valueToTree(accepted);
        com.fasterxml.jackson.databind.JsonNode after = objectMapper.valueToTree(candidate);
        after.fields().forEachRemaining(field -> {
            if (!"name".equals(field.getKey())) addDiff(diffs, field.getKey(), before.get(field.getKey()), field.getValue());
        });
        return diffs;
    }

    private void addDiff(List<FieldDiff> diffs, String field, Object oldValue, Object newValue) {
        if (!changePolicy.equalValue(oldValue, newValue)) {
            diffs.add(new FieldDiff(field, oldValue, newValue));
        }
    }

    private void writeSyncLog(ScanProjectEntity project,
                              String syncId,
                              String source,
                              String status,
                              CapabilitySyncResponse response) {
        CapabilitySyncLogEntity log = new CapabilitySyncLogEntity();
        log.setProjectId(project.getId());
        log.setProjectCode(project.getProjectCode());
        log.setSyncId(syncId);
        log.setSource(defaultString(source, "SDK"));
        log.setStatus(status);
        log.setSummaryJson(writeJson(response));
        log.setCreatedAt(LocalDateTime.now());
        syncLogMapper.insert(log);
    }

    private String writeJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new IllegalStateException("无法保存同步内容", ex);
        }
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
