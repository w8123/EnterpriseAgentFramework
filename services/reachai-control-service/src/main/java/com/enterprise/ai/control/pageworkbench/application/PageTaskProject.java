package com.enterprise.ai.control.pageworkbench.application;

import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.TaskDescriptor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Map;

final class PageTaskProject {
    private PageTaskProject() { }

    static ObjectNode project(ObjectMapper mapper, Map<String, Object> source, TaskDescriptor task) {
        ObjectNode safe = mapper.createObjectNode();
        safe.put("id", task.projectId());
        safe.put("projectCode", task.projectCode());
        if (source != null) {
            for (String field : List.of("name", "projectKind", "environment", "baseUrl", "contextPath",
                    "repositoryUrl", "repositoryRoot")) {
                copyText(source, safe, field);
            }
        }
        return safe;
    }

    private static void copyText(Map<String, Object> source, ObjectNode target, String field) {
        Object value = source.get(field);
        if (value != null && StringUtils.hasText(String.valueOf(value))) {
            target.put(field, String.valueOf(value));
        }
    }
}
