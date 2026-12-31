package com.enterprise.ai.capability.catalog.businessmethod;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectMapper;
import com.enterprise.ai.capability.registry.CapabilityChangeLifecycle;
import com.enterprise.ai.capability.registry.CapabilitySourceStateEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Optional;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class BusinessMethodCatalogService {
    private final BusinessMethodAssetMapper assets;
    private final BusinessMethodAssetStore store;
    private final ScanProjectMapper projects;
    private final CapabilityChangeLifecycle lifecycle;

    public IPage<BusinessMethodDefinition> page(int current, int size, String keyword, Boolean enabled, Long projectId) {
        var query = Wrappers.<BusinessMethodAssetEntity>lambdaQuery()
                .isNotNull(BusinessMethodAssetEntity::getAcceptedRevisionId)
                .eq(BusinessMethodAssetEntity::getStatus, "ACCEPTED");
        if (projectId != null) query.eq(BusinessMethodAssetEntity::getProjectId, projectId);
        if (enabled != null) query.eq(BusinessMethodAssetEntity::getEnabled, enabled);
        if (StringUtils.hasText(keyword)) {
            String term = keyword.trim();
            query.and(q -> q.like(BusinessMethodAssetEntity::getMethodCode, term)
                    .or().like(BusinessMethodAssetEntity::getQualifiedName, term)
                    .or().like(BusinessMethodAssetEntity::getTitle, term)
                    .or().like(BusinessMethodAssetEntity::getDescription, term));
        }
        query.orderByAsc(BusinessMethodAssetEntity::getTitle).orderByAsc(BusinessMethodAssetEntity::getQualifiedName);
        IPage<BusinessMethodAssetEntity> result = assets.selectPage(
                new Page<>(Math.max(1, current), Math.min(100, Math.max(1, size)), true), query);
        List<BusinessMethodAssetEntity> rows = result.getRecords();
        Map<Long, BusinessMethodAssetStore.AcceptedSource> accepted = store.acceptedSources(rows);
        Map<Long, ScanProjectEntity> projectById = rows.isEmpty() ? Map.of()
                : projects.selectBatchIds(rows.stream().map(BusinessMethodAssetEntity::getProjectId).distinct().toList())
                .stream().collect(Collectors.toMap(ScanProjectEntity::getId, Function.identity()));
        Map<String, CapabilitySourceStateEntity> sources = lifecycle.sourceStates(rows.stream()
                .map(BusinessMethodAssetEntity::getQualifiedName).distinct().toList());
        return result.convert(asset -> definition(asset, accepted.get(asset.getId()), projectById.get(asset.getProjectId()),
                sources.get(asset.getQualifiedName())));
    }

    /** Project tools are derived from current owner facts, independently of scan and tool projections. */
    public List<BusinessMethodDefinition> readyForProject(ScanProjectEntity project) {
        var rows = store.inventory(project.getId()).stream()
                .filter(asset -> Boolean.TRUE.equals(asset.getEnabled()))
                .sorted(java.util.Comparator.comparing(BusinessMethodAssetEntity::getId))
                .toList();
        var accepted = store.acceptedSources(rows);
        var sources = lifecycle.sourceStates(rows.stream().map(BusinessMethodAssetEntity::getQualifiedName).toList());
        return rows.stream()
                .map(asset -> definition(asset, accepted.get(asset.getId()), project, sources.get(asset.getQualifiedName())))
                .filter(method -> "READY".equals(method.sourceAvailability()))
                .toList();
    }

    public List<BusinessMethodDefinition> findByQualifiedNames(long projectId, String projectCode, List<String> names) {
        if (names.isEmpty()) return List.of();
        var project = projects.selectById(projectId);
        if (project == null || !projectCode.equals(project.getProjectCode())) return List.of();
        var rows = assets.selectList(Wrappers.<BusinessMethodAssetEntity>lambdaQuery()
                .eq(BusinessMethodAssetEntity::getProjectId, projectId)
                .eq(BusinessMethodAssetEntity::getProjectCode, projectCode)
                .in(BusinessMethodAssetEntity::getQualifiedName, names)
                .isNotNull(BusinessMethodAssetEntity::getAcceptedRevisionId)
                .eq(BusinessMethodAssetEntity::getStatus, "ACCEPTED"));
        var accepted = store.acceptedSources(rows);
        var sources = lifecycle.sourceStates(names);
        return rows.stream().filter(row -> names.contains(row.getQualifiedName())
                        && projectCode.equals(row.getProjectCode()) && accepted.containsKey(row.getId()))
                .map(row -> definition(row, accepted.get(row.getId()), project, sources.get(row.getQualifiedName())))
                .toList();
    }

    public Optional<BusinessMethodDefinition> find(String reference) {
        if (!StringUtils.hasText(reference)) return Optional.empty();
        String value = reference.trim();
        return Optional.ofNullable(assets.selectOne(Wrappers.<BusinessMethodAssetEntity>lambdaQuery()
                .isNotNull(BusinessMethodAssetEntity::getAcceptedRevisionId)
                .eq(BusinessMethodAssetEntity::getStatus, "ACCEPTED")
                .and(q -> q.eq(BusinessMethodAssetEntity::getQualifiedName, value)
                        .or().eq(BusinessMethodAssetEntity::getInvocationName, value))))
                .map(this::definition);
    }

    private BusinessMethodDefinition definition(BusinessMethodAssetEntity asset) {
        var accepted = store.acceptedSources(List.of(asset)).get(asset.getId());
        ScanProjectEntity project = projects.selectById(asset.getProjectId());
        CapabilitySourceStateEntity source = lifecycle.sourceState(asset.getQualifiedName());
        return definition(asset, accepted, project, source);
    }

    private BusinessMethodDefinition definition(BusinessMethodAssetEntity asset, BusinessMethodAssetStore.AcceptedSource accepted,
                                                 ScanProjectEntity project, CapabilitySourceStateEntity source) {
        var revision = accepted.revision();
        var observation = source == null || project == null ? null : new BusinessMethodDefinition.Observation(
                source.getProjectId(), source.getProjectCode(), source.getSourceContractHash(),
                source.getAcceptedContractHash(), source.getAvailability());
        String availability = BusinessMethodDefinition.sourceAvailability(asset.getProjectId(),
                project == null ? null : project.getProjectCode(), asset.getProjectCode(), asset.getStatus(),
                revision.getInvocationHash(), observation);
        return new BusinessMethodDefinition(asset, revision, accepted.declaration(), project == null ? null : project.getName(),
                availability, accepted.serviceCode());
    }
}
