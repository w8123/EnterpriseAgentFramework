package com.enterprise.ai.runtime.workflow;

import java.util.List;
import java.util.Map;

/** Workflow-owned metadata and exact published contracts for authoring Agent tool catalogs. */
public interface RuntimeWorkflowToolCatalogQuery {
    /** Resolve a code-owned definition in this exact project, for an SDK Agent's release. */
    String resolveSdkWorkflow(Long projectId, String projectCode, String code);

    Map<String, Entry> current(List<String> workflowIds);

    Map<Reference, Entry> pinned(List<Reference> references);

    record Reference(String workflowId, Long versionId) { }

    record Workflow(String id, String keySlug, String name, String description, boolean active) { }

    record Version(Long id, String version, boolean executable,
                   String inputSchemaJson, String outputSchemaJson, String httpApiRiskFloor, String businessMethodRiskFloor) {
        public Version(Long id, String version, boolean executable, String inputSchemaJson, String outputSchemaJson, String httpApiRiskFloor) {
            this(id, version, executable, inputSchemaJson, outputSchemaJson, httpApiRiskFloor, null);
        }
        public Version(Long id, String version, boolean executable, String inputSchemaJson, String outputSchemaJson) {
            this(id, version, executable, inputSchemaJson, outputSchemaJson, null, null);
        }
    }

    record Entry(Workflow workflow, Version version) {
        public boolean activeWorkflow() {
            return workflow != null && workflow.active();
        }

        public boolean activePublishedWorkflow() {
            return activeWorkflow() && version != null;
        }
    }
}
