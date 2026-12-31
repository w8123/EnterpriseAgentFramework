package com.enterprise.ai.capability.registry;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.registry.CapabilityDiffItemEntity;
import com.enterprise.ai.agent.registry.CapabilityDiffItemMapper;
import com.enterprise.ai.agent.registry.CapabilitySnapshotEntity;
import com.enterprise.ai.agent.registry.CapabilitySnapshotMapper;
import com.enterprise.ai.agent.registry.RegistryContracts.CapabilityRegistration;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Called inside the project-locked registry transaction; observations are never inferred from decisions. */
@Service
@RequiredArgsConstructor
public class CapabilityChangeLifecycle {
    private final CapabilitySnapshotMapper snapshots;
    private final CapabilityDiffItemMapper differences;
    private final CapabilitySourceStateMapper sources;
    private final CapabilityChangePolicy policy;
    private final CapabilitySyncReceiptMapper receipts;

    /** Resolve the project-wide request identity before considering newer observations. */
    public CapabilitySyncReceiptEntity existingReceipt(Long projectId, String syncId, String mode, String contentHash) {
        if (syncId.length() > 64) throw new IllegalArgumentException("同步标识不能超过 64 个字符");
        CapabilitySyncReceiptEntity receipt = receipts.selectOne(Wrappers.<CapabilitySyncReceiptEntity>lambdaQuery()
                .eq(CapabilitySyncReceiptEntity::getProjectId, projectId)
                .eq(CapabilitySyncReceiptEntity::getSyncId, syncId));
        if (receipt != null && (!contentHash.equals(receipt.getContentHash()) || !mode.equals(receipt.getIntakeMode()))) {
            throw new IllegalArgumentException("同一同步标识不能用于不同内容或来源，请使用新的同步标识");
        }
        return receipt;
    }

    /** A new request may refresh only the most recent observation in this partition. */
    public CapabilitySnapshotEntity findRepeat(Long projectId, String mode, String contentHash, String serviceCode) {
        var latest = snapshots.selectOne(Wrappers.<CapabilitySnapshotEntity>lambdaQuery()
                .select(CapabilitySnapshotEntity::getId, CapabilitySnapshotEntity::getSyncId,
                        CapabilitySnapshotEntity::getContentHash, CapabilitySnapshotEntity::getIntakeMode,
                        CapabilitySnapshotEntity::getStatus, CapabilitySnapshotEntity::getReportCount)
                .eq(CapabilitySnapshotEntity::getProjectId, projectId)
                .eq(CapabilitySnapshotEntity::getIntakeMode, mode)
                .isNull(serviceCode == null, CapabilitySnapshotEntity::getServiceCode)
                .eq(serviceCode != null, CapabilitySnapshotEntity::getServiceCode, serviceCode)
                .orderByDesc(CapabilitySnapshotEntity::getId).last("LIMIT 1"));
        if (latest == null || !contentHash.equals(latest.getContentHash())) return null;
        if ("SOURCE".equals(mode) && differences.selectCount(Wrappers.<CapabilityDiffItemEntity>lambdaQuery()
                .eq(CapabilityDiffItemEntity::getSnapshotId, latest.getId())
                .eq(CapabilityDiffItemEntity::getReviewStatus, "ROLLED_BACK")) > 0) return null;
        snapshots.update(null, Wrappers.<CapabilitySnapshotEntity>lambdaUpdate()
                .eq(CapabilitySnapshotEntity::getId, latest.getId())
                .set(CapabilitySnapshotEntity::getReportCount, latest.getReportCount() + 1)
                .set(CapabilitySnapshotEntity::getLastSeenAt, LocalDateTime.now()));
        return latest;
    }

