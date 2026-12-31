package com.enterprise.ai.capability.catalog.tool;

import com.enterprise.ai.agent.capability.catalog.tool.definition.ToolDefinitionParameter;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One parser for catalog display and owner-side Console validation. */
public final class CapabilityParameterContractCodec {

    private static final TypeReference<List<ToolDefinitionParameter>> PARAMETER_LIST_TYPE = new TypeReference<>() { };
    private CapabilityParameterContractCodec() {
    }

    public static List<ToolDefinitionParameter> parse(ObjectMapper objectMapper, String parametersJson) {
        if (!StringUtils.hasText(parametersJson)) {
            return List.of();
        }
        try {
            JsonNode root = objectMapper.readTree(parametersJson);
            if (root.isArray()) {
                return objectMapper.convertValue(root, PARAMETER_LIST_TYPE);
            }
            throw new IllegalArgumentException("tool parameters json must be an array");
        } catch (Exception ex) {
            throw new IllegalArgumentException("invalid tool parameters json", ex);
        }
    }

    /**
     * Builds the owner-side logical input tree without mutating the raw catalog
     * declaration. SDK registrations intentionally retain parallel dotted names
     * for source/hash/diff; Console display and invocation share this derived
     * representation instead.
     */
    public static List<ToolDefinitionParameter> logicalTree(List<ToolDefinitionParameter> parameters) {
        if (parameters == null || parameters.isEmpty()) return List.of();
        Map<String, LogicalNode> roots = new LinkedHashMap<>();
        for (ToolDefinitionParameter parameter : parameters) {
            if (parameter == null || !StringUtils.hasText(parameter.name())) continue;
            LogicalNode node = addPath(roots, parameter.name().trim());
            node.parameter = parameter;
            attachChildren(node, parameter.children());
        }
        List<ToolDefinitionParameter> result = new ArrayList<>();
        for (LogicalNode root : roots.values()) result.add(root.toParameter());
        return List.copyOf(result);
    }

    private static LogicalNode addPath(Map<String, LogicalNode> roots, String path) {
        String[] segments = path.split("\\.");
        LogicalNode current = roots.computeIfAbsent(segments[0], LogicalNode::synthetic);
        for (int index = 1; index < segments.length; index++) {
            if (!StringUtils.hasText(segments[index])) continue;
            current = current.children.computeIfAbsent(segments[index], LogicalNode::synthetic);
        }
        return current;
    }

    private static void attachChildren(LogicalNode parent, List<ToolDefinitionParameter> parameters) {
        if (parameters == null) return;
        for (ToolDefinitionParameter parameter : parameters) {
            if (parameter == null || !StringUtils.hasText(parameter.name())) continue;
            LogicalNode child = addPath(parent.children, parameter.name().trim());
            child.parameter = parameter;
            attachChildren(child, parameter.children());
        }
    }

    private static final class LogicalNode {
        private final String name;
        private ToolDefinitionParameter parameter;
        private final Map<String, LogicalNode> children = new LinkedHashMap<>();

        private LogicalNode(String name, ToolDefinitionParameter parameter) {
            this.name = name;
            this.parameter = parameter;
        }

        private static LogicalNode synthetic(String name) {
            return new LogicalNode(name, new ToolDefinitionParameter(name, "object", null, false, null, List.of(), null));
        }

        private ToolDefinitionParameter toParameter() {
            ToolDefinitionParameter source = parameter == null
                    ? new ToolDefinitionParameter(name, "object", null, false, null, List.of(), null)
                    : parameter;
            List<ToolDefinitionParameter> resolvedChildren = new ArrayList<>();
            for (LogicalNode child : children.values()) resolvedChildren.add(child.toParameter());
            return new ToolDefinitionParameter(name, source.type(), source.description(), source.required(), source.location(),
                    resolvedChildren, source.metadata());
        }
    }
}
