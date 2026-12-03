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
        public ReachAgent build() { return new ReachAgent(this); }
    }
    private static String required(String raw, String label, int limit) {
        if (raw == null || raw.trim().isEmpty() || raw.trim().length() > limit) {
            throw new IllegalArgumentException("Invalid Agent " + label);
        }
        return raw.trim();
    }
}
