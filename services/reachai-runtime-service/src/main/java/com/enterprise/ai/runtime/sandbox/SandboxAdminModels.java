package com.enterprise.ai.runtime.sandbox;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Immutable wire contracts and runtime snapshots for Runtime sandbox management.
 */
public final class SandboxAdminModels {

    public static final String DEFAULT_ENV_ID = "default";
    public static final String DEFAULT_WORKER_ID = "default";
    public static final List<String> CANONICAL_LANGUAGES = List.of("python", "node", "shell");

    private SandboxAdminModels() {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AdminRequest(String action, String actor, JsonNode payload, String actorName) {
    }

    public record ErrorBody(String message) {
    }

    public record HourlyTaskMetric(
            long hourEpochMs,
            int total,
            int settled,
            int success,
            long totalDurationMs) {
    }

    public record Overview(
            String backend,
            String workflowMode,
            String officeStorage,
            int revision,
            PolicyConfig policy,
            List<EnvironmentConfig> environments,
            List<WorkerStatusView> workers,
            List<TaskStatusView> tasks,
            List<ChangeRecord> changes,
            List<CheckItem> checks,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> allowedImagePrefixes,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<ImageInspection> imageInspections,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<HourlyTaskMetric> hourlyMetrics) {

        public Overview {
            environments = environments == null ? List.of() : List.copyOf(environments);
            workers = workers == null ? List.of() : List.copyOf(workers);
            tasks = tasks == null ? List.of() : List.copyOf(tasks);
            changes = changes == null ? List.of() : List.copyOf(changes);
            checks = checks == null ? List.of() : List.copyOf(checks);
            allowedImagePrefixes = allowedImagePrefixes == null ? List.of() : List.copyOf(allowedImagePrefixes);
            imageInspections = imageInspections == null ? List.of() : List.copyOf(imageInspections);
            hourlyMetrics = hourlyMetrics == null ? List.of() : List.copyOf(hourlyMetrics);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PolicyConfig(
            @JsonProperty("limit") int limit,
            @JsonProperty("queue") boolean queue,
            @JsonProperty("wait") int waitSeconds,
            @JsonProperty("calls") int calls) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EnvironmentConfig(
            String id,
            String name,
            String worker,
            int version,
            int max,
            int timeout,
            int out,
            List<String> lang,
            List<String> skills,
            List<String> required,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) String image,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) String verifiedImage,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> verifiedComponents) {

        public EnvironmentConfig(
                String id,
                String name,
                String worker,
                int version,
                int max,
                int timeout,
                int out,
                List<String> lang,
                List<String> skills,
                List<String> required) {
            this(id, name, worker, version, max, timeout, out, lang, skills, required, "", "", List.of());
        }

        public EnvironmentConfig(
                String id,
                String name,
                String worker,
                int version,
                int max,
                int timeout,
                int out,
                List<String> lang,
                List<String> skills,
                List<String> required,
                String image) {
            this(id, name, worker, version, max, timeout, out, lang, skills, required, image, "", List.of());
        }

        public EnvironmentConfig {
            lang = lang == null ? List.of() : List.copyOf(lang);
            skills = skills == null ? List.of() : List.copyOf(skills);
            required = required == null ? List.of() : List.copyOf(required);
            image = image == null ? "" : image.trim();
            verifiedImage = verifiedImage == null ? "" : verifiedImage.trim();
            verifiedComponents = verifiedComponents == null ? List.of() : List.copyOf(verifiedComponents);
        }

        public boolean allowsRuntime(String runtime) {
            if (runtime == null || runtime.isBlank()) {
                return false;
            }
            String normalized = runtime.trim().toLowerCase(Locale.ROOT);
            return lang.contains(normalized);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record WorkerStatusView(
            String id,
            String status,
            String message,
            String profile,
            Integer activeExecutions,
            Integer maxConcurrency,
            List<String> allowedRuntimes,
            List<WorkerComponentView> components,
            Integer maxTimeoutMs,
            Integer maxOutputBytes,
            boolean dynamicCode,
            String image) {

        public WorkerStatusView(String id, String status, String message, String profile,
                                Integer activeExecutions, Integer maxConcurrency,
                                List<String> allowedRuntimes, List<WorkerComponentView> components) {
            this(id, status, message, profile, activeExecutions, maxConcurrency,
                    allowedRuntimes, components, null, null, false, null);
        }

        public WorkerStatusView {
            allowedRuntimes = allowedRuntimes == null ? null : List.copyOf(allowedRuntimes);
            components = components == null ? null : List.copyOf(components);
        }
    }

    public record ImageInspection(String worker, String image, List<WorkerComponentView> components, long expiresAt) {}

    public record WorkerComponentView(
            String id,
            String name,
            String kind,
            String version,
            boolean available,
            String description) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TaskStatusView(
            String id,
            String envId,
            int version,
            String name,
            String user,
            String source,
            String file,
            long startedAt,
            long durationMs,
            String state,
            String errorCode) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ChangeRecord(
            long at,
            String actor,
            String message,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) String actorName) {

        public ChangeRecord {
            actorName = actorName == null ? "" : actorName.trim();
        }
    }

    public record CheckItem(String name, boolean ok, String message) {
    }

    /**
     * Immutable point-in-time configuration snapshot bound by newly started tasks.
     * In-flight tasks read exclusively from their bound snapshot and are unaffected by concurrent mutations.
     */
    public record SandboxConfigSnapshot(
            int revision,
            PolicyConfig policy,
            List<EnvironmentConfig> environments,
            List<ChangeRecord> changes,
            Map<String, EnvironmentConfig> environmentsById,
            Map<String, EnvironmentConfig> environmentsBySkillLower,
            boolean persistedOnDisk) {

        public SandboxConfigSnapshot(
                int revision,
                PolicyConfig policy,
                List<EnvironmentConfig> environments,
                List<ChangeRecord> changes,
                boolean persistedOnDisk) {
            this(
                    revision,
                    policy,
                    environments == null ? List.of() : List.copyOf(environments),
                    changes == null ? List.of() : List.copyOf(changes),
                    indexById(environments),
                    indexBySkill(environments),
                    persistedOnDisk);
        }

        public EnvironmentConfig defaultEnvironment() {
            return environmentsById.get(DEFAULT_ENV_ID);
        }

        public EnvironmentConfig resolveForSkill(String skillIdentity) {
            if (skillIdentity != null && !skillIdentity.isBlank()) {
                EnvironmentConfig matched = environmentsBySkillLower.get(
                        skillIdentity.trim().toLowerCase(Locale.ROOT));
                if (matched != null) {
                    return matched;
                }
            }
            return defaultEnvironment();
        }

        private static Map<String, EnvironmentConfig> indexById(List<EnvironmentConfig> envs) {
            if (envs == null || envs.isEmpty()) {
                return Map.of();
            }
            Map<String, EnvironmentConfig> map = new LinkedHashMap<>(envs.size());
            for (EnvironmentConfig env : envs) {
                map.put(env.id(), env);
            }
            return Map.copyOf(map);
        }

        private static Map<String, EnvironmentConfig> indexBySkill(List<EnvironmentConfig> envs) {
            if (envs == null || envs.isEmpty()) {
                return Map.of();
            }
            Map<String, EnvironmentConfig> map = new LinkedHashMap<>();
            for (EnvironmentConfig env : envs) {
                if (DEFAULT_ENV_ID.equals(env.id())) {
                    continue;
                }
                for (String skill : env.skills()) {
                    if (skill != null && !skill.isBlank()) {
                        map.put(skill.trim().toLowerCase(Locale.ROOT), env);
                    }
                }
            }
            return Map.copyOf(map);
        }
    }
}
