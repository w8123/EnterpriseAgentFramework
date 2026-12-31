package com.enterprise.ai.control.prompt;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Independent versioned Prompt Registry with environment labels ({@code production}, {@code staging}, {@code canary}),
 * SHA-256 content digests, structured version diffs, and JSON-Schema-validated variable rendering.
 */
@Service
public class ControlPromptRegistryService {

    private static final Pattern PROJECT_CODE_PATTERN = Pattern.compile("[a-z0-9][a-z0-9_-]{0,95}");
    private static final Pattern PROMPT_KEY_PATTERN = Pattern.compile("[a-z][a-z0-9_.-]{1,95}");
    private static final Pattern LABEL_PATTERN = Pattern.compile("[a-z][a-z0-9_-]{1,31}");
    private static final Pattern VAR_TOKEN_PATTERN = Pattern.compile("\\{\\{\\s*([A-Za-z_][A-Za-z0-9_.]*)\\s*}}");
    private static final Set<String> ALLOWED_ROLES = Set.of("system", "user", "assistant");

    private final ControlPromptTemplateMapper templateMapper;
    private final ControlPromptVersionMapper versionMapper;
    private final ObjectMapper objectMapper;

    public ControlPromptRegistryService(
            ControlPromptTemplateMapper templateMapper,
            ControlPromptVersionMapper versionMapper,
            ObjectMapper objectMapper) {
        this.templateMapper = Objects.requireNonNull(templateMapper);
        this.versionMapper = Objects.requireNonNull(versionMapper);
        this.objectMapper = objectMapper;
    }

    public record PublishPromptCommand(
            Long projectId,
            String projectCode,
            String promptKey,
            String name,
            String description,
            String systemTemplate,
            String userTemplate,
            List<PromptMessageItem> messagesTemplate,
            Map<String, Object> variablesSchema,
            String modelAlias,
            Map<String, Object> modelOptions,
            Map<String, Object> outputSchema,
            String commitMessage,
            List<String> labels) {
    }

    public record PromptMessageItem(String role, String content) {
    }

    public record PromptTemplateSummary(
            String projectCode,
            String promptKey,
            String name,
            String description,
            int latestVersion,
            Map<String, Integer> labels,
            String status,
            String updatedBy,
            String updatedAt) {
    }

    public record PromptVersionView(
            String projectCode,
            String promptKey,
            String name,
            int version,
            String resolvedLabel,
            Map<String, Integer> labels,
            String systemTemplate,
            String userTemplate,
            List<PromptMessageItem> messagesTemplate,
            Map<String, Object> variablesSchema,
            String modelAlias,
            Map<String, Object> modelOptions,
            Map<String, Object> outputSchema,
            String commitMessage,
            String contentDigest,
            String createdBy,
            String createdAt) {
    }

    public record RenderedPromptView(
            String projectCode,
            String promptKey,
            int version,
            String resolvedLabel,
            String contentDigest,
            String modelAlias,
            Map<String, Object> modelOptions,
            Map<String, Object> outputSchema,
            String systemPrompt,
            String userPrompt,
            List<PromptMessageItem> messages,
            Map<String, Object> resolvedVariables) {
    }

    public record PromptVersionDiffView(
            String projectCode,
            String promptKey,
            int fromVersion,
            int toVersion,
            boolean changed,
            boolean systemTemplateChanged,
            boolean userTemplateChanged,
            boolean variablesSchemaChanged,
            boolean modelAliasChanged,
            boolean outputSchemaChanged,
            String fromDigest,
            String toDigest,
            List<String> changedFields,
            Map<String, Object> fromSnapshot,
            Map<String, Object> toSnapshot) {
    }

    @Transactional
    public PromptVersionView publishVersion(PublishPromptCommand cmd, String actor) {
        if (cmd == null) {
            throw badRequest("prompt payload is required");
        }
        String projectCode = requireProjectCode(cmd.projectCode());
        String promptKey = requirePromptKey(cmd.promptKey());
        var template = findProjectTemplate(projectCode, promptKey, true);
        return persistVersion(cmd, actor, projectCode, promptKey, template).view();
    }

