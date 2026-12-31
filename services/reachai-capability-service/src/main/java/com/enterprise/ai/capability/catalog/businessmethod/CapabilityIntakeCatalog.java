package com.enterprise.ai.capability.catalog.businessmethod;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectToolEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectToolMapper;
import com.enterprise.ai.agent.capability.catalog.tool.definition.ToolDefinitionEntity;
import com.enterprise.ai.agent.capability.catalog.tool.definition.ToolDefinitionMapper;
import com.enterprise.ai.agent.registry.RegistryContracts.CapabilityRegistration;
import com.enterprise.ai.capability.registry.RegistryQueryBatches;
import org.springframework.util.StringUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** A pre-write view of the project and competing invocation names, scoped to one locked intake. */
public final class CapabilityIntakeCatalog {
    public record Projection(ScanProjectToolEntity scan, ToolDefinitionEntity tool) {
        public Long toolId() {
            return scan != null ? scan.getGlobalToolDefinitionId() : tool == null ? null : tool.getId();
        }
    }

    private final ScanProjectEntity project;
    private final Map<String, ScanProjectToolEntity> scansByLocation = new HashMap<>();
    private final Map<String, ScanProjectToolEntity> scansByName = new HashMap<>();
    private final Map<String, ScanProjectToolEntity> scansByIdentity = new HashMap<>();
    private final Map<Long, ToolDefinitionEntity> byId = new HashMap<>();
    private final Map<String, ToolDefinitionEntity> byIdentity = new HashMap<>();
    private final Map<String, ToolDefinitionEntity> byName = new HashMap<>();
    private final Map<String, ToolDefinitionEntity> byLocation = new HashMap<>();

    public CapabilityIntakeCatalog(ScanProjectEntity project, List<CapabilityRegistration> registrations,
                                   ScanProjectToolMapper scans, ToolDefinitionMapper tools) {
        this.project = project;
        var rows = scans.selectList(Wrappers.<ScanProjectToolEntity>lambdaQuery()
                .eq(ScanProjectToolEntity::getProjectId, project.getId()));
        for (var row : rows) {
            index(scansByLocation, row.getSourceLocation(), row);
            index(scansByName, row.getName(), row);
            index(scansByIdentity, row.getSourceQualifiedName(), row);
        }
        tools.selectList(Wrappers.<ToolDefinitionEntity>lambdaQuery()
                .eq(ToolDefinitionEntity::getProjectId, project.getId())).forEach(this::index);
        // A stale foreign link or a global name owned by another project must never be overwritten.
        var linked = rows.stream().map(ScanProjectToolEntity::getGlobalToolDefinitionId)
                .filter(id -> id != null && !byId.containsKey(id)).distinct().toList();
        for (var ids : RegistryQueryBatches.chunks(linked)) {
            tools.selectBatchIds(ids).forEach(this::index);
        }
        for (var batch : RegistryQueryBatches.chunks(registrations)) {
            var names = batch.stream().map(r -> BusinessMethodAssetStore.invocationName(project.getProjectCode(), r.name())).toList();
            var identities = batch.stream().map(r -> project.getProjectCode() + ":" + r.name()).toList();
            tools.selectList(Wrappers.<ToolDefinitionEntity>lambdaQuery()
                    .and(w -> w.ne(ToolDefinitionEntity::getProjectId, project.getId()).or().isNull(ToolDefinitionEntity::getProjectId))
                    .and(w -> w.in(ToolDefinitionEntity::getName, names).or().in(ToolDefinitionEntity::getQualifiedName, identities)))
                    .forEach(this::index);
        }
    }

    private static <T> void index(Map<String, T> map, String key, T value) {
        if (StringUtils.hasText(key)) map.putIfAbsent(key.toLowerCase(Locale.ROOT), value);
    }

    private void index(ToolDefinitionEntity tool) {
        if (byId.putIfAbsent(tool.getId(), tool) != null) return;
        index(byIdentity, tool.getQualifiedName(), tool);
        index(byName, tool.getName(), tool);
        if (Objects.equals(project.getId(), tool.getProjectId())) index(byLocation, tool.getSourceLocation(), tool);
    }

    public Projection lookup(String qualifiedName, String storageName, boolean deleted) {
        String key = qualifiedName.toLowerCase(Locale.ROOT);
        String location = "sdk:" + key;
        String name = storageName.toLowerCase(Locale.ROOT);
        var scan = deleted ? scansByIdentity.get(key) : scansByLocation.getOrDefault(location, scansByName.get(name));
        var tool = scan == null ? null : byId.get(scan.getGlobalToolDefinitionId());
        if (tool == null) tool = byIdentity.get(key);
        if (!deleted) {
            if (tool == null) tool = byName.getOrDefault(name, byLocation.get(location));
            if (scan != null && StringUtils.hasText(scan.getSourceQualifiedName())
                    && !qualifiedName.equals(scan.getSourceQualifiedName())
                    || tool != null && (tool.getProjectId() != null && !Objects.equals(project.getId(), tool.getProjectId())
                    || StringUtils.hasText(tool.getQualifiedName()) && !qualifiedName.equals(tool.getQualifiedName()))
                    || byName.containsKey(name) && byName.get(name) != tool
                    || byIdentity.containsKey(key) && byIdentity.get(key) != tool) {
                throw new IllegalArgumentException("能力调用标识已被其他能力占用: " + storageName);
            }
        }
        return new Projection(scan, tool);
    }
}
