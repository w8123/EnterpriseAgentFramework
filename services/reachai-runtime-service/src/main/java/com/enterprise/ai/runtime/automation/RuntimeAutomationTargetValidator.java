package com.enterprise.ai.runtime.automation;

import com.enterprise.ai.agent.graph.AgentGraphNodeType;
import com.enterprise.ai.agent.graph.BusinessReadBinding;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.agent.graph.GraphSpecUserInputContract;
import com.enterprise.ai.runtime.agent.RuntimeAgentPublishedConfigQuery;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionType;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;

@Component
@RequiredArgsConstructor
final class RuntimeAutomationTargetValidator {

    private final RuntimeAgentPublishedConfigQuery agentTargets;
    private final RuntimeWorkflowExecutionQuery workflowTargets;
    private final RuntimeAutomationJsonSupport json;

    TargetSnapshot validate(RuntimeAutomationViews.TargetCommand command,
                            Long requestedProjectId,
                            String requestedProjectCode) {
        if (command == null || !StringUtils.hasText(command.id()) || command.versionId() == null) {
            throw RuntimeAutomationException.badRequest(
                    "AUTOMATION_TARGET_REQUIRED", "target id and exact published versionId are required");
        }
        String type = RuntimeAutomationTypes.upper(command.type());
        if (type == null || !RuntimeAutomationTypes.TARGET_TYPES.contains(type)) {
            throw RuntimeAutomationException.badRequest(
                    "AUTOMATION_TARGET_INVALID", "target.type must be AGENT or WORKFLOW");
        }
        return "AGENT".equals(type)
                ? validateAgent(command.id().trim(), command.versionId(), requestedProjectId, requestedProjectCode)
                : validateWorkflow(command.id().trim(), command.versionId(), requestedProjectId, requestedProjectCode);
    }

    private TargetSnapshot validateAgent(String id,
                                         Long versionId,
                                         Long requestedProjectId,
                                         String requestedProjectCode) {
        RuntimeAgentPublishedConfigQuery.Target target;
        try {
            target = agentTargets.resolve(id, versionId);
        } catch (RuntimeAgentPublishedConfigQuery.LookupFailure failure) {
            throw switch (failure.reason()) {
                case AGENT_UNAVAILABLE -> RuntimeAutomationException.badRequest(
                        "AUTOMATION_AGENT_UNAVAILABLE", "Agent must exist and be enabled");
                case VERSION_INVALID -> RuntimeAutomationException.badRequest(
                        "AUTOMATION_AGENT_VERSION_INVALID", "Agent version must be an exact published version");
            };
        }
        verifyProject(target.projectId(), target.projectCode(), requestedProjectId, requestedProjectCode);
        if (target.publishedAt() == null) {
            throw RuntimeAutomationException.badRequest(
                    "AUTOMATION_AGENT_VERSION_INVALID", "Agent version is missing its publication time");
        }
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("type", "AGENT");
        snapshot.put("id", target.agentId());
        snapshot.put("keySlug", target.keySlug());
        snapshot.put("name", target.name());
        snapshot.put("versionId", target.versionId());
        snapshot.put("versionNo", target.versionNo());
        snapshot.put("runtimeType", target.runtimeType());
        snapshot.put("publishedAt", target.publishedAt());
        snapshot.put("employeeOnly", target.employeeOnly());
        snapshot.put("hasInteraction", target.interactive());
        snapshot.put("configDigest", target.configDigest());
        var dependencies = new java.util.ArrayList<String>();
        var budget = new int[]{64};
        for (var ref : target.workflows()) {
            var child = validateWorkflow(ref.id(), ref.versionId(), requestedProjectId, requestedProjectCode, 1, budget);
            inherit(snapshot, child, dependencies);
        }
        snapshot.put("dependencies", dependencies);
        return new TargetSnapshot("AGENT", target.agentId(), target.versionId(),
                target.projectId(), target.projectCode(), Collections.unmodifiableMap(snapshot), fingerprint(snapshot));
    }

    private TargetSnapshot validateWorkflow(String id,
                                            Long versionId,
                                            Long requestedProjectId,
                                            String requestedProjectCode) {
        return validateWorkflow(id, versionId, requestedProjectId, requestedProjectCode, 0, new int[]{64});
    }