    public void recordSyncIdentity(Long projectId, String syncId, CapabilitySnapshotEntity snapshot) {
        var receipt = new CapabilitySyncReceiptEntity();
        receipt.setProjectId(projectId); receipt.setSyncId(syncId); receipt.setSnapshotId(snapshot.getId());
        receipt.setIntakeMode(snapshot.getIntakeMode()); receipt.setContentHash(snapshot.getContentHash());
        receipt.setCreatedAt(LocalDateTime.now());
        receipts.insert(receipt);
    }

    public Map<String, Object> decisionImpact(CapabilityChangePolicy.Decision decision) {
        Map<String, Object> impact = new LinkedHashMap<>();
        impact.put("policyVersion", CapabilityChangePolicy.VERSION);
        impact.put("reasonCode", decision.reasonCode());
        impact.put("reason", decision.reason());
        impact.put("automatic", decision.automatic());
        impact.put("runtimeEvidence", "UNKNOWN");
        impact.put("publicationEvidence", "UNKNOWN");
        return impact;
    }

    public void beginSourceObservation(Long projectId, String serviceCode) {
        List<CapabilitySnapshotEntity> pending = snapshots.selectList(Wrappers.<CapabilitySnapshotEntity>lambdaQuery()
                .select(CapabilitySnapshotEntity::getId, CapabilitySnapshotEntity::getServiceCode)
                .eq(CapabilitySnapshotEntity::getProjectId, projectId)
                .eq(CapabilitySnapshotEntity::getIntakeMode, "SOURCE")
                .in(CapabilitySnapshotEntity::getStatus, List.of("PENDING", "PARTIAL")));
        Set<Long> matchingSnapshotIds = pending.stream().filter(s -> matchesService(s, serviceCode))
                .map(CapabilitySnapshotEntity::getId).collect(Collectors.toSet());
        for (var batch : RegistryQueryBatches.chunks(matchingSnapshotIds)) {
            snapshots.update(null, Wrappers.<CapabilitySnapshotEntity>lambdaUpdate()
                    .eq(CapabilitySnapshotEntity::getProjectId, projectId)
                    .in(CapabilitySnapshotEntity::getId, batch)
                    .set(CapabilitySnapshotEntity::getStatus, "SUPERSEDED")
                    .set(CapabilitySnapshotEntity::getUpdatedAt, LocalDateTime.now()));
        }

        // Pending items can outlive their parent snapshot's pending status.
        Set<Long> itemSnapshots = differences.selectList(Wrappers.<CapabilityDiffItemEntity>lambdaQuery()
                .select(CapabilityDiffItemEntity::getSnapshotId)
                .eq(CapabilityDiffItemEntity::getProjectId, projectId)
                .eq(CapabilityDiffItemEntity::getIntakeMode, "SOURCE")
                .eq(CapabilityDiffItemEntity::getReviewStatus, "PENDING"))
                .stream().map(CapabilityDiffItemEntity::getSnapshotId).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (itemSnapshots.isEmpty()) return;
        pending.forEach(s -> itemSnapshots.remove(s.getId()));
        matchingSnapshotIds.addAll(loadMatchingSnapshotIds(itemSnapshots, serviceCode));
        for (var batch : RegistryQueryBatches.chunks(matchingSnapshotIds)) {
            differences.update(null, Wrappers.<CapabilityDiffItemEntity>lambdaUpdate()
                    .eq(CapabilityDiffItemEntity::getProjectId, projectId)
                    .eq(CapabilityDiffItemEntity::getIntakeMode, "SOURCE")
                    .eq(CapabilityDiffItemEntity::getReviewStatus, "PENDING")
                    .in(CapabilityDiffItemEntity::getSnapshotId, batch)
                    .set(CapabilityDiffItemEntity::getReviewStatus, "SUPERSEDED")
                    .set(CapabilityDiffItemEntity::getUpdatedAt, LocalDateTime.now()));
        }
    }

