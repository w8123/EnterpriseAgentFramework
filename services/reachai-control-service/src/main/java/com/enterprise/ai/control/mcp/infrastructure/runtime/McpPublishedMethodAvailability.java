package com.enterprise.ai.control.mcp.infrastructure.runtime;

import com.enterprise.ai.common.capability.InternalToolContracts;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.client.capability.CapabilityProxyClient;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationRevision;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;

/** Intersect published methods with current owner facts. Never replace or expand a frozen contract. */
@Component
@Slf4j
@RequiredArgsConstructor
public class McpPublishedMethodAvailability {
    private final CapabilityProjectOnboardingClient projects;
    private final CapabilityProxyClient capability;

    public McpPublicationRevision current(McpPublicationRevision revision) {
        return current(List.of(revision)).get(0);
    }

    public List<McpPublicationRevision> current(List<McpPublicationRevision> revisions) {
        Map<String, Set<String>> groups = new LinkedHashMap<>();
        for (var revision : revisions) {
            for (var tool : revision.tools()) {
                if (tool.sourceKind() != McpPublicationItemKind.CAPABILITY) continue;
                String ref = tool.sourceRef();
                int split = ref.indexOf(':');
                if (split > 0) groups.computeIfAbsent(ref.substring(0, split), key -> new LinkedHashSet<>()).add(ref);
            }
        }
        var live = new HashMap<String, Map<String, Object>>();
        groups.forEach((code, names) -> {
            try {
                Map<String, Object> owner = projects.getProjectByCode(code);
                if (owner == null || !code.equals(owner.get("projectCode"))) return;
                // Only the lookup summary can bind the project for this batch.
                Long id = CapabilityProjectOnboardingClient.summaryProjectId(owner);
                if (id == null) return;
                var refs = List.copyOf(names);
                for (int from = 0; from < refs.size(); from += InternalToolContracts.BATCH_SIZE) {
                    var batch = refs.subList(from, Math.min(from + InternalToolContracts.BATCH_SIZE, refs.size()));
                    var result = capability.internalToolContracts(new InternalToolContracts.Request(
                            id.longValue(), code, batch, List.of(), false));
                    if (result == null || result.projectId() != id.longValue()
                            || !code.equals(result.projectCode()) || result.methods() == null) continue;
                    for (String ref : batch) {
                        var row = result.methods().get(ref);
                        if (row != null && id.equals(CapabilityItemContractResolver.positiveId(row.get("projectId")))
                                && code.equals(row.get("projectCode"))
                                && ref.equals(row.get("qualifiedName")) && "BUSINESS_METHOD".equals(row.get("assetType"))
                                && Boolean.TRUE.equals(row.get("enabled")) && "READY".equals(row.get("sourceAvailability"))) {
                            live.put(ref, row);
                        }
                    }
                }
            } catch (RuntimeException unavailable) {
                log.warn("Cannot verify published business methods for project {}: {}", code, unavailable.getClass().getSimpleName());
            }
        });
        return revisions.stream().map(revision -> {
            var tools = new ArrayList<McpToolProjection>();
            for (var tool : revision.tools()) {
                if (tool.sourceKind() != McpPublicationItemKind.CAPABILITY) {
                    tools.add(tool);
                    continue;
                }
                var row = live.get(tool.sourceRef());
                if (row != null && tool.businessMethodAssetId() != null
                        && tool.businessMethodAssetId().equals(CapabilityItemContractResolver.positiveId(row.get("assetId")))
                        && tool.capabilityContractHash() != null
                        && tool.capabilityContractHash().equals(row.get("contractHash"))) {
                    tools.add(tool);
                }
            }
            return tools.equals(revision.tools()) ? revision : new McpPublicationRevision(revision.id(),
                    revision.publicationId(), revision.revisionNo(), tools, revision.riskSummaryJson(), revision.publishedAt());
        }).toList();
    }
}