    private TargetSnapshot validateWorkflow(String id, Long versionId, Long projectId, String projectCode,
                                              int depth, int[] budget) {
        if (depth > 12 || --budget[0] < 0 || !StringUtils.hasText(id) || versionId == null) {
            throw RuntimeAutomationException.badRequest("AUTOMATION_DEPENDENCY_INVALID", "无法核实全部固定子流程，请检查引用深度和版本");
        }
        RuntimeWorkflowExecutionQuery.Target target;
        try {
            target = workflowTargets.resolveOne(id, versionId);
        } catch (RuntimeWorkflowExecutionQuery.LookupFailure failure) {
            throw switch (failure.reason()) {
                case WORKFLOW_UNAVAILABLE -> RuntimeAutomationException.badRequest(
                        "AUTOMATION_WORKFLOW_UNAVAILABLE", "Workflow must exist and be active");
                case VERSION_INVALID -> RuntimeAutomationException.badRequest(
                        "AUTOMATION_WORKFLOW_VERSION_INVALID", "Workflow version must be an exact published version");
            };
        }
        var workflow = target.workflow();
        var version = target.version();
        verifyProject(workflow.getProjectId(), workflow.getProjectCode(), projectId, projectCode);
        if (version.getPublishedAt() == null) {
            throw RuntimeAutomationException.badRequest(
                    "AUTOMATION_WORKFLOW_VERSION_INVALID", "Workflow version is missing its publication time");
        }
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("type", "WORKFLOW");
        snapshot.put("id", workflow.getId());
        snapshot.put("keySlug", workflow.getKeySlug());
        snapshot.put("name", workflow.getName());
        snapshot.put("versionId", version.getId());
        snapshot.put("version", version.getVersion());
        snapshot.put("executionEngine", workflow.getExecutionEngine());
        snapshot.put("publishedAt", version.getPublishedAt());
        snapshot.put("configDigest", json.fingerprint(java.util.Arrays.asList(
                version.getGraphSpecSnapshotJson(), version.getSnapshotJson())));
        if (!StringUtils.hasText(version.getGraphSpecSnapshotJson())) {
            throw RuntimeAutomationException.badRequest("AUTOMATION_WORKFLOW_SNAPSHOT_INVALID", "发布版缺少工作流快照");
        } else {
            try {
                GraphSpec graph = json.mapper().readValue(version.getGraphSpecSnapshotJson(), GraphSpec.class);
                var nodes = graph.getNodes() == null ? java.util.List.<GraphSpec.Node>of() : graph.getNodes();
                var fields = nodes.stream().filter(Objects::nonNull).filter(n -> "USER_INPUT".equals(n.getType()))
                        .flatMap(n -> GraphSpecUserInputContract.inputFields(n).stream()).toList();
                Map<String, Object> schema = graph.getInputSchema();
                if (schema == null || schema.isEmpty()) schema = GraphSpecUserInputContract.inputSchema(fields);
                // Do not expose editor config, expressions, defaults or graph internals.
                Map<String, String> properties = new LinkedHashMap<>();
                var defaulted = new java.util.HashSet<String>();
                if (schema.get("properties") instanceof Map<?, ?> props) {
                    props.forEach((key, prop) -> {
                        if (prop instanceof Map<?, ?> field && field.get("type") instanceof String type) {
                            properties.put(key.toString(), type);
                            if (field.get("default") != null) defaulted.add(key.toString());
                        }
                    });
                }
                snapshot.put("inputFields", properties);
                if (schema.get("required") instanceof java.util.List<?> required) {
                    snapshot.put("requiredFields", required.stream().filter(properties::containsKey)
                            .filter(key -> !defaulted.contains(key)).toList());
                }
                snapshot.put("fileOutput", nodes.stream().anyMatch(n -> n != null && "FILE_OUTPUT".equals(AgentGraphNodeType.normalize(n.getType()))));
                snapshot.put("hasInteraction", nodes.stream().anyMatch(this::needsPerson));
                var dependencies = new java.util.ArrayList<String>();
                for (var node : nodes) {
                    if (node == null || !"SUB_WORKFLOW".equals(AgentGraphNodeType.normalize(node.getType()))) continue;
                    var config = node.getConfig() == null ? Map.<String, Object>of() : node.getConfig();

                    String childId = Objects.toString(config.get("workflowId"), null);
                    Long childVersion;
                    try {
                        childVersion = Long.valueOf(String.valueOf(config.get("versionId")));
                    } catch (NumberFormatException invalid) {
                        throw RuntimeAutomationException.badRequest("AUTOMATION_DEPENDENCY_INVALID", "子流程未固定发布版");
                    }
                    inherit(snapshot, validateWorkflow(childId, childVersion, workflow.getProjectId(),
                            workflow.getProjectCode(), depth + 1, budget), dependencies);
                }
                snapshot.put("dependencies", dependencies);
            } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
                throw RuntimeAutomationException.badRequest("AUTOMATION_WORKFLOW_SNAPSHOT_INVALID", "无法解析发布版输入契约");
            }
        }
        return new TargetSnapshot("WORKFLOW", workflow.getId(), version.getId(),
                workflow.getProjectId(), workflow.getProjectCode(), Collections.unmodifiableMap(snapshot), fingerprint(snapshot));
    }

    private boolean needsPerson(GraphSpec.Node node) {
        if (node == null || BusinessReadBinding.present(node)) return true;
        String type = AgentGraphNodeType.normalize(node.getType());
        return "HUMAN_APPROVAL".equals(type) || "PAGE_ACTION".equals(type)
                || ("INTERACTION".equals(type) &&
                WorkflowInteractionType.resolve(node.configOrEmpty()).blocking());
    }

    static void requireStored(RuntimeAutomationEntity plan, RuntimeAutomationVersionEntity version,
                              TargetSnapshot target, RuntimeAutomationJsonSupport json) {
        if (target == null || !Objects.equals(plan.getId(), version.getAutomationId())
                || !Objects.equals(plan.getProjectId(), target.projectId())
                || !Objects.equals(plan.getProjectCode(), target.projectCode())
                || !Objects.equals(target.fingerprint(), json.readMap(version.getTargetSnapshotJson()).get("fingerprintSha256"))) {
            throw RuntimeAutomationException.conflict("AUTOMATION_TARGET_CHANGED", "原固定版本或依赖已变化，请重新核对并启用");
        }
        requireUnattended(target.metadata(), Boolean.TRUE.equals(version.getRequireEmployee()));
    }

    static void requireUnattended(Map<String, Object> metadata, boolean employee) {
        if (Boolean.TRUE.equals(metadata.get("hasInteraction"))) {
            throw RuntimeAutomationException.conflict("AUTOMATION_INTERACTION_REQUIRED",
                    "目标或依赖需要交互、审批、页面或个人入口，无法无人值守运行");
        }
        if (!employee && (Boolean.TRUE.equals(metadata.get("fileOutput")) || Boolean.TRUE.equals(metadata.get("employeeOnly")))) {
            throw RuntimeAutomationException.conflict("AUTOMATION_EMPLOYEE_REQUIRED", "此目标需要明确选择员工委托");
        }
    }

    private void inherit(Map<String, Object> parent, TargetSnapshot child, java.util.List<String> dependencies) {
        for (var flag : java.util.List.of("hasInteraction", "employeeOnly", "fileOutput")) {
            if (Boolean.TRUE.equals(child.metadata().get(flag))) parent.put(flag, true);
        }
        dependencies.add(child.fingerprint());
    }

    private String fingerprint(Map<String, Object> metadata) {
        var stable = new LinkedHashMap<>(metadata);
        stable.remove("name");
        stable.remove("keySlug");
        return json.fingerprint(stable);
    }

    private void verifyProject(Long actualId,
                               String actualCode,
                               Long requestedId,
                               String requestedCode) {
        if (actualId == null || !StringUtils.hasText(actualCode) || (requestedId != null && !Objects.equals(requestedId, actualId))) {
            throw RuntimeAutomationException.badRequest(
                    "AUTOMATION_PROJECT_MISMATCH", "target does not belong to the requested project");
        }
        if (StringUtils.hasText(requestedCode) && StringUtils.hasText(actualCode)
                && !requestedCode.trim().equals(actualCode.trim())) {
            throw RuntimeAutomationException.badRequest(
                    "AUTOMATION_PROJECT_MISMATCH", "target does not belong to the requested project");
        }
    }

    record TargetSnapshot(
            String type,
            String id,
            Long versionId,
            Long projectId,
            String projectCode,
            Map<String, Object> metadata,
            String fingerprint) {
    }
}