    public record IndependentVersion(long templateId, @JsonUnwrapped PromptVersionView view) { }
    public record IndependentSummary(long templateId, @JsonUnwrapped PromptTemplateSummary summary,
                                     Set<String> resourceActions) {
        public IndependentSummary(long templateId, PromptTemplateSummary summary) {
            this(templateId, summary, Set.of());
        }
    }

    @Transactional
    public IndependentVersion publishIndependent(Long templateId, PublishPromptCommand cmd, String actor) {
        if (cmd == null || cmd.projectId() != null || StringUtils.hasText(cmd.projectCode())) {
            throw badRequest("Independent prompts have no project scope");
        }
        String key = requirePromptKey(cmd.promptKey());
        ControlPromptTemplateEntity template = templateId == null ? null : independentTemplate(templateId, true);
        if (template != null && !key.equals(template.getPromptKey())) {
            throw badRequest("Prompt key does not match template ID");
        }
        return persistVersion(cmd, actor, null, key, template);
    }

    private IndependentVersion persistVersion(PublishPromptCommand cmd, String actor, String projectCode,
                                              String promptKey, ControlPromptTemplateEntity template) {
        boolean hasUser = StringUtils.hasText(cmd.userTemplate());
        boolean hasMessages = cmd.messagesTemplate() != null && !cmd.messagesTemplate().isEmpty();
        if (!hasUser && !hasMessages) {
            throw badRequest("userTemplate or messagesTemplate is required");
        }
        if (hasMessages) {
            for (PromptMessageItem item : cmd.messagesTemplate()) {
                if (item == null || !StringUtils.hasText(item.role())
                        || !ALLOWED_ROLES.contains(item.role().trim().toLowerCase(Locale.ROOT))
                        || item.content() == null) {
                    throw badRequest("messagesTemplate items require role (system|user|assistant) and content");
                }
            }
        }
        if (cmd.modelAlias() != null && !cmd.modelAlias().isBlank()
                && !cmd.modelAlias().trim().matches("[a-z][a-z0-9_-]{0,63}")) {
            throw badRequest("Invalid modelAlias format");
        }
        validateVariablesSchemaDefinition(cmd.variablesSchema());

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        int nextVersion;
        Map<String, Integer> labels;
        if (template == null) {
            template = new ControlPromptTemplateEntity();
            template.setResourceMode(projectCode == null ? "INDEPENDENT" : "PROJECT");
            template.setProjectId(cmd.projectId());
            template.setProjectCode(projectCode);
            template.setPromptKey(promptKey);
            template.setName(StringUtils.hasText(cmd.name()) ? cmd.name().trim() : promptKey);
            template.setDescription(trimOrNull(cmd.description(), 512));
            nextVersion = 1;
            template.setLatestVersion(nextVersion);
            labels = new LinkedHashMap<>();
            template.setStatus("ACTIVE");
            template.setCreatedBy(actor);
            template.setUpdatedBy(actor);
            template.setCreatedAt(now);
            template.setUpdatedAt(now);
        } else {
            nextVersion = (template.getLatestVersion() == null ? 0 : template.getLatestVersion()) + 1;
            template.setLatestVersion(nextVersion);
            if (StringUtils.hasText(cmd.name())) {
                template.setName(cmd.name().trim());
            }
            if (cmd.description() != null) {
                template.setDescription(trimOrNull(cmd.description(), 512));
            }
            labels = readLabels(template.getLabelsJson());
            template.setUpdatedBy(actor);
            template.setUpdatedAt(now);
        }

        if (cmd.labels() != null) {
            for (String rawLabel : cmd.labels()) {
                String label = requireLabel(rawLabel);
                if (!"latest".equals(label)) {
                    labels.put(label, nextVersion);
                }
            }
        }
        template.setLabelsJson(writeJson(labels));
        saveTemplate(template);

        String userTemplate = hasUser ? cmd.userTemplate() : "";
        String systemTemplate = cmd.systemTemplate();
        String messagesJson = hasMessages ? writeJson(cmd.messagesTemplate()) : null;
        String varsSchemaJson = cmd.variablesSchema() != null && !cmd.variablesSchema().isEmpty()
                ? writeJson(cmd.variablesSchema()) : null;
        String modelAlias = StringUtils.hasText(cmd.modelAlias()) ? cmd.modelAlias().trim() : null;
        String modelOptionsJson = cmd.modelOptions() != null && !cmd.modelOptions().isEmpty()
                ? writeJson(cmd.modelOptions()) : null;
        String outputSchemaJson = cmd.outputSchema() != null && !cmd.outputSchema().isEmpty()
                ? writeJson(cmd.outputSchema()) : null;

        ControlPromptVersionEntity version = new ControlPromptVersionEntity();
        version.setTemplateId(template.getId());
        version.setProjectCode(projectCode);
        version.setPromptKey(promptKey);
        version.setVersionNumber(nextVersion);
        version.setSystemTemplate(systemTemplate);
        version.setUserTemplate(userTemplate);
        version.setMessagesTemplateJson(messagesJson);
        version.setVariablesSchemaJson(varsSchemaJson);
        version.setModelAlias(modelAlias);
        version.setModelOptionsJson(modelOptionsJson);
        version.setOutputSchemaJson(outputSchemaJson);
        version.setCommitMessage(trimOrNull(cmd.commitMessage(), 256));
        version.setContentDigest(computeDigest(systemTemplate, userTemplate, messagesJson,
                varsSchemaJson, modelAlias, modelOptionsJson, outputSchemaJson));
        version.setCreatedBy(actor);
        version.setCreatedAt(now);
        if (versionMapper.insert(version) != 1) {
            throw new IllegalStateException("Prompt version was not saved");
        }

        return new IndependentVersion(template.getId(), toVersionView(template, version, null));
    }

