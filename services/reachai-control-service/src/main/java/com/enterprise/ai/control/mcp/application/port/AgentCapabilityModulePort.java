package com.enterprise.ai.control.mcp.application.port;

import java.util.Map;
import java.util.Set;

/** The selections are keyed by permanent source identities, independent of an MCP tool alias. */
public interface AgentCapabilityModulePort {
    record Index(Map<String, Map<String, String>> groups, Map<String, String> titles, boolean complete,
                 Map<String, Map<String, String>> pageGroups) {
        public Index(Map<String, Map<String, String>> groups, Map<String, String> titles, boolean complete) {
            this(groups, titles, complete, Map.of());
        }
        public Map<String, String> groupsFor(String ref) { return groups.getOrDefault(ref, Map.of()); }
        public static Index empty() { return new Index(Map.of(), Map.of(), true); }
    }

    Index index(Long projectId, String projectCode, boolean catalog, Set<String> rules);
}
