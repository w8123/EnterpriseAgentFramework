package com.enterprise.ai.common.capability;

import java.util.List;

/**
 * Project-scoped organization, independent of invocation, publication and grants.
 * Owner ids are typed. Module keys and qualified names survive display-name changes.
 */
public record ProjectModuleCatalog(Long projectId, List<Entry> modules, List<Resource> resources,
                                   List<Hint> moduleHints) {
    /** Project-local semantic evidence for a proposed classification, never a membership or grant. */
    public record Hint(String subjectType, Long subjectId, String domainKey, String domainName) {}

    public record Entry(String moduleKey, String name, String description, String status, long revision) {}

    /** riskLevel comes from the accepted asset. Method-only fields are nullable directory metadata, never grants. */
    public record Resource(String subjectType, Long subjectId, String qualifiedName, String title, String status,
                           String primaryModuleKey, List<String> referenceModuleKeys, long revision, boolean manual,
                           String riskLevel, Boolean methodEnabled, String methodDescription, String sourceAvailability) {}

    /** Lightweight input for selection. Cross-references and old classifications are deliberately absent. */
    public record Scope(Long projectId, List<Entry> modules, List<Member> resources) {}
    public record Member(String qualifiedName, String primaryModuleKey) {}

    public record Create(String name, String description) {}
    public record Update(String name, String description, String status, Long expectedRevision) {}
    public record Assignment(String subjectType, Long subjectId, String primaryModuleKey,
                             List<String> referenceModuleKeys, Long expectedRevision) {}
    public record Assignments(List<Assignment> items) {}
    public record Archive(String phase, Long expectedRevision) {}
    public record ActiveKeys(Long projectId, List<String> keys) {}
    public record ReferenceQuery(Long projectId, String projectCode, String moduleKey) {}
    public record References(ReferenceQuery query, Boolean inUse) {}
}