    @Transactional
    public PromptTemplateSummary assignLabel(String projectCode,
                                             String promptKey,
                                             String rawLabel,
                                             int versionNumber,
                                             String actor) {
        String proj = requireProjectCode(projectCode);
        String key = requirePromptKey(promptKey);
        return updateLabel(requireProjectTemplate(proj, key, true), rawLabel, versionNumber, actor);
    }

    @Transactional
    public IndependentSummary assignIndependentLabel(long id, String rawLabel, int versionNumber, String actor) {
        return new IndependentSummary(id, updateLabel(independentTemplate(id, true), rawLabel, versionNumber, actor));
    }

    private PromptTemplateSummary updateLabel(ControlPromptTemplateEntity template, String rawLabel,
                                              int versionNumber, String actor) {
        String key = template.getPromptKey();
        String label = requireLabel(rawLabel);
        if ("latest".equals(label)) {
            throw badRequest("'latest' is reserved and automatically tracks latestVersion");
        }
        ControlPromptVersionEntity ver = findTemplateVersion(template, versionNumber);
        if (ver == null) {
            throw notFound("Prompt version not found: " + key + "@v" + versionNumber);
        }
        Map<String, Integer> labels = readLabels(template.getLabelsJson());
        labels.put(label, versionNumber);
        template.setLabelsJson(writeJson(labels));
        template.setUpdatedBy(actor);
        template.setUpdatedAt(LocalDateTime.now(ZoneOffset.UTC));
        saveTemplate(template);
        return toTemplateSummary(template);
    }

    private void saveTemplate(ControlPromptTemplateEntity template) {
        int affected = template.getId() == null ? templateMapper.insert(template) : templateMapper.updateById(template);
        if (affected != 1 || template.getId() == null || template.getId() <= 0) {
            throw new IllegalStateException("Prompt template was not saved");
        }
    }

    private ControlPromptTemplateEntity independentTemplate(long id, boolean lock) {
        var query = independentTemplates().eq(ControlPromptTemplateEntity::getId, id);
        if (lock) {
            query.last("FOR UPDATE");
        }
        ControlPromptTemplateEntity template = templateMapper.selectOne(query);
        if (template == null) {
            throw notFound("Independent prompt template not found");
        }
        return template;
    }

    private LambdaQueryWrapper<ControlPromptTemplateEntity> independentTemplates() {
        return Wrappers.<ControlPromptTemplateEntity>lambdaQuery()
                .eq(ControlPromptTemplateEntity::getResourceMode, "INDEPENDENT")
                .isNull(ControlPromptTemplateEntity::getProjectId)
                .isNull(ControlPromptTemplateEntity::getProjectCode)
                .eq(ControlPromptTemplateEntity::getStatus, "ACTIVE");
    }