    public void finishSourceObservation(Long projectId, CapabilitySnapshotEntity snapshot, String serviceCode) {
        // A previously proposed addition may disappear before ever entering the catalog.
        // It still ceases to be a current candidate and cannot retain a stale source observation.
        List<CapabilitySourceStateEntity> previous = sources.selectList(Wrappers.<CapabilitySourceStateEntity>lambdaQuery()
                .select(CapabilitySourceStateEntity::getId, CapabilitySourceStateEntity::getSnapshotId)
                .eq(CapabilitySourceStateEntity::getProjectId, projectId)
                .ne(CapabilitySourceStateEntity::getSnapshotId, snapshot.getId()));
        Set<Long> matching = loadMatchingSnapshotIds(previous.stream().map(CapabilitySourceStateEntity::getSnapshotId)
                .collect(Collectors.toSet()), serviceCode);
        List<Long> stateIds = previous.stream().filter(state -> matching.contains(state.getSnapshotId()))
                .map(CapabilitySourceStateEntity::getId).toList();
        for (var batch : RegistryQueryBatches.chunks(stateIds)) {
            sources.update(null, Wrappers.<CapabilitySourceStateEntity>lambdaUpdate()
                    .eq(CapabilitySourceStateEntity::getProjectId, projectId)
                    .in(CapabilitySourceStateEntity::getId, batch)
                    .set(CapabilitySourceStateEntity::getSnapshotId, snapshot.getId())
                    .set(CapabilitySourceStateEntity::getSourceContractHash, null)
                    .set(CapabilitySourceStateEntity::getAvailability, "SOURCE_MISSING")
                    .set(CapabilitySourceStateEntity::getObservedAt, LocalDateTime.now()));
        }
    }

    private Set<Long> loadMatchingSnapshotIds(Set<Long> ids, String serviceCode) {
        if (ids.isEmpty()) return Set.of();
        return RegistryQueryBatches.load(ids, batch -> snapshots.selectList(Wrappers.<CapabilitySnapshotEntity>lambdaQuery()
                        .select(CapabilitySnapshotEntity::getId, CapabilitySnapshotEntity::getServiceCode)
                        .in(CapabilitySnapshotEntity::getId, batch))).stream().filter(s -> matchesService(s, serviceCode))
                .map(CapabilitySnapshotEntity::getId).collect(Collectors.toSet());
    }

    private boolean matchesService(CapabilitySnapshotEntity snapshot, String serviceCode) {
        return Objects.equals(serviceCode, snapshot.getServiceCode());
    }

    public List<CapabilitySourceStateEntity> projectSourceStates(Long projectId) {
        return sources.selectList(Wrappers.<CapabilitySourceStateEntity>lambdaQuery()
                .eq(CapabilitySourceStateEntity::getProjectId, projectId));
    }

    Map<String, List<CapabilityDiffItemEntity>> previousCandidates(Long projectId) {
        return differences.selectList(Wrappers.<CapabilityDiffItemEntity>lambdaQuery()
                        .select(CapabilityDiffItemEntity::getId, CapabilityDiffItemEntity::getQualifiedName,
                                CapabilityDiffItemEntity::getReviewStatus, CapabilityDiffItemEntity::getCandidateHash,
                                CapabilityDiffItemEntity::getReviewNote)
                        .eq(CapabilityDiffItemEntity::getProjectId, projectId)
                        .eq(CapabilityDiffItemEntity::getIntakeMode, "SOURCE")
                        .in(CapabilityDiffItemEntity::getReviewStatus, List.of("PENDING", "IGNORED"))
                        .orderByDesc(CapabilityDiffItemEntity::getId)).stream()
                .collect(Collectors.groupingBy(CapabilityDiffItemEntity::getQualifiedName));
    }

