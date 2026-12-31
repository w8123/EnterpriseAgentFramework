package com.enterprise.ai.reach.sdk.agent;

import com.enterprise.ai.reach.sdk.workflow.ReachWorkflow;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A project-owned Agent definition. Registration stages a draft for explicit publication. */
public final class ReachAgent {
    private final String code;
    private final long revision;
    private final String name;
    private final String description;
    private final String instructions;
    private final String model;
    private final String managedExecutor;
    private final List<String> workflows;
    private final Map<String, String> skills;
    private final List<String> handoffAgents;
    private final Map<String, Object> middleware;
    private final Map<String, Object> businessDiscovery;
    private final List<Map<String, Object>> marketTools;

    private ReachAgent(Builder builder) {
        this.code = builder.code;
        this.revision = builder.revision;
        this.name = builder.name;
        this.description = builder.description;
        this.instructions = required(builder.instructions, "instructions", 32768);
        this.model = required(builder.model, "project model alias", 128);
        this.managedExecutor = builder.managedExecutor;
        this.workflows = Collections.unmodifiableList(new ArrayList<String>(builder.workflows));
        this.skills = Collections.unmodifiableMap(new LinkedHashMap<String, String>(builder.skills));
        this.handoffAgents = Collections.unmodifiableList(new ArrayList<String>(builder.handoffAgents));
        this.middleware = builder.middleware.isEmpty()
                ? Collections.<String, Object>emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(builder.middleware));
        Map<String, Object> sources = new LinkedHashMap<>();
        if (builder.ownerScope != null || !builder.systems.isEmpty() || !builder.writeRequests.isEmpty()) {
            sources.put("sourceVersion", 2);
            sources.put("ownerEnabled", builder.ownerScope != null);
            if (builder.ownerScope != null) sources.put("scope", builder.ownerScope);
            if (!builder.systems.isEmpty()) sources.put("systems", immutableRows(builder.systems));
            if (!builder.writeRequests.isEmpty()) sources.put("writeRequests", immutableRows(builder.writeRequests));
        }
        this.businessDiscovery = Collections.unmodifiableMap(sources);
        this.marketTools = immutableRows(builder.marketTools);
    }

    private static List<Map<String, Object>> immutableRows(List<Map<String, Object>> rows) {
        return Collections.unmodifiableList(new ArrayList<>(rows));
    }

    public static Builder define(String code) { return new Builder(code); }

    public String getCode() { return code; }
    public long getRevision() { return revision; }
    public String getName() { return name; }
    public String getDescription() { return description; }
    public String getInstructions() { return instructions; }
    public String getModel() { return model; }
    public String getManagedExecutor() { return managedExecutor; }
    public List<String> getWorkflows() { return workflows; }
    public Map<String, String> getSkills() { return skills; }
    public List<String> getHandoffAgents() { return handoffAgents; }
    public Map<String, Object> getMiddleware() { return middleware; }
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public Map<String, Object> getBusinessDiscovery() { return businessDiscovery; }
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public List<Map<String, Object>> getMarketTools() { return marketTools; }

    public static final class Builder {
        private final String code;
        private long revision = 1;
        private String name;
        private String description = "";
        private String instructions;
        private String model;
        private String managedExecutor;
        private final List<String> workflows = new ArrayList<String>();
        private final Map<String, String> skills = new LinkedHashMap<String, String>();
        private final List<String> handoffAgents = new ArrayList<String>();
        private final Map<String, Object> middleware = new LinkedHashMap<String, Object>();
        private Map<String, Object> ownerScope;
        private final List<Map<String, Object>> systems = new ArrayList<>();
        private final List<Map<String, Object>> writeRequests = new ArrayList<>();
        private final List<Map<String, Object>> marketTools = new ArrayList<>();

        private Builder(String code) {
            if (code == null || !code.matches("[a-z0-9][a-z0-9_-]{0,95}")) {
                throw new IllegalArgumentException("Agent code must be a lowercase project-local identifier");
            }
            this.code = code;
            this.name = code;
        }
        public Builder revision(long value) {
            if (value < 1) throw new IllegalArgumentException("Agent revision must be positive");
            this.revision = value;
            return this;
        }
        public Builder name(String value) { this.name = required(value, "name", 128); return this; }
        public Builder description(String value) {
            this.description = value == null || value.trim().isEmpty() ? "" : required(value, "description", 512);
            return this;
        }
        public Builder instructions(String value) { this.instructions = value; return this; }
        public Builder model(String projectModelAlias) { this.model = projectModelAlias; return this; }
        /** Use an administrator-granted read-only Managed Executor when the caller explicitly requests it. */
        public Builder managedExecutor(String projectAlias) {
            if (projectAlias == null || !projectAlias.matches("[a-z0-9][a-z0-9_-]{0,95}")) {
                throw new IllegalArgumentException("Invalid managed executor alias");
            }
            this.managedExecutor = projectAlias;
            return this;
        }
        public Builder workflow(ReachWorkflow<?, ?> definition) {
            if (definition == null) throw new IllegalArgumentException("workflow is required");
            return workflow(definition.getCode());
        }
        public Builder workflow(String code) {
            String ref = required(code, "workflow code", 128);
            if (workflows.contains(ref)) throw new IllegalArgumentException("Duplicate workflow: " + ref);
            workflows.add(ref);
            return this;
        }
        public Builder skill(String qualifiedName, String version) {
            if (qualifiedName == null || !qualifiedName.matches("[a-z0-9._-]+/[a-z0-9-]+")) {
                throw new IllegalArgumentException("Skill name must be publisher/name");
            }
            if (skills.containsKey(qualifiedName)) throw new IllegalArgumentException("Duplicate Skill: " + qualifiedName);
            skills.put(qualifiedName, required(version, "Skill version", 64));
            return this;
        }

        /** Explicitly include the signed project's own reads. No keys selects all eligible reads. */
        public Builder ownerProject(String projectCode, String... readKeys) {
            if (ownerScope != null) throw new IllegalArgumentException("Duplicate owner project");
            ownerScope = readScope(required(projectCode, "owner project code", 128), readKeys);
            return this;
        }

        /** Select authorized reads in another project by CAPABILITY: or HTTP_API: key. Omit keys for all eligible reads. */
        public Builder linkedProject(long projectId, String projectCode, String... readKeys) {
            Map<String, Object> row = project(projectId, projectCode);
            String code = (String) row.get("projectCode");
            if (systems.size() >= 8) throw new IllegalArgumentException("At most 8 linked projects");
            for (Map<String, Object> other : systems) {
                if (Long.valueOf(projectId).equals(other.get("projectId"))
                        || code.equalsIgnoreCase((String) other.get("projectCode")))
                    throw new IllegalArgumentException("Duplicate linked project");
            }
            row.put("scope", readScope(code, readKeys));
            systems.add(Collections.unmodifiableMap(row));
            return this;
        }

        /** Declare one write for target-project review. This grants no permission to execute it. */
        public Builder requestWrite(long projectId, String projectCode, String sourceKind, String sourceRef) {
            if (!"CAPABILITY".equals(sourceKind) && !"HTTP_API".equals(sourceKind))
                throw new IllegalArgumentException("Invalid write source kind");
            Map<String, Object> row = project(projectId, projectCode);
            row.put("sourceKind", sourceKind);
            row.put("sourceRef", required(sourceRef, "write source reference", 768));
            if (writeRequests.contains(row)) throw new IllegalArgumentException("Duplicate write request");
            writeRequests.add(Collections.unmodifiableMap(row));
            return this;
        }

        /** Reference an authorized API Market connection. Credentials and request presets stay on the platform. */
        public Builder marketTool(long connectionId, long connectionRevision, long operationId, String sourceRevision) {
            if (connectionId <= 0 || connectionRevision <= 0 || operationId <= 0
                    || sourceRevision == null || !sourceRevision.matches("[a-f0-9]{64}"))
                throw new IllegalArgumentException("Invalid API Market reference");
            if (marketTools.size() >= 16) throw new IllegalArgumentException("At most 16 API Market references");
            for (Map<String, Object> other : marketTools) {
                if (Long.valueOf(connectionId).equals(other.get("connectionId")))
                    throw new IllegalArgumentException("Duplicate API Market connection");
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("connectionId", connectionId);
            row.put("connectionRevision", connectionRevision);
            row.put("operationId", operationId);
            row.put("sourceRevision", sourceRevision);
            marketTools.add(Collections.unmodifiableMap(row));
            return this;
        }

        private static Map<String, Object> project(long projectId, String projectCode) {
            if (projectId < 1) throw new IllegalArgumentException("Invalid project ID");
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("projectId", projectId);
            row.put("projectCode", required(projectCode, "project code", 128));
            return row;
        }

        private static Map<String, Object> readScope(String projectCode, String[] keys) {
            if (keys == null) throw new IllegalArgumentException("Invalid read keys");
            List<String> selected = new ArrayList<>();
            for (String raw : keys) {
                String key = required(raw, "read key", 768);
                if (!key.matches("(CAPABILITY|HTTP_API):.+") || selected.contains(key))
                    throw new IllegalArgumentException("Invalid or duplicate read key");
                selected.add(key);
            }
            Map<String, Object> scope = new LinkedHashMap<>();
            scope.put("projectCode", projectCode);
            scope.put("mode", selected.isEmpty() ? "ALL" : "CUSTOM");
            scope.put("follow", "READ");
            scope.put("include", Collections.unmodifiableList(selected));
            return Collections.unmodifiableMap(scope);
        }

        /** Declares a same-project specialist Agent target eligible for {@code handoff_to_<slug>} delegation. */
        public Builder handoff(ReachAgent specialist) {
            if (specialist == null) throw new IllegalArgumentException("specialist Agent is required");
            return handoff(specialist.getCode());
        }

        /** Declares a same-project specialist Agent id or source code eligible for runtime handoff. */
        public Builder handoff(String agentIdOrCode) {
            String target = required(agentIdOrCode, "handoff Agent id or code", 128);
            if (target.equals(this.code)) {
                throw new IllegalArgumentException("Agent cannot handoff to itself: " + target);
            }
            if (!handoffAgents.contains(target)) {
                handoffAgents.add(target);
            }
            return this;
        }

        /** Appends a safe context template ({{userId}}, {{roles}}, {{projectCode}}, {{pageKey}}, etc.) before model calls. */
        public Builder contextPromptTemplate(String template) {
            middleware.put("contextPromptTemplate", required(template, "contextPromptTemplate", 8000));
            return this;
        }

        public Builder denyTools(String... toolNames) {
            List<String> denied = stringList(toolNames);
            if (!denied.isEmpty()) {
                middleware.put("deniedTools", denied);
            }
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder allowToolsForRole(String roleCode, String... toolNames) {
            String role = required(roleCode, "roleCode", 64);
            Map<String, List<String>> byRole = (Map<String, List<String>>) middleware.get("allowedToolsByRole");
            if (byRole == null) {
                byRole = new LinkedHashMap<String, List<String>>();
                middleware.put("allowedToolsByRole", byRole);
            }
            byRole.put(role, stringList(toolNames));
            return this;
        }

        /** Registers a read-only same-project capability hook invoked before each model turn. */
        public Builder beforeModelCapability(String qualifiedName) {
            middleware.put("beforeModelCapability", required(qualifiedName, "beforeModelCapability", 192));
            return this;
        }

        /** Registers a read-only same-project capability hook invoked after each model answer. */
        public Builder afterModelCapability(String qualifiedName) {
            middleware.put("afterModelCapability", required(qualifiedName, "afterModelCapability", 192));
            return this;
        }

        /** Enables built-in PII redaction types ({@code PHONE}, {@code EMAIL}, {@code ID_CARD}, {@code BANK_CARD}). */
        public Builder redactPii(String... piiTypes) {
            List<String> types = stringList(piiTypes);
            if (!types.isEmpty()) {
                middleware.put("redactPii", types);
            }
            return this;
        }

        public Builder outputBlockedKeywords(String... keywords) {
            List<String> list = stringList(keywords);
            if (!list.isEmpty()) {
                middleware.put("blockedKeywords", list);
            }
            return this;
        }

        public Builder outputBlockedRegexes(String... regexes) {
            List<String> list = stringList(regexes);
            if (!list.isEmpty()) {
                middleware.put("blockedRegexes", list);
            }
            return this;
        }

        public Builder outputBlockMessage(String message) {
            middleware.put("blockMessage", required(message, "blockMessage", 512));
            return this;
        }

        private static List<String> stringList(String[] items) {
            List<String> list = new ArrayList<String>();
            if (items != null) {
                for (String item : items) {
                    if (item != null && !item.trim().isEmpty()) {
                        list.add(item.trim());
                    }
                }
            }
            return list;
        }

        public ReachAgent build() { return new ReachAgent(this); }
    }
    private static String required(String raw, String label, int limit) {
        if (raw == null || raw.trim().isEmpty() || raw.trim().length() > limit) {
            throw new IllegalArgumentException("Invalid Agent " + label);
        }
        return raw.trim();
    }
}