    public List<IndependentSummary> listIndependent(Set<String> granted) {
        if (granted == null || granted.isEmpty()) {
            return List.of();
        }
        List<Long> ids = granted.stream().map(Long::valueOf).toList();
        return templateMapper.selectList(independentTemplates()
                        .in(ControlPromptTemplateEntity::getId, ids)
                        .orderByDesc(ControlPromptTemplateEntity::getUpdatedAt))
                .stream().map(t -> new IndependentSummary(t.getId(), toTemplateSummary(t))).toList();
    }

    private LambdaQueryWrapper<ControlPromptVersionEntity> templateVersions(ControlPromptTemplateEntity template) {
        var query = Wrappers.<ControlPromptVersionEntity>lambdaQuery()
                .eq(ControlPromptVersionEntity::getTemplateId, template.getId())
                .eq(ControlPromptVersionEntity::getPromptKey, template.getPromptKey());
        return "INDEPENDENT".equals(template.getResourceMode())
                ? query.isNull(ControlPromptVersionEntity::getProjectCode)
                : query.eq(ControlPromptVersionEntity::getProjectCode, template.getProjectCode());
    }

    private ControlPromptVersionEntity findTemplateVersion(ControlPromptTemplateEntity template, int version) {
        return versionMapper.selectOne(templateVersions(template)
                .eq(ControlPromptVersionEntity::getVersionNumber, version));
    }

    public List<IndependentVersion> listIndependentVersions(long id) {
        var template = independentTemplate(id, false);
        return versionMapper.selectList(templateVersions(template)
                        .orderByDesc(ControlPromptVersionEntity::getVersionNumber))
                .stream().map(v -> new IndependentVersion(id, toVersionView(template, v, null))).toList();
    }

    public IndependentVersion getIndependent(long id, Integer version, String label) {
        return new IndependentVersion(id, resolve(independentTemplate(id, false), version, label));
    }

    public List<PromptTemplateSummary> listTemplates(String projectCode) {
        String proj = requireProjectCode(projectCode);
        return templateMapper.selectList(projectTemplates(proj)
                        .orderByDesc(ControlPromptTemplateEntity::getUpdatedAt))
                .stream().map(this::toTemplateSummary).toList();
    }

    public List<PromptVersionView> listVersions(String projectCode, String promptKey) {
        String proj = requireProjectCode(projectCode);
        String key = requirePromptKey(promptKey);
        var template = requireProjectTemplate(proj, key, false);
        return versionMapper.selectList(templateVersions(template)
                        .orderByDesc(ControlPromptVersionEntity::getVersionNumber))
                .stream().map(v -> toVersionView(template, v, null)).toList();
    }

    public PromptVersionView getPrompt(String projectCode,
                                       String promptKey,
                                       Integer versionNumber,
                                       String label) {
        String proj = requireProjectCode(projectCode);
        String key = requirePromptKey(promptKey);
        return resolve(requireProjectTemplate(proj, key, false), versionNumber, label);
    }

    private PromptVersionView resolve(ControlPromptTemplateEntity template, Integer versionNumber, String label) {
        String key = template.getPromptKey();
        Map<String, Integer> labels = readLabels(template.getLabelsJson());
        int targetVersion;
        String resolvedLabel = null;
        if (versionNumber != null) {
            if (versionNumber <= 0) throw badRequest("version must be positive");
            targetVersion = versionNumber;
        } else if (StringUtils.hasText(label)) {
            String normalizedLabel = requireLabel(label);
            resolvedLabel = normalizedLabel;
            if ("latest".equals(normalizedLabel)) {
                targetVersion = template.getLatestVersion() == null ? 1 : template.getLatestVersion();
            } else {
                Integer mapped = labels.get(normalizedLabel);
                if (mapped == null) {
                    throw notFound("Prompt label '" + normalizedLabel + "' is not assigned on " + key);
                }
                targetVersion = mapped;
            }
        } else if (labels.containsKey("production")) {
            resolvedLabel = "production";
            targetVersion = labels.get("production");
        } else {
            resolvedLabel = "latest";
            targetVersion = template.getLatestVersion() == null ? 1 : template.getLatestVersion();
        }
        ControlPromptVersionEntity ver = findTemplateVersion(template, targetVersion);
        if (ver == null) {
            throw notFound("Prompt version not found: " + key + "@v" + targetVersion);
        }
        return toVersionView(template, ver, resolvedLabel);
    }

