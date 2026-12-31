package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.runtime.agent.RuntimeAgentPublishedWorkflowToolQuery;
import com.enterprise.ai.runtime.agent.RuntimeAgentPublishedWorkflowToolQuery.Binding;
import com.enterprise.ai.runtime.runops.RuntimeWorkflowRunMetricsQuery;
import com.enterprise.ai.runtime.runops.RuntimeWorkflowRunMetricsQuery.Metrics;
import com.enterprise.ai.runtime.workflow.RuntimePublishedPageWorkflowQuery;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowPageActionReferenceQuery;
import org.springframework.stereotype.Service;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** Composes the internal page-workbench response from domain-owned queries. */
@Service
public class RuntimePageWorkbenchPublishedQueryService {
    private final RuntimePublishedPageWorkflowQuery workflows;
    private final RuntimeAgentPublishedWorkflowToolQuery agentTools;
    private final RuntimeWorkflowRunMetricsQuery runMetrics;
    private final RuntimeWorkflowPageActionReferenceQuery actionReferences;

    public RuntimePageWorkbenchPublishedQueryService(RuntimePublishedPageWorkflowQuery workflows,
                                                     RuntimeAgentPublishedWorkflowToolQuery agentTools,
                                                     RuntimeWorkflowRunMetricsQuery runMetrics,
                                                     RuntimeWorkflowPageActionReferenceQuery actionReferences) {
        this.workflows = workflows;
        this.agentTools = agentTools;
        this.runMetrics = runMetrics;
        this.actionReferences = java.util.Objects.requireNonNull(actionReferences);
    }

    public List<PublishedWorkflowView> list(String projectCode, String pageKey) {
        List<PublishedWorkflowView> results = new ArrayList<>();
        for (var workflow : workflows.list(projectCode, pageKey)) {
            Binding activeTool = agentTools.findPublishedBinding(workflow.workflowId(), workflow.workflowVersionId()).orElse(null);
            if (activeTool == null) {
                continue;
            }
            Metrics metrics = runMetrics.recent(workflow.workflowId());
            results.add(new PublishedWorkflowView(
                    workflow.pageKey(),
                    workflow.workflowId(),
                    workflow.workflowKeySlug(),
                    workflow.workflowName(),
                    workflow.workflowDescription(),
                    workflow.workflowStatus(),
                    workflow.workflowVersionId(),
                    workflow.workflowVersion(),
                    workflow.publishedBy(),
                    workflow.publishedAt(),
                    activeTool.agentId(),
                    activeTool.agentKeySlug(),
                    activeTool.agentName(),
                    activeTool.agentConfigVersionId(),
                    activeTool.agentConfigVersion(),
                    activeTool.modelInstanceId(),
                    activeTool.toolName(),
                    activeTool.riskLevel(),
                    activeTool.permissionKey(),
                    metrics.callCount(),
                    metrics.successRate(),
                    metrics.latestCallAt(),
                    metrics.latestStatus(),
                    metrics.latestTraceId()));
        }
        return results;
    }

    public List<PageActionReferenceView> listActionReferences(String projectCode, String pageKey, String actionKey) {
        List<PageActionReferenceView> results = new ArrayList<>();
        for (var hit : actionReferences.list(projectCode, pageKey, actionKey)) {
            Binding binding = hit.workflowVersionId() == null ? null
                    : agentTools.findPublishedBinding(hit.workflowId(), hit.workflowVersionId()).orElse(null);
            results.add(new PageActionReferenceView(
                    binding == null ? null : binding.agentId(),
                    binding == null ? null : binding.agentName(),
                    binding == null ? null : binding.agentKeySlug(),
                    hit.workflowId(),
                    hit.workflowKeySlug(),
                    hit.workflowName(),
                    hit.workflowProjectCode(),
                    hit.workflowStatus(),
                    hit.workflowVersionId(),
                    hit.workflowVersion(),
                    hit.graphSource(),
                    hit.nodeId(),
                    hit.nodeName(),
                    hit.projectCode(),
                    hit.pageKey(),
                    hit.actionKey()));
        }
        return List.copyOf(results);
    }

    public record PageActionReferenceView(
            String agentId,
            String agentName,
            String agentKeySlug,
            String workflowId,
            String workflowKeySlug,
            String workflowName,
            String workflowProjectCode,
            String workflowStatus,
            Long workflowVersionId,
            String workflowVersion,
            String graphSource,
            String nodeId,
            String nodeName,
            String projectCode,
            String pageKey,
            String actionKey) {
    }

    public record PublishedWorkflowView(
            String pageKey,
            String workflowId,
            String workflowKeySlug,
            String workflowName,
            String workflowDescription,
            String workflowStatus,
            Long workflowVersionId,
            String workflowVersion,
            String publishedBy,
            LocalDateTime publishedAt,
            String agentId,
            String agentKeySlug,
            String agentName,
            Long agentConfigVersionId,
            Integer agentConfigVersion,
            String modelInstanceId,
            String toolName,
            String riskLevel,
            String permissionKey,
            int recentCallCount,
            Double successRate,
            LocalDateTime latestCallAt,
            String latestCallStatus,
            String latestTraceId) {
    }
}
