package com.enterprise.ai.capability.catalog.scan.openapi;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ProjectMetadata(
        String name,
        String baseUrl,
        String contextPath
) {
}