    public RenderedPromptView renderPrompt(String projectCode,
                                           String promptKey,
                                           Integer versionNumber,
                                           String label,
                                           Map<String, Object> variables) {
        return render(getPrompt(projectCode, promptKey, versionNumber, label), variables);
    }

    RenderedPromptView render(PromptVersionView prompt, Map<String, Object> variables) {
        Map<String, Object> resolvedVars = validateAndApplyDefaults(prompt.variablesSchema(), variables);
        String renderedSystem = StringUtils.hasText(prompt.systemTemplate())
                ? interpolate(prompt.systemTemplate(), resolvedVars)
                : null;
        String renderedUser = StringUtils.hasText(prompt.userTemplate())
                ? interpolate(prompt.userTemplate(), resolvedVars)
                : null;
        List<PromptMessageItem> messages = new ArrayList<>();
        if (prompt.messagesTemplate() != null && !prompt.messagesTemplate().isEmpty()) {
            for (PromptMessageItem item : prompt.messagesTemplate()) {
                messages.add(new PromptMessageItem(
                        item.role().trim().toLowerCase(Locale.ROOT),
                        interpolate(item.content(), resolvedVars)));
            }
        } else {
            if (StringUtils.hasText(renderedSystem)) {
                messages.add(new PromptMessageItem("system", renderedSystem));
            }
            if (renderedUser != null) {
                messages.add(new PromptMessageItem("user", renderedUser));
            }
        }
        return new RenderedPromptView(
                prompt.projectCode(),
                prompt.promptKey(),
                prompt.version(),
                prompt.resolvedLabel(),
                prompt.contentDigest(),
                prompt.modelAlias(),
                prompt.modelOptions(),
                prompt.outputSchema(),
                renderedSystem,
                renderedUser,
                List.copyOf(messages),
                Collections.unmodifiableMap(resolvedVars));
    }

    public PromptVersionDiffView diffVersions(String projectCode,
                                              String promptKey,
                                              int fromVersion,
                                              int toVersion) {
        PromptVersionView left = getPrompt(projectCode, promptKey, fromVersion, null);
        PromptVersionView right = getPrompt(projectCode, promptKey, toVersion, null);
        return diff(left, right);
    }

    PromptVersionDiffView diff(PromptVersionView left, PromptVersionView right) {
        int fromVersion = left.version();
        int toVersion = right.version();
        boolean sysChanged = !Objects.equals(left.systemTemplate(), right.systemTemplate());
        boolean userChanged = !Objects.equals(left.userTemplate(), right.userTemplate())
                || !Objects.equals(left.messagesTemplate(), right.messagesTemplate());
        boolean varsChanged = !Objects.equals(left.variablesSchema(), right.variablesSchema());
        boolean aliasChanged = !Objects.equals(left.modelAlias(), right.modelAlias())
                || !Objects.equals(left.modelOptions(), right.modelOptions());
        boolean outSchemaChanged = !Objects.equals(left.outputSchema(), right.outputSchema());

        List<String> changedFields = new ArrayList<>();
        if (sysChanged) changedFields.add("systemTemplate");
        if (userChanged) changedFields.add("userTemplate");
        if (varsChanged) changedFields.add("variablesSchema");
        if (aliasChanged) changedFields.add("modelConfig");
        if (outSchemaChanged) changedFields.add("outputSchema");

        return new PromptVersionDiffView(
                left.projectCode(),
                left.promptKey(),
                fromVersion,
                toVersion,
                !changedFields.isEmpty(),
                sysChanged,
                userChanged,
                varsChanged,
                aliasChanged,
                outSchemaChanged,
                left.contentDigest(),
                right.contentDigest(),
                List.copyOf(changedFields),
                snapshotForDiff(left),
                snapshotForDiff(right));
    }

