package com.enterprise.ai.reach.sdk.agent;

import com.enterprise.ai.reach.sdk.workflow.ReachWorkflow;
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