    void prepareCandidate(CapabilitySnapshotEntity snapshot, CapabilityDiffItemEntity item,
                          CapabilityRegistration registration, List<CapabilityDiffItemEntity> previous) {
        item.setIntakeMode(snapshot.getIntakeMode());
        item.setCandidateHash(policy.hash(Arrays.asList(registration, item.getBeforeStateJson())));
        if (!"SOURCE".equals(snapshot.getIntakeMode())) {
            item.setReviewStatus("DIAGNOSTIC");
        } else {
            for (CapabilityDiffItemEntity old : previous) {
                if ("IGNORED".equals(old.getReviewStatus()) && item.getCandidateHash().equals(old.getCandidateHash())
                        && "PENDING".equals(item.getReviewStatus())) {
                    item.setReviewStatus("IGNORED");
                    item.setReviewNote(old.getReviewNote());
                }
                if ("PENDING".equals(old.getReviewStatus())) {
                    old.setReviewStatus("SUPERSEDED");
                    old.setUpdatedAt(LocalDateTime.now());
                    differences.updateById(old);
                }
            }
        }
    }

    void observeSource(ScanProjectEntity project, CapabilitySnapshotEntity snapshot, CapabilityDiffItemEntity item,
                       String sourceHash, String acceptedHash, CapabilitySourceStateEntity state) {
        if (state == null) {
            state = new CapabilitySourceStateEntity();
            state.setProjectId(project.getId());
            state.setProjectCode(project.getProjectCode());
            state.setQualifiedName(item.getQualifiedName());
        }
        state.setSnapshotId(snapshot.getId());
        state.setDiffItemId(item.getId());
        state.setSourceContractHash(sourceHash);
        state.setAcceptedContractHash(acceptedHash);
        state.setAvailability(availability(sourceHash, acceptedHash));
        state.setObservedAt(LocalDateTime.now());
        if (state.getId() == null) sources.insert(state);
        else sources.updateById(state);
    }

    public void assertCurrent(CapabilityDiffItemEntity item) {
        if (!"SOURCE".equals(item.getIntakeMode())) {
            throw new IllegalArgumentException("诊断与历史候选不改变目录，请从业务系统重新同步");
        }
        CapabilitySourceStateEntity state = sourceState(item.getQualifiedName());
        if (state == null || !Objects.equals(state.getDiffItemId(), item.getId())) {
            throw new IllegalArgumentException("该变化已被新的来源观察替代，请刷新当前待处理变化");
        }
    }

    public void updateAccepted(String qualifiedName, String contractHash) {
        CapabilitySourceStateEntity state = sourceState(qualifiedName);
        if (state == null) return; // A catalog rollback cannot invent a source observation.
        state.setAcceptedContractHash(contractHash);
        state.setAvailability(availability(state.getSourceContractHash(), contractHash));
        sources.updateById(state);
    }

    public CapabilitySourceStateEntity sourceState(String qualifiedName) {
        return sources.selectOne(Wrappers.<CapabilitySourceStateEntity>lambdaQuery()
                .eq(CapabilitySourceStateEntity::getQualifiedName, qualifiedName).last("limit 1"));
    }

    public Map<String, CapabilitySourceStateEntity> sourceStates(List<String> qualifiedNames) {
        if (qualifiedNames.isEmpty()) return Map.of();
        Map<String, CapabilitySourceStateEntity> result = new LinkedHashMap<>();
        for (CapabilitySourceStateEntity source : RegistryQueryBatches.load(qualifiedNames.stream().distinct().toList(), batch ->
                sources.selectList(Wrappers.<CapabilitySourceStateEntity>lambdaQuery()
                        .in(CapabilitySourceStateEntity::getQualifiedName, batch)))) {
            if (result.put(source.getQualifiedName(), source) != null) {
                throw new IllegalStateException("业务方法来源状态存在重复身份");
            }
        }
        return Map.copyOf(result);
    }

    private String availability(String sourceHash, String acceptedHash) {
        if (sourceHash == null) return "SOURCE_MISSING";
        if (acceptedHash == null) return "UNACCEPTED";
        return sourceHash.equals(acceptedHash) ? "READY" : "CONTRACT_DRIFT";
    }
}
