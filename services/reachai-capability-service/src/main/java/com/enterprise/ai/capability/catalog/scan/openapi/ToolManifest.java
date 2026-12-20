package com.enterprise.ai.capability.catalog.scan.openapi;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * OpenAPI 扫描结果模型，在 Capability 服务进程内直接消费。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ToolManifest(
        ProjectMetadata project,
        List<ToolDefinition> tools,
        List<HttpApiOperation> httpApis,
        Boolean httpApiInventoryComplete
) {

    public ToolManifest {
        tools = tools == null ? List.of() : List.copyOf(tools);
        // null is an intentional old-wire marker. A present empty list is a complete inventory
        // when httpApiInventoryComplete is true and can therefore carry a removal instruction.
        httpApis = httpApis == null ? null : List.copyOf(httpApis);
        if (httpApis == null && httpApiInventoryComplete != null) {
            throw new IllegalArgumentException("httpApiInventoryComplete requires httpApis");
        }
        if (httpApis != null && httpApiInventoryComplete == null) {
            throw new IllegalArgumentException("httpApis requires httpApiInventoryComplete");
        }
    }

    /** Compatibility constructor for callers predating the HTTP inventory. */
    public ToolManifest(ProjectMetadata project, List<ToolDefinition> tools) {
        this(project, tools, null, null);
    }

    public void validate() {
        require(project != null, "project is required");
        require(notBlank(project.name()), "project.name is required");
        require(notBlank(project.baseUrl()), "project.baseUrl is required");
        require(project.contextPath() != null, "project.contextPath is required");

        Set<String> toolNames = new HashSet<>();
        for (ToolDefinition tool : tools) {
            require(tool != null, "tool is required");
            require(notBlank(tool.name()), "tool.name is required");
            require(notBlank(tool.method()), "tool.method is required");
            require(notBlank(tool.path()), "tool.path is required");
            require(notBlank(tool.endpoint()), "tool.endpoint is required");
            require(toolNames.add(tool.name()), "duplicate tool.name: " + tool.name());

            for (ToolParameterDefinition parameter : tool.parameters()) {
                require(parameter != null, "tool.parameter is required");
                require(notBlank(parameter.name()), "tool.parameter.name is required");
                require(notBlank(parameter.type()), "tool.parameter.type is required");
                require(parameter.location() != null, "tool.parameter.location is required");
            }
        }
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }
}
