package com.enterprise.ai.capability.catalog.businessmethod;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.registry.CapabilitySnapshotEntity;
import com.enterprise.ai.agent.registry.CapabilitySnapshotMapper;
import com.enterprise.ai.agent.registry.CapabilityDiffItemMapper;
import com.enterprise.ai.agent.registry.CapabilityDiffItemEntity;
import com.enterprise.ai.agent.registry.RegistryContracts.CapabilityRegistration;
import com.enterprise.ai.agent.registry.RegistryContracts.CapabilitySyncRequest;
import com.enterprise.ai.capability.registry.CapabilityAssetType;
import com.enterprise.ai.capability.registry.RegistryQueryBatches;
import com.enterprise.ai.capability.registry.CapabilityChangePolicy;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Maintains accepted method facts inside the project-locked Registry transaction, before Tool projection. */
@Component
@RequiredArgsConstructor
public class BusinessMethodAssetStore {
    private final BusinessMethodAssetMapper assets;
    private final BusinessMethodRevisionMapper revisions;
    private final CapabilitySnapshotMapper snapshots;
    private final CapabilityDiffItemMapper differences;
    private final CapabilityChangePolicy policy;
    private final ObjectMapper json;

    public Optional<BusinessMethodAssetEntity> find(String qualifiedName) {
        if (!StringUtils.hasText(qualifiedName)) return Optional.empty();
        return Optional.ofNullable(assets.selectOne(Wrappers.<BusinessMethodAssetEntity>lambdaQuery()
                .eq(BusinessMethodAssetEntity::getQualifiedName, qualifiedName.trim())));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public BusinessMethodAssetEntity accept(ScanProjectEntity project, CapabilityRegistration declaration,
                                           Long snapshotId, Long diffItemId) {
        return accept(project, declaration, snapshotId, diffItemId, null);
    }

    private record AcceptanceBatch(CapabilitySnapshotEntity snapshot,
                                   Map<String, CapabilityRegistration> declarations,
                                   Map<Long, CapabilityDiffItemEntity> decisions,
                                   Map<String, BusinessMethodAssetEntity> assets,
                                   Map<Long, AcceptedSource> previous) { }

    /** All diff IDs and declarations are verified against persisted evidence, as for manual acceptance. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<String, BusinessMethodAssetEntity> acceptBatch(ScanProjectEntity project, Long snapshotId,
                                                               Map<Long, CapabilityRegistration> candidates) {
        if (candidates.isEmpty()) return Map.of();
        var snapshot = snapshots.selectById(snapshotId);
        if (snapshot == null) throw new IllegalArgumentException("业务方法接纳来源快照不存在");
        var decisions = differences.selectList(decisionReferences()
                        .eq(CapabilityDiffItemEntity::getSnapshotId, snapshotId)
                        .eq(CapabilityDiffItemEntity::getProjectId, project.getId()))
                .stream().collect(Collectors.toMap(CapabilityDiffItemEntity::getId, Function.identity()));
        var existing = projectAssets(project.getId());
        var previous = acceptedSources(candidates.values().stream()
                .map(candidate -> existing.get(project.getProjectCode() + ":" + candidate.name()))
                .filter(asset -> asset != null && asset.getAcceptedRevisionId() != null && "ACCEPTED".equals(asset.getStatus()))
                .toList());
        var batch = new AcceptanceBatch(snapshot, declarations(snapshot), decisions, existing, previous);
        var accepted = new LinkedHashMap<String, BusinessMethodAssetEntity>();
        candidates.forEach((id, declaration) -> {
            var asset = accept(project, declaration, snapshotId, id, batch);
            if (accepted.put(asset.getQualifiedName(), asset) != null) {
                throw new IllegalArgumentException("同一批次不能重复接纳业务方法");
            }
        });
        return accepted;
    }

    public Map<String, BusinessMethodAssetEntity> projectAssets(Long projectId) {
        // An acceptance rollback can leave an UNACCEPTED identity.
        return assets.selectList(Wrappers.<BusinessMethodAssetEntity>lambdaQuery()
                        .eq(BusinessMethodAssetEntity::getProjectId, projectId))
                .stream().collect(Collectors.toMap(BusinessMethodAssetEntity::getQualifiedName, Function.identity(),
                        (left, right) -> { throw new IllegalStateException("业务方法稳定身份重复"); }, LinkedHashMap::new));
    }

    private BusinessMethodAssetEntity accept(ScanProjectEntity project, CapabilityRegistration declaration,
                                              Long snapshotId, Long diffItemId, AcceptanceBatch batch) {
        if (policy.assetType(declaration) != CapabilityAssetType.BUSINESS_METHOD) {
            throw new IllegalArgumentException("业务方法资产只能接纳明确的 BUSINESS_METHOD 声明");
        }
        if (project == null || project.getId() == null || !StringUtils.hasText(project.getProjectCode())
                || snapshotId == null || diffItemId == null) {
            throw new IllegalArgumentException("业务方法接纳必须绑定项目、来源快照和变化记录");
        }
        CapabilitySnapshotEntity snapshot = batch == null ? snapshots.selectById(snapshotId) : batch.snapshot();
        if (snapshot == null || !Objects.equals(project.getId(), snapshot.getProjectId())
                || !Objects.equals(project.getProjectCode(), snapshot.getProjectCode())
                || !"SOURCE".equals(snapshot.getIntakeMode())) {
            throw new IllegalArgumentException("业务方法接纳来源快照不属于当前项目或可信来源");
        }
        String qualifiedName = project.getProjectCode() + ":" + declaration.name();
        CapabilityDiffItemEntity item = batch == null ? differences.selectById(diffItemId) : batch.decisions().get(diffItemId);
        if (item == null || !Objects.equals(snapshotId, item.getSnapshotId())
                || !Objects.equals(project.getId(), item.getProjectId())
                || !Objects.equals(project.getProjectCode(), item.getProjectCode())
                || !Objects.equals(qualifiedName, item.getQualifiedName())
                || !"SOURCE".equals(item.getIntakeMode()) || "DELETED".equals(item.getChangeType())
                || !List.of("PENDING", "APPLIED", "AUTO_APPLIED", "UNCHANGED").contains(item.getReviewStatus())) {
            throw new IllegalArgumentException("业务方法接纳变化记录与当前来源声明不一致");
        }
        CapabilityRegistration recorded = declaration(batch == null ? declarations(snapshot) : batch.declarations(), declaration.name());
        if (!policy.hash(recorded).equals(policy.hash(declaration))) {
            throw new IllegalArgumentException("接纳的业务方法与不可变来源快照不一致");
        }
        BusinessMethodAssetEntity asset = batch == null ? find(qualifiedName).orElse(null) : batch.assets().get(qualifiedName);
        if (asset == null) asset = new BusinessMethodAssetEntity();
        rejectLegacyRemoval(asset);
        if (asset.getId() != null && !Objects.equals(project.getId(), asset.getProjectId())) {
            throw new IllegalArgumentException("业务方法稳定身份已属于其他项目");
        }
        LocalDateTime now = LocalDateTime.now();
        if (asset.getId() == null) {
            asset.setProjectId(project.getId());
            asset.setProjectCode(project.getProjectCode());
            asset.setMethodCode(declaration.name());
            asset.setQualifiedName(qualifiedName);
            asset.setInvocationName(invocationName(project.getProjectCode(), declaration.name()));
            asset.setTitle(declaration.title());
            asset.setDescription(declaration.description());
            asset.setStatus("ACCEPTED");
            asset.setEnabled(Boolean.TRUE.equals(declaration.enabled()));
            asset.setSideEffect(CapabilityChangePolicy.sideEffect(declaration.sideEffect()));
            asset.setCreatedAt(now);
            asset.setUpdatedAt(now);
            assets.insert(asset);
        }

        String invocationHash = policy.contractHash(declaration);
        AcceptedSource previous = batch == null ? null : batch.previous().get(asset.getId());
        BusinessMethodRevisionEntity current = asset.getAcceptedRevisionId() == null ? null
                : previous == null ? revisions.selectById(asset.getAcceptedRevisionId()) : previous.revision();
        // Display-only edits keep the business fingerprint but still reference the new immutable source content.
        // A newly registered owner always starts with a new revision, even for the same declaration.
        boolean identical = current != null && "ACCEPTED".equals(asset.getStatus())
                && Objects.equals(current.getInvocationHash(), invocationHash)
                && policy.hash(previous == null ? acceptedDeclaration(asset) : previous.declaration()).equals(policy.hash(declaration));
        if (!identical) {
            BusinessMethodRevisionEntity revision = new BusinessMethodRevisionEntity();
            revision.setAssetId(asset.getId());
            revision.setSnapshotId(snapshotId);
            revision.setDiffItemId(diffItemId);
            revision.setContractHash(businessContractHash(declaration));
            revision.setInvocationHash(invocationHash);
            revision.setBindingHash(bindingHash(declaration));
            revision.setAcceptedAt(now);
            revisions.insert(revision);
            asset.setAcceptedRevisionId(revision.getId());
        }
        asset.setTitle(declaration.title());
        asset.setDescription(declaration.description());
        asset.setEnabled(Boolean.TRUE.equals(declaration.enabled()));
        asset.setSideEffect(CapabilityChangePolicy.sideEffect(declaration.sideEffect()));
        asset.setStatus("ACCEPTED");
        asset.setUpdatedAt(now);
        assets.updateById(asset);
        return asset;
    }

    public List<BusinessMethodAssetEntity> inventory(Long projectId) {
        return assets.selectList(Wrappers.<BusinessMethodAssetEntity>lambdaQuery()
                .eq(BusinessMethodAssetEntity::getProjectId, projectId)
                .isNotNull(BusinessMethodAssetEntity::getAcceptedRevisionId)
                .eq(BusinessMethodAssetEntity::getStatus, "ACCEPTED"));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void deleteConfirmed(BusinessMethodAssetEntity asset) {
        int deleted = revisions.delete(Wrappers.<BusinessMethodRevisionEntity>lambdaQuery()
                .eq(BusinessMethodRevisionEntity::getAssetId, asset.getId()));
        if (deleted == 0 || assets.delete(Wrappers.<BusinessMethodAssetEntity>lambdaQuery()
                .eq(BusinessMethodAssetEntity::getId, asset.getId())
                .eq(BusinessMethodAssetEntity::getProjectId, asset.getProjectId())
                .eq(BusinessMethodAssetEntity::getProjectCode, asset.getProjectCode())
                .eq(BusinessMethodAssetEntity::getQualifiedName, asset.getQualifiedName())
                .eq(BusinessMethodAssetEntity::getStatus, "ACCEPTED")
                .eq(BusinessMethodAssetEntity::getAcceptedRevisionId, asset.getAcceptedRevisionId())) != 1) {
            throw new IllegalStateException("业务方法或其接纳版本已变化，请重新核对下线");
        }
    }

    public BusinessMethodRevisionEntity acceptedRevision(BusinessMethodAssetEntity asset) {
        BusinessMethodRevisionEntity revision = asset == null || asset.getAcceptedRevisionId() == null ? null
                : revisions.selectById(asset.getAcceptedRevisionId());
        if (revision == null || !Objects.equals(asset.getId(), revision.getAssetId())) {
            throw new IllegalStateException("业务方法缺少属于该资产的接纳修订");
        }
        return revision;
    }

    public CapabilityRegistration acceptedDeclaration(BusinessMethodAssetEntity asset) {
        BusinessMethodRevisionEntity revision = acceptedRevision(asset);
        CapabilitySnapshotEntity snapshot = snapshots.selectById(revision.getSnapshotId());
        CapabilityDiffItemEntity decision = differences.selectById(revision.getDiffItemId());
        validateSourceReferences(asset, revision, snapshot, decision);
        CapabilityRegistration declaration = declaration(snapshot, asset.getMethodCode());
        validateDeclaration(revision, declaration);
        return declaration;
    }

    private static com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<CapabilityDiffItemEntity> decisionReferences() {
        return Wrappers.<CapabilityDiffItemEntity>lambdaQuery().select(CapabilityDiffItemEntity::getId,
                CapabilityDiffItemEntity::getSnapshotId, CapabilityDiffItemEntity::getProjectId,
                CapabilityDiffItemEntity::getProjectCode, CapabilityDiffItemEntity::getQualifiedName,
                CapabilityDiffItemEntity::getChangeType, CapabilityDiffItemEntity::getReviewStatus,
                CapabilityDiffItemEntity::getIntakeMode);
    }

    /** Request-local bulk owner read. The same source and digest checks apply to every record. */
    public Map<Long, AcceptedSource> acceptedSources(List<BusinessMethodAssetEntity> methodAssets) {
        if (methodAssets.isEmpty()) return Map.of();
        for (BusinessMethodAssetEntity asset : methodAssets) {
            if (asset == null || asset.getId() == null || asset.getAcceptedRevisionId() == null) {
                throw new IllegalStateException("业务方法缺少属于该资产的接纳修订");
            }
        }
        Map<Long, BusinessMethodRevisionEntity> revisionById = RegistryQueryBatches.load(methodAssets.stream()
                        .map(BusinessMethodAssetEntity::getAcceptedRevisionId).distinct().toList(),
                        revisions::selectBatchIds).stream()
                .collect(Collectors.toMap(BusinessMethodRevisionEntity::getId, Function.identity()));
        Map<Long, CapabilitySnapshotEntity> snapshotById = revisionById.isEmpty() ? Map.of()
                : RegistryQueryBatches.load(revisionById.values().stream()
                        .map(BusinessMethodRevisionEntity::getSnapshotId).distinct().toList(),
                        snapshots::selectBatchIds).stream()
                .collect(Collectors.toMap(CapabilitySnapshotEntity::getId, Function.identity()));
        Map<Long, CapabilityDiffItemEntity> decisionById = revisionById.isEmpty() ? Map.of()
                : RegistryQueryBatches.load(revisionById.values().stream()
                        .map(BusinessMethodRevisionEntity::getDiffItemId).distinct().toList(),
                        ids -> differences.selectList(decisionReferences().in(CapabilityDiffItemEntity::getId, ids))).stream()
                .collect(Collectors.toMap(CapabilityDiffItemEntity::getId, Function.identity()));
        Map<Long, Map<String, CapabilityRegistration>> declarationsBySnapshot = new LinkedHashMap<>();
        Map<Long, AcceptedSource> result = new LinkedHashMap<>();
        for (BusinessMethodAssetEntity asset : methodAssets) {
            BusinessMethodRevisionEntity revision = revisionById.get(asset.getAcceptedRevisionId());
            CapabilitySnapshotEntity snapshot = revision == null ? null : snapshotById.get(revision.getSnapshotId());
            CapabilityDiffItemEntity decision = revision == null ? null : decisionById.get(revision.getDiffItemId());
            validateSourceReferences(asset, revision, snapshot, decision);
            Map<String, CapabilityRegistration> registrations = declarationsBySnapshot.computeIfAbsent(snapshot.getId(),
                    ignored -> declarations(snapshot));
            CapabilityRegistration declaration = declaration(registrations, asset.getMethodCode());
            validateDeclaration(revision, declaration);
            result.put(asset.getId(), new AcceptedSource(revision, declaration, snapshot.getServiceCode()));
        }
        return Map.copyOf(result);
    }

    public record AcceptedSource(BusinessMethodRevisionEntity revision, CapabilityRegistration declaration, String serviceCode) { }

    /** Immutable owner facts needed to write an invocation projection without reloading the accepted batch. */
    public record ProjectionSource(Long id, Long projectId, String projectCode, String qualifiedName,
                                   String methodCode, String invocationName, boolean enabled) {
        public static ProjectionSource from(BusinessMethodAssetEntity asset) {
            if (asset == null || !"ACCEPTED".equals(asset.getStatus()) || asset.getAcceptedRevisionId() == null) {
                throw new IllegalArgumentException("调用投影必须属于本次接纳的方法资产");
            }
            return new ProjectionSource(asset.getId(), asset.getProjectId(), asset.getProjectCode(),
                    asset.getQualifiedName(), asset.getMethodCode(), asset.getInvocationName(),
                    Boolean.TRUE.equals(asset.getEnabled()));
        }
    }

    private void validateSourceReferences(BusinessMethodAssetEntity asset, BusinessMethodRevisionEntity revision,
                                          CapabilitySnapshotEntity snapshot, CapabilityDiffItemEntity decision) {
        if (revision == null || !Objects.equals(asset.getId(), revision.getAssetId())
                || !Objects.equals(asset.getAcceptedRevisionId(), revision.getId())) {
            throw new IllegalStateException("业务方法缺少属于该资产的接纳修订");
        }
        if (snapshot == null || !Objects.equals(asset.getProjectId(), snapshot.getProjectId())
                || !Objects.equals(asset.getProjectCode(), snapshot.getProjectCode())
                || !"SOURCE".equals(snapshot.getIntakeMode())) {
            throw new IllegalStateException("业务方法接纳快照缺失或项目来源不一致");
        }
        if (decision == null || !Objects.equals(revision.getSnapshotId(), decision.getSnapshotId())
                || !Objects.equals(asset.getProjectId(), decision.getProjectId())
                || !Objects.equals(asset.getProjectCode(), decision.getProjectCode())
                || !Objects.equals(asset.getQualifiedName(), decision.getQualifiedName())
                || !"SOURCE".equals(decision.getIntakeMode())) {
            throw new IllegalStateException("业务方法接纳修订缺少属于该资产的来源决定");
        }
    }

    private void validateDeclaration(BusinessMethodRevisionEntity revision, CapabilityRegistration declaration) {
        if (policy.assetType(declaration) != CapabilityAssetType.BUSINESS_METHOD
                || !Objects.equals(revision.getContractHash(), businessContractHash(declaration))
                || !Objects.equals(revision.getInvocationHash(), policy.contractHash(declaration))
                || !Objects.equals(revision.getBindingHash(), bindingHash(declaration))) {
            throw new IllegalStateException("业务方法不可变接纳修订与来源内容不一致");
        }
    }

    public String businessContractHash(CapabilityRegistration declaration) {
        ObjectNode contract = json.valueToTree(declaration);
        contract.remove(List.of("name", "title", "description", "httpMethod", "baseUrl", "contextPath", "endpointPath"));
        return policy.hash(contract);
    }

    public static String invocationName(String projectCode, String methodCode) {
        return (projectCode + "_" + methodCode).replaceAll("[^A-Za-z0-9_]+", "_").replaceAll("_+", "_");
    }

    public String bindingHash(CapabilityRegistration declaration) {
        ObjectNode binding = json.createObjectNode();
        binding.put("httpMethod", declaration.httpMethod());
        binding.put("baseUrl", declaration.baseUrl());
        binding.put("contextPath", declaration.contextPath());
        binding.put("endpointPath", declaration.endpointPath());
        return policy.hash(binding);
    }

    public JsonNode captureState(String qualifiedName) {
        return captureAsset(find(qualifiedName).orElse(null));
    }

    public JsonNode captureAsset(BusinessMethodAssetEntity asset) {
        if (asset == null) return json.getNodeFactory().nullNode();
        ObjectNode state = json.createObjectNode();
        state.put("id", asset.getId());
        state.put("qualifiedName", asset.getQualifiedName());
        if (asset.getAcceptedRevisionId() == null) state.putNull("acceptedRevisionId");
        else state.put("acceptedRevisionId", asset.getAcceptedRevisionId());
        state.put("status", asset.getStatus());
        state.put("enabled", Boolean.TRUE.equals(asset.getEnabled()));
        return state;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void restore(String qualifiedName, JsonNode state) {
        BusinessMethodAssetEntity asset = find(qualifiedName).orElse(null);
        rejectLegacyRemoval(asset);
        if (state == null || state.isNull()) {
            if (asset != null) {
                asset.setAcceptedRevisionId(null);
                asset.setStatus("UNACCEPTED");
                asset.setEnabled(false);
                asset.setUpdatedAt(LocalDateTime.now());
                assets.updateById(asset);
            }
            return;
        }
        if (asset == null || !state.isObject() || state.path("id").asLong(-1) != asset.getId()
                || !Objects.equals(qualifiedName, state.path("qualifiedName").asText())) {
            throw new IllegalArgumentException("业务方法回滚状态与当前稳定资产不一致");
        }
        JsonNode revisionId = state.get("acceptedRevisionId");
        asset.setAcceptedRevisionId(revisionId == null || revisionId.isNull() ? null : revisionId.asLong());
        if (asset.getAcceptedRevisionId() != null) {
            CapabilityRegistration declaration = acceptedDeclaration(asset);
            asset.setTitle(declaration.title());
            asset.setDescription(declaration.description());
            asset.setSideEffect(CapabilityChangePolicy.sideEffect(declaration.sideEffect()));
        }
        String status = state.path("status").asText();
        if (!List.of("ACCEPTED", "UNACCEPTED").contains(status)) {
            throw new IllegalArgumentException("业务方法回滚状态无效");
        }
        asset.setStatus(status);
        asset.setEnabled(state.path("enabled").asBoolean(false));
        asset.setUpdatedAt(LocalDateTime.now());
        assets.updateById(asset);
    }

    private static void rejectLegacyRemoval(BusinessMethodAssetEntity asset) {
        // Until the offline upgrade is complete an old tombstone must never regain its original
        // identity through a same-name declaration or an earlier acceptance rollback.
        if (asset != null && "REMOVED".equals(asset.getStatus())) {
            throw new IllegalStateException("请先完成旧版已移除业务方法清理，再重新同步");
        }
    }

    private CapabilityRegistration declaration(CapabilitySnapshotEntity snapshot, String methodCode) {
        return declaration(declarations(snapshot), methodCode);
    }

    private CapabilityRegistration declaration(Map<String, CapabilityRegistration> registrations, String methodCode) {
        var registration = registrations.get(methodCode);
        if (registration == null) throw new IllegalStateException("快照中的业务方法必须唯一存在");
        return registration;
    }

    private Map<String, CapabilityRegistration> declarations(CapabilitySnapshotEntity snapshot) {
        try {
            CapabilitySyncRequest request = json.readValue(snapshot.getPayloadJson(), CapabilitySyncRequest.class);
            var result = new LinkedHashMap<String, CapabilityRegistration>();
            if (request.capabilities() != null) {
                for (var registration : request.capabilities()) {
                    if (registration != null && result.put(registration.name(), registration) != null) {
                        throw new IllegalStateException("快照中的业务方法必须唯一存在");
                    }
                }
            }
            return result;
        } catch (IllegalStateException invalid) {
            throw invalid;
        } catch (Exception invalid) {
            throw new IllegalStateException("业务方法来源快照无法读取", invalid);
        }
    }
}
