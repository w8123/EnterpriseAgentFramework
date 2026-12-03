package com.enterprise.ai.common.knowledge;

/** Stable identity of a readable project-granted knowledge base in a published Workflow. */
public record ProjectKnowledgeBinding(long baseId, String code, String projectCode, String workspaceId) { }
