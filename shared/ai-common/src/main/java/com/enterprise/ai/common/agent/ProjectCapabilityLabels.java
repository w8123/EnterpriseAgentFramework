package com.enterprise.ai.common.agent;

import java.util.List;

/** Qualified business method / HTTP API identities and their project-owned classifications. */
public record ProjectCapabilityLabels(Long projectId, List<Entry> items) {
    public record Entry(String qualifiedName, String title, List<Group> groups) {}
    public record Group(Long id, String name) {}
}
