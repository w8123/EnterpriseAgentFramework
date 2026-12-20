package com.enterprise.ai.capability.catalog.scan.openapi;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ToolManifestTest {

    @Test
    void validatesRequiredManifestFieldsAndPreservesToolParameters() {
        ToolManifest manifest = new ToolManifest(
                new ProjectMetadata("legacy-crm", "http://localhost:9001", "/api"),
                List.of(new ToolDefinition(
                        "query_customer",
                        "查询客户信息",
                        "GET",
                        "/customer/search",
                        "GET /api/customer/search",
                        List.of(
                                new ToolParameterDefinition(
                                        "keyword",
                                        "string",
                                        "搜索关键词",
                                        true,
                                        ParameterLocation.QUERY
                                )
                        ),
                        null,
                        "JSON数组，包含客户列表",
                        new ToolSource("openapi", "openapi.yaml#/paths/~1customer~1search/get")
                )),
                List.of(),
                true
        );

        manifest.validate();
        assertEquals("legacy-crm", manifest.project().name());
        assertEquals(1, manifest.tools().size());
        assertTrue(manifest.httpApiInventoryComplete());
        assertEquals(ParameterLocation.QUERY, manifest.tools().get(0).parameters().get(0).location());
    }

    @Test
    void rejectsHttpApiCompletenessMismatch() {
        assertThrows(IllegalArgumentException.class, () -> new ToolManifest(
                new ProjectMetadata("legacy-crm", "http://localhost:9001", "/api"),
                List.of(),
                null,
                true
        ));
        assertThrows(IllegalArgumentException.class, () -> new ToolManifest(
                new ProjectMetadata("legacy-crm", "http://localhost:9001", "/api"),
                List.of(),
                List.of(),
                null
        ));
    }

    @Test
    void rejectsMissingProjectName() {
        ToolManifest manifest = new ToolManifest(
                new ProjectMetadata("", "http://localhost:9001", "/api"),
                List.of()
        );

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, manifest::validate);

        assertTrue(exception.getMessage().contains("project.name"));
    }

    @Test
    void rejectsDuplicateToolNames() {
        ToolManifest manifest = new ToolManifest(
                new ProjectMetadata("legacy-crm", "http://localhost:9001", "/api"),
                List.of(
                        new ToolDefinition("same_tool", "A", "GET", "/a", "GET /api/a", List.of(), null, null, null),
                        new ToolDefinition("same_tool", "B", "POST", "/b", "POST /api/b", List.of(), null, null, null)
                )
        );

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, manifest::validate);

        assertTrue(exception.getMessage().contains("duplicate tool.name"));
    }
}