    private static Map<String, Object> snapshotForDiff(PromptVersionView v) {
        Map<String, Object> snap = new LinkedHashMap<>();
        snap.put("version", v.version());
        snap.put("systemTemplate", v.systemTemplate());
        snap.put("userTemplate", v.userTemplate());
        snap.put("modelAlias", v.modelAlias());
        snap.put("variablesSchema", v.variablesSchema());
        snap.put("outputSchema", v.outputSchema());
        return snap;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> validateAndApplyDefaults(Map<String, Object> schema,
                                                                Map<String, Object> rawVars) {
        Map<String, Object> result = new LinkedHashMap<>(rawVars == null ? Map.of() : rawVars);
        if (schema == null || schema.isEmpty()) {
            return result;
        }
        Map<String, Object> props = schema.get("properties") instanceof Map<?, ?> p
                ? (Map<String, Object>) p : Map.of();
        props.forEach((key, specObj) -> {
            if (!result.containsKey(key) && specObj instanceof Map<?, ?> spec && spec.containsKey("default")) {
                result.put(key, spec.get("default"));
            }
        });
        if (schema.get("required") instanceof Collection<?> reqList) {
            for (Object reqItem : reqList) {
                String field = String.valueOf(reqItem);
                Object val = result.get(field);
                if (val == null || (val instanceof String s && s.isEmpty())) {
                    throw badRequest("Missing required prompt variable: " + field);
                }
            }
        }
        props.forEach((key, specObj) -> {
            Object val = result.get(key);
            if (val == null || !(specObj instanceof Map<?, ?> spec) || !spec.containsKey("type")) {
                return;
            }
            String expectedType = String.valueOf(spec.get("type")).trim().toLowerCase(Locale.ROOT);
            boolean matches = switch (expectedType) {
                case "string" -> val instanceof CharSequence;
                case "integer" -> val instanceof Integer || val instanceof Long;
                case "number" -> val instanceof Number;
                case "boolean" -> val instanceof Boolean;
                case "array" -> val instanceof Collection<?> || val.getClass().isArray();
                case "object" -> val instanceof Map<?, ?>;
                default -> true;
            };
            if (!matches) {
                throw badRequest("Prompt variable '" + key + "' expected type " + expectedType);
            }
        });
        return result;
    }

    private static void validateVariablesSchemaDefinition(Map<String, Object> schema) {
        if (schema == null || schema.isEmpty()) return;
        Object type = schema.get("type");
        if (type != null && !"object".equals(String.valueOf(type))) {
            throw badRequest("variablesSchema root type must be 'object'");
        }
    }

    private String interpolate(String template, Map<String, Object> vars) {
        if (template == null || template.isEmpty()) {
            return template;
        }
        Matcher matcher = VAR_TOKEN_PATTERN.matcher(template);
        StringBuilder sb = new StringBuilder(template.length() + 32);
        int cursor = 0;
        while (matcher.find()) {
            sb.append(template, cursor, matcher.start());
            String path = matcher.group(1);
            Object resolved = resolvePath(vars, path);
            sb.append(renderScalarOrJson(resolved));
            cursor = matcher.end();
        }
        sb.append(template, cursor, template.length());
        return sb.toString();
    }

    private static Object resolvePath(Map<String, Object> vars, String path) {
        if (vars == null || path == null) return "";
        if (vars.containsKey(path)) return vars.get(path);
        String[] parts = path.split("\\.");
        Object cur = vars;
        for (String part : parts) {
            if (!(cur instanceof Map<?, ?> map) || !map.containsKey(part)) {
                return "";
            }
            cur = map.get(part);
        }
        return cur;
    }

    private String renderScalarOrJson(Object val) {
        if (val == null) return "";
        if (val instanceof CharSequence || val instanceof Number || val instanceof Boolean) {
            return String.valueOf(val);
        }
        return writeJson(val);
    }

    private LambdaQueryWrapper<ControlPromptTemplateEntity> projectTemplates(String projectCode) {
        return Wrappers.<ControlPromptTemplateEntity>lambdaQuery()
                .eq(ControlPromptTemplateEntity::getResourceMode, "PROJECT")
                .eq(ControlPromptTemplateEntity::getProjectCode, projectCode);
    }

    private ControlPromptTemplateEntity findProjectTemplate(String projectCode, String promptKey, boolean lock) {
        var query = projectTemplates(projectCode).eq(ControlPromptTemplateEntity::getPromptKey, promptKey);
        if (lock) {
            query.last("FOR UPDATE");
        }
        return templateMapper.selectOne(query);
    }

    private ControlPromptTemplateEntity requireProjectTemplate(String projectCode, String promptKey, boolean lock) {
        var template = findProjectTemplate(projectCode, promptKey, lock);
        if (template == null) {
            throw notFound("Prompt template not found: " + promptKey);
        }
        return template;
    }

    private PromptTemplateSummary toTemplateSummary(ControlPromptTemplateEntity t) {
        return new PromptTemplateSummary(
                t.getProjectCode(),
                t.getPromptKey(),
                t.getName(),
                t.getDescription(),
                t.getLatestVersion() == null ? 0 : t.getLatestVersion(),
                readLabels(t.getLabelsJson()),
                t.getStatus(),
                t.getUpdatedBy(),
                t.getUpdatedAt() == null ? null : t.getUpdatedAt().toInstant(ZoneOffset.UTC).toString());
    }

    private PromptVersionView toVersionView(ControlPromptTemplateEntity t,
                                            ControlPromptVersionEntity v,
                                            String resolvedLabel) {
        return new PromptVersionView(
                v.getProjectCode(),
                v.getPromptKey(),
                t.getName(),
                v.getVersionNumber() == null ? 1 : v.getVersionNumber(),
                resolvedLabel,
                readLabels(t.getLabelsJson()),
                v.getSystemTemplate(),
                v.getUserTemplate(),
                readMessages(v.getMessagesTemplateJson()),
                readMap(v.getVariablesSchemaJson()),
                v.getModelAlias(),
                readMap(v.getModelOptionsJson()),
                readMap(v.getOutputSchemaJson()),
                v.getCommitMessage(),
                v.getContentDigest(),
                v.getCreatedBy(),
                v.getCreatedAt() == null ? null : v.getCreatedAt().toInstant(ZoneOffset.UTC).toString());
    }

    private String computeDigest(String... parts) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                md.update((part == null ? "" : part).getBytes(StandardCharsets.UTF_8));
                md.update((byte) 0x1F);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private Map<String, Integer> readLabels(String json) {
        if (!StringUtils.hasText(json)) return new LinkedHashMap<>();
        try {
            Map<String, Integer> parsed = objectMapper.readValue(json, new TypeReference<>() { });
            return parsed == null ? new LinkedHashMap<>() : new LinkedHashMap<>(parsed);
        } catch (Exception ignored) {
            return new LinkedHashMap<>();
        }
    }

    private Map<String, Object> readMap(String json) {
        if (!StringUtils.hasText(json)) return null;
        try {
            return objectMapper.readValue(json, new TypeReference<>() { });
        } catch (Exception ignored) {
            return null;
        }
    }

    private List<PromptMessageItem> readMessages(String json) {
        if (!StringUtils.hasText(json)) return null;
        try {
            return objectMapper.readValue(json, new TypeReference<>() { });
        } catch (Exception ignored) {
            return null;
        }
    }

    private String writeJson(Object obj) {
        try {
            return objectMapper.writer()
                    .with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                    .writeValueAsString(obj);
        } catch (Exception ex) {
            throw badRequest("Failed to serialize prompt metadata JSON");
        }
    }

    private static String requireProjectCode(String raw) {
        if (!StringUtils.hasText(raw) || !PROJECT_CODE_PATTERN.matcher(raw.trim()).matches()) {
            throw badRequest("Invalid projectCode");
        }
        return raw.trim();
    }

    private static String requirePromptKey(String raw) {
        if (!StringUtils.hasText(raw) || !PROMPT_KEY_PATTERN.matcher(raw.trim()).matches()) {
            throw badRequest("Invalid promptKey (expected lowercase [a-z][a-z0-9_.-]{1,95})");
        }
        return raw.trim();
    }

    private static String requireLabel(String raw) {
        if (!StringUtils.hasText(raw) || !LABEL_PATTERN.matcher(raw.trim().toLowerCase(Locale.ROOT)).matches()) {
            throw badRequest("Invalid prompt label (expected lowercase [a-z][a-z0-9_-]{1,31})");
        }
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    private static String trimOrNull(String raw, int maxLen) {
        if (!StringUtils.hasText(raw)) return null;
        String trimmed = raw.trim();
        if (trimmed.length() <= maxLen) return trimmed;
        int end = Character.isHighSurrogate(trimmed.charAt(maxLen - 1)) ? maxLen - 1 : maxLen;
        return trimmed.substring(0, end);
    }

    private static ResponseStatusException badRequest(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }

    private static ResponseStatusException notFound(String msg) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, msg);
    }
}
