package com.enterprise.ai.control.mcp.application.publication;

import com.enterprise.ai.control.mcp.application.CompositeMcpItemContractResolver;
import com.enterprise.ai.control.mcp.application.port.McpPublicationRepository;
import com.enterprise.ai.control.mcp.domain.publication.McpPublication;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItem;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;

/**
 * Publish-time gate: every enabled item must resolve, IRREVERSIBLE tools must be
 * explicitly acknowledged, and Workflow items must pin a resolvable version.
 */
@Service
public class McpPrecheckService {

    private final McpPublicationRepository publicationRepository;
    private final CompositeMcpItemContractResolver contractResolver;

    public McpPrecheckService(McpPublicationRepository publicationRepository,
                              CompositeMcpItemContractResolver contractResolver) {
        this.publicationRepository = publicationRepository;
        this.contractResolver = contractResolver;
    }

    public List<McpToolProjection> resolveEnabledItems(McpPublication publication) {
        return resolveEnabledItems(publication, null);
    }

    private record Source(McpPublicationItemKind kind, String ref) {}

    /** Only the server resolver can construct this short-lived snapshot. Missing evidence fails closed. */
    public static final class PreparedSources {
        private final Map<Source, McpToolProjection> sources;

        private PreparedSources(Map<Source, McpToolProjection> sources) {
            this.sources = Map.copyOf(sources);
        }

        public McpToolProjection capability(String ref) {
            return require(McpPublicationItemKind.CAPABILITY, ref);
        }

        private McpToolProjection require(McpPublicationItemKind kind, String ref) {
            var projection = sources.get(new Source(kind, ref));
            if (projection == null) throw new IllegalStateException("待发布能力已变化，请重新核对员工发布");
            return projection;
        }
    }

    public PreparedSources prepare(List<McpPublicationItem> current, Set<String> capabilityRefs) {
        Map<Source, McpToolProjection> sources = new LinkedHashMap<>();
        for (String ref : capabilityRefs) sources.put(new Source(McpPublicationItemKind.CAPABILITY, ref),
                contractResolver.resolve(McpPublicationItemKind.CAPABILITY, ref));
        for (var item : current) {
            if (item.enabled()) sources.computeIfAbsent(new Source(item.sourceKind(), item.sourceRef()),
                    key -> contractResolver.resolve(key.kind(), key.ref()));
        }
        return new PreparedSources(sources);
    }

    List<McpToolProjection> resolveEnabledItems(McpPublication publication, PreparedSources prepared) {
        List<McpToolProjection> resolved = new ArrayList<>();
        for (McpPublicationItem item : publicationRepository.findItems(publication.id())) {
            if (!item.enabled()) {
                continue;
            }
            McpToolProjection source = prepared == null ? contractResolver.resolve(item.sourceKind(), item.sourceRef())
                    : prepared.require(item.sourceKind(), item.sourceRef());
            McpToolProjection projected = applyOverrides(source, item);
            if (!projected.hasTrustedRiskContract()) {
                throw new com.enterprise.ai.control.mcp.domain.McpDomainException(
                        "MCP_TOOL_RISK_UNRESOLVABLE", "无法核验能力风险，请先核对并重新发布来源: " + item.sourceRef());
            }
            if (projected.riskLevel() == null || projected.riskLevel().isBlank()
                    || "UNKNOWN".equalsIgnoreCase(projected.riskLevel())) {
                throw new com.enterprise.ai.control.mcp.domain.McpDomainException(
                        "MCP_TOOL_RISK_UNRESOLVABLE",
                        "riskLevel must be explicit before publishing: " + item.sourceRef());
            }
            resolved.add(projected);
        }
        return resolved;
    }

    public boolean containsIrreversible(List<McpToolProjection> tools) {
        return tools.stream().anyMatch(tool -> "IRREVERSIBLE".equalsIgnoreCase(tool.riskLevel() == null
                ? "" : tool.riskLevel()));
    }

    static McpToolProjection applyOverrides(McpToolProjection source, McpPublicationItem item) {
        String name = item.alias() == null || item.alias().isBlank() ? source.name() : item.alias();
        String description = item.descriptionOverride() == null || item.descriptionOverride().isBlank()
                ? source.description() : item.descriptionOverride();
        String riskLevel = item.riskLevelOverride() == null || item.riskLevelOverride().isBlank()
                ? source.riskLevel() : item.riskLevelOverride();
        return new McpToolProjection(
                name,
                description,
                source.inputSchemaJson(),
                source.sourceKind(),
                source.sourceRef(),
                source.workflowVersionId(),
                riskLevel,
                source.capabilityContractHash(),
                source.minimumRiskLevel(),
                source.riskContractVersion(), source.sdkWorkflow(), null, source.businessMethodAssetId());
    }
}
