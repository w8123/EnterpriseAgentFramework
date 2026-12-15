package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.identity.PlatformAiApprovalService;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.application.port.McpPlatformExtendedModelSkillPort;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Coordinates Platform MCP operations for external Knowledge provider catalog, Skill agent-binding inspection,
 * owner-approved Skill metadata/online authoring/file editing, and Model pricing/connection-reuse/template creation.
 */
@Service
@RequiredArgsConstructor
public class McpPlatformExtendedModelSkillService {

    public static final String SKILL_STATE_CHANGED = McpPlatformSkillGovernanceService.STATE_CHANGED;
    public static final String MODEL_STATE_CHANGED = McpPlatformModelChangeService.STATE_CHANGED;

    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() { };
    private static final Pattern STANDARD_SKILL_NAME = Pattern.compile("^[a-z0-9]+(?:-[a-z0-9]+)*$");
    private static final Pattern SKILL_PUBLISHER = Pattern.compile("^[a-z0-9][a-z0-9._-]{0,63}$");
    private static final Pattern SKILL_VERSION = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._+-]{0,63}$");
    private static final Pattern MODEL_ID_PATTERN = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}$");
    private static final Set<String> SKILL_VISIBILITIES = Set.of("PRIVATE", "PROJECT", "SHARED", "PUBLIC");
    private static final Set<String> MODEL_TYPES = Set.of("LLM", "EMBEDDING", "RERANKER");
    private static final Set<String> MODEL_STATUSES = Set.of("ACTIVE", "DISABLED");
    private static final Set<String> CURRENCIES = Set.of("CNY", "USD");
    private static final BigDecimal MAX_PRICE = new BigDecimal("100000");
    private static final int MAX_SKILL_FILE_UTF8_BYTES = 48 * 1024;

    private static final List<String> SKILL_SUMMARY_FIELDS = List.of(
            "id", "publisher", "name", "displayName", "description", "visibility",
            "projectCode", "status", "defaultVersionId", "latestVersionId", "versionCount", "updatedAt");
    private static final List<String> STORED_MODEL_FIELDS = List.of(
            "id", "name", "provider", "modelType", "modelName", "protocol", "projectCode",
            "providerAccountId", "connection", "defaultOptions", "paramsSchema", "status", "remark", "updatedAt");
    private static final Set<String> PRICE_INPUT_FIELDS = Set.of(
            "inputPricePerMillion", "outputPricePerMillion", "currency");
    private static final Set<String> TEMPLATE_CREATE_FIELDS = Set.of(
            "name", "modelName", "projectCode", "connection", "defaultOptions", "paramsSchema", "status", "remark");

    private final McpPlatformExtendedModelSkillPort port;
    private final PlatformAiApprovalService approvals;
    private final ObjectMapper json;

    public ResponseEntity<?> externalKnowledgeProviders(ConnectionIdentity actor) {
        try { return port.listExternalKnowledgeProviders(requireSession(actor)); }
        catch (RuntimeException refused) { return skillRefusal(refused); }
    }

    public ResponseEntity<?> skillAgentBindings(ConnectionIdentity actor, long skillId) {
        if (skillId < 1) return ResponseEntity.badRequest().build();
        try { return port.listSkillAgentBindings(requireSession(actor), skillId); }
        catch (RuntimeException refused) { return skillRefusal(refused); }
    }

    public ResponseEntity<?> requestSkillMetadataUpdate(ConnectionIdentity actor, long skillId, String displayName,
                                                        String description, boolean descriptionProvided, String invocationId) {
        return prepareApproval(actor, PlatformAiApprovalService.SKILL_VERSION_GOVERNANCE, true, invocationId, () -> {
            Map<String, Object> frozen = snapshotSkillMetadata(actor, skillId, displayName, description, descriptionProvided);
            return new Prepared(skillMetadataSubject(skillId), frozen);
        });
    }

    public ResponseEntity<?> executeApprovedSkillMetadataUpdate(ConnectionIdentity actor, String approvalId) {
        var claim = approvals.claim(actor, approvalId, PlatformAiApprovalService.SKILL_VERSION_GOVERNANCE);
        var frozen = claim.arguments();
        long skillId;
        String displayName;
        String description;
        try {
            if (!"UPDATE_METADATA".equals(frozen.get("operation"))) throw skillChanged();
            skillId = ((Number) frozen.get("skillId")).longValue();
            if (!skillMetadataSubject(skillId).equals(claim.subject())) throw skillChanged();
            Map<String, Object> cmd = json.convertValue(frozen.get("command"), MAP);
            displayName = (String) cmd.get("displayName");
            description = (String) cmd.get("description");
            verifyUnchanged(frozen, snapshotSkillMetadata(actor, skillId, displayName, description, true), true);
        } catch (RuntimeException denied) {
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_PRE_DISPATCH_FAILED");
            return skillRefusal(denied);
        }
        return finishDispatch(actor, approvalId, true, false,
                () -> port.updateSkillMetadata(requireSession(actor), skillId, displayName, description),
                res -> confirmedSkillMetadata(res, skillId, displayName),
                Map.of("skillId", skillId),
                "Skill 元数据更新结果未确认，请查询原审批并用 reachai_skill_get 重新读取 Skill，不要新建申请直接重试。");
    }

    public ResponseEntity<?> requestSkillAuthor(ConnectionIdentity actor, String publisher, String name,
                                                String displayName, String description, String visibility,
                                                String projectCode, String version, String skillMd,
                                                Boolean publishImmediately, String invocationId) {
        return prepareApproval(actor, PlatformAiApprovalService.SKILL_VERSION_GOVERNANCE, true, invocationId, () -> {
            Map<String, Object> frozen = snapshotSkillAuthor(actor, publisher, name, displayName, description,
                    visibility, projectCode, version, skillMd, publishImmediately);
            Map<String, Object> cmd = json.convertValue(frozen.get("command"), MAP);
            return new Prepared(skillAuthorSubject(String.valueOf(cmd.get("publisher")), String.valueOf(cmd.get("name"))), frozen);
        });
    }

    public ResponseEntity<?> executeApprovedSkillAuthor(ConnectionIdentity actor, String approvalId) {
        var claim = approvals.claim(actor, approvalId, PlatformAiApprovalService.SKILL_VERSION_GOVERNANCE);
        var frozen = claim.arguments();
        String publisher, name, displayName, description, visibility, projectCode, version, skillMd;
        boolean publishImmediately;
        try {
            if (!"AUTHOR_SKILL".equals(frozen.get("operation"))) throw skillChanged();
            Map<String, Object> cmd = json.convertValue(frozen.get("command"), MAP);
            publisher = (String) cmd.get("publisher");
            name = (String) cmd.get("name");
            displayName = (String) cmd.get("displayName");
            description = (String) cmd.get("description");
            visibility = (String) cmd.get("visibility");
            projectCode = (String) cmd.get("projectCode");
            version = (String) cmd.get("version");
            skillMd = (String) cmd.get("skillMd");
            publishImmediately = Boolean.TRUE.equals(cmd.get("publishImmediately"));
            if (!skillAuthorSubject(publisher, name).equals(claim.subject())) throw skillChanged();
            if (skillMd == null || !sha256Hex(skillMd).equals(cmd.get("skillMdSha256"))) throw skillChanged();
            verifyUnchanged(frozen, snapshotSkillAuthor(actor, publisher, name, displayName, description,
                    visibility, projectCode, version, skillMd, publishImmediately), true);
        } catch (RuntimeException denied) {
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_PRE_DISPATCH_FAILED");
            return skillRefusal(denied);
        }
        return finishDispatch(actor, approvalId, true, false,
                () -> port.authorSkill(requireSession(actor), publisher, name, displayName, description,
                        visibility, projectCode, version, skillMd, publishImmediately),
                res -> confirmedSkillImportResult(res, null, name),
                Map.of("publisher", publisher, "name", name),
                "在线编写 Skill 执行结果未确认，请先用 reachai_skills_list 查询是否已创建，不要新建申请直接重试。");
    }

    public ResponseEntity<?> requestSkillVersionEdit(ConnectionIdentity actor, long skillId, long versionId,
                                                     String path, String content, String version,
                                                     String releaseNote, Boolean publishImmediately, String invocationId) {
        return prepareApproval(actor, PlatformAiApprovalService.SKILL_VERSION_GOVERNANCE, true, invocationId, () -> {
            Map<String, Object> frozen = snapshotSkillVersionEdit(actor, skillId, versionId, path, content,
                    version, releaseNote, publishImmediately);
            return new Prepared(skillEditSubject(skillId, versionId), frozen);
        });
    }

    public ResponseEntity<?> executeApprovedSkillVersionEdit(ConnectionIdentity actor, String approvalId) {
        var claim = approvals.claim(actor, approvalId, PlatformAiApprovalService.SKILL_VERSION_GOVERNANCE);
        var frozen = claim.arguments();
        long skillId, baseVersionId;
        String path, content, targetVersion, releaseNote;
        boolean publishImmediately;
        try {
            if (!"EDIT_VERSION_FILE".equals(frozen.get("operation"))) throw skillChanged();
            skillId = ((Number) frozen.get("skillId")).longValue();
            baseVersionId = ((Number) frozen.get("baseVersionId")).longValue();
            if (!skillEditSubject(skillId, baseVersionId).equals(claim.subject())) throw skillChanged();
            Map<String, Object> cmd = json.convertValue(frozen.get("command"), MAP);
            path = (String) cmd.get("path");
            content = (String) cmd.get("content");
            targetVersion = (String) cmd.get("version");
            releaseNote = (String) cmd.get("releaseNote");
            publishImmediately = Boolean.TRUE.equals(cmd.get("publishImmediately"));
            if (content == null || !sha256Hex(content).equals(cmd.get("contentSha256"))) throw skillChanged();
            verifyUnchanged(frozen, snapshotSkillVersionEdit(actor, skillId, baseVersionId, path, content,
                    targetVersion, releaseNote, publishImmediately), true);
        } catch (RuntimeException denied) {
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_PRE_DISPATCH_FAILED");
            return skillRefusal(denied);
        }
        return finishDispatch(actor, approvalId, true, false,
                () -> port.editSkillVersionFile(requireSession(actor), skillId, baseVersionId,
                        path, content, targetVersion, releaseNote, publishImmediately),
                res -> confirmedSkillImportResult(res, skillId, null),
                Map.of("skillId", skillId, "baseVersionId", baseVersionId),
                "在线编辑 Skill 版本结果未确认，请先用 reachai_skill_get 查询版本列表，不要新建申请直接重试。");
    }

    public ResponseEntity<?> requestModelPriceUpdate(ConnectionIdentity actor, String modelId,
                                                     Map<String, Object> priceFields, String invocationId) {
        return prepareApproval(actor, PlatformAiApprovalService.MODEL_INSTANCE_CHANGE, false, invocationId, () ->
                new Prepared(modelPriceSubject(modelId), snapshotModelPriceUpdate(actor, modelId, priceFields)));
    }

    public ResponseEntity<?> executeApprovedModelPriceUpdate(ConnectionIdentity actor, String approvalId) {
        var claim = approvals.claim(actor, approvalId, PlatformAiApprovalService.MODEL_INSTANCE_CHANGE);
        var frozen = claim.arguments();
        String modelId;
        Map<String, Object> afterPrice;
        try {
            if (!"UPDATE_PRICE".equals(frozen.get("operation"))) throw modelChanged();
            modelId = (String) frozen.get("modelId");
            if (!modelPriceSubject(modelId).equals(claim.subject())) throw modelChanged();
            afterPrice = json.convertValue(frozen.get("afterPrice"), MAP);
            verifyUnchanged(frozen, snapshotModelPriceUpdate(actor, modelId, afterPrice), false);
        } catch (RuntimeException denied) {
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_PRE_DISPATCH_FAILED");
            return modelRefusal(denied);
        }
        return finishDispatch(actor, approvalId, false, true,
                () -> port.updateModelPrice(modelId, afterPrice),
                res -> confirmedModelPrice(res, modelId, String.valueOf(afterPrice.get("currency"))),
                Map.of("modelId", modelId),
                "模型单价更新结果未确认，请先用 reachai_model_price_get 查询当前单价，不要新建申请直接重试。");
    }

    public ResponseEntity<?> requestModelConnectionCreate(ConnectionIdentity actor, String sourceModelId,
                                                          String name, String modelType, String modelName, String invocationId) {
        return prepareApproval(actor, PlatformAiApprovalService.MODEL_INSTANCE_CHANGE, false, invocationId, () ->
                new Prepared(modelConnectionSubject(sourceModelId),
                        snapshotModelConnectionCreate(actor, sourceModelId, name, modelType, modelName)));
    }

    public ResponseEntity<?> executeApprovedModelConnectionCreate(ConnectionIdentity actor, String approvalId) {
        var claim = approvals.claim(actor, approvalId, PlatformAiApprovalService.MODEL_INSTANCE_CHANGE);
        var frozen = claim.arguments();
        String sourceModelId;
        Map<String, Object> command;
        try {
            if (!"CREATE_CONNECTION_MODEL".equals(frozen.get("operation"))) throw modelChanged();
            sourceModelId = (String) frozen.get("sourceModelId");
            if (!modelConnectionSubject(sourceModelId).equals(claim.subject())) throw modelChanged();
            command = json.convertValue(frozen.get("command"), MAP);
            verifyUnchanged(frozen, snapshotModelConnectionCreate(actor, sourceModelId,
                    (String) command.get("name"), (String) command.get("modelType"), (String) command.get("modelName")), false);
        } catch (RuntimeException denied) {
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_PRE_DISPATCH_FAILED");
            return modelRefusal(denied);
        }
        return finishDispatch(actor, approvalId, false, true,
                () -> port.createConnectionModel(sourceModelId, command),
                res -> confirmedCreatedModel(res, String.valueOf(command.get("name"))),
                Map.of("sourceModelId", sourceModelId),
                "复用已保存连接新建模型结果未确认，请先用 reachai_models_list 查询模型列表，不要新建申请直接重试。");
    }

    public ResponseEntity<?> testConnectionModel(ConnectionIdentity actor, String sourceModelId,
                                                 String modelType, String modelName) {
        String normalizedType;
        String normalizedModelName;
        try {
            JsonNode source = manageable(requireSession(actor), sourceModelId);
            if ("ARCHIVED".equals(source.path("status").asText())) return ResponseEntity.badRequest().build();
            normalizedType = validateModelType(modelType);
            normalizedModelName = requiredTrimmed(modelName, 256);
        } catch (RuntimeException refused) {
            return modelRefusal(refused);
        }
        ResponseEntity<?> response = port.testConnectionModel(sourceModelId,
                Map.of("modelType", normalizedType, "modelName", normalizedModelName));
        if (response == null || response.getStatusCode().is5xxServerError()) {
            return ResponseEntity.accepted().body(Map.of("status", "UNKNOWN", "modelId", sourceModelId,
                    "modelName", normalizedModelName, "message", "连接测试结果未确认，可以稍后再次测试；该探测不会保存模型实例。"));
        }
        if (!response.getStatusCode().is2xxSuccessful()) return ResponseEntity.status(response.getStatusCode()).build();
        return ResponseEntity.ok(PlatformConnectionSecrets.masked(json.convertValue(response.getBody(), Object.class)));
    }

    public ResponseEntity<?> requestModelFromTemplateCreate(ConnectionIdentity actor, String templateId,
                                                            Map<String, Object> fields, String invocationId) {
        return prepareApproval(actor, PlatformAiApprovalService.MODEL_INSTANCE_CHANGE, false, invocationId, () ->
                new Prepared(modelTemplateSubject(templateId),
                        snapshotModelFromTemplateCreate(actor, templateId, fields, true)));
    }

    public ResponseEntity<?> executeApprovedModelFromTemplateCreate(ConnectionIdentity actor, String approvalId,
                                                                    Map<String, Object> secrets) {
        var claim = approvals.claim(actor, approvalId, PlatformAiApprovalService.MODEL_INSTANCE_CHANGE);
        var frozen = claim.arguments();
        String templateId;
        Map<String, Object> after;
        Map<String, Object> resolvedBody;
        try {
            if (!"CREATE_FROM_TEMPLATE".equals(frozen.get("operation"))) throw modelChanged();
            templateId = (String) frozen.get("templateId");
            if (!modelTemplateSubject(templateId).equals(claim.subject())) throw modelChanged();
            after = json.convertValue(frozen.get("after"), MAP);
            verifyUnchanged(frozen, snapshotModelFromTemplateCreate(actor, templateId, after, false), false);
            Map<String, Object> presented = secrets == null ? Map.of() : secrets;
            resolvedBody = new LinkedHashMap<>(after);
            if (after.get("connection") != null) {
                resolvedBody.put("connection", PlatformConnectionSecrets.withSecrets(after.get("connection"), presented));
            } else if (!presented.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unexpected secrets");
            }
        } catch (RuntimeException denied) {
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_PRE_DISPATCH_FAILED");
            return modelRefusal(denied);
        }
        return finishDispatch(actor, approvalId, false, true,
                () -> port.createModelFromTemplate(templateId, resolvedBody),
                res -> confirmedCreatedModel(res, String.valueOf(after.get("name"))),
                Map.of("templateId", templateId),
                "从模板创建模型实例结果未确认，请先用 reachai_models_list 查询模型列表，不要新建申请直接重试。");
    }

    // ---- Shared Approval Pipeline ----

    private record Prepared(String subject, Map<String, Object> frozen) { }

    private ResponseEntity<?> prepareApproval(ConnectionIdentity actor, String action, boolean skillDomain,
                                              String invocationId, Supplier<Prepared> builder) {
        Prepared prepared;
        try { prepared = builder.get(); }
        catch (RuntimeException refused) { return skillDomain ? skillRefusal(refused) : modelRefusal(refused); }
        prepared.frozen().put("invocationId", invocationId);
        return ResponseEntity.ok(approvals.prepare(actor, action, prepared.subject(), prepared.frozen()));
    }

    private void verifyUnchanged(Map<String, Object> frozen, Map<String, Object> latest, boolean skillDomain) {
        latest.put("invocationId", frozen.get("invocationId"));
        if (!json.valueToTree(latest).equals(json.valueToTree(frozen))) {
            throw skillDomain ? skillChanged() : modelChanged();
        }
    }

    private ResponseEntity<?> finishDispatch(ConnectionIdentity actor, String approvalId, boolean skillDomain,
                                             boolean maskBody, Supplier<ResponseEntity<?>> call,
                                             Predicate<ResponseEntity<?>> confirmed,
                                             Map<String, Object> unknownFields, String unknownMessage) {
        String rejectedCode = skillDomain ? "PLATFORM_APPROVAL_SKILL_REJECTED" : "PLATFORM_APPROVAL_MODEL_REJECTED";
        ResponseEntity<?> response;
        try {
            response = call.get();
        } catch (RuntimeException failure) {
            var denied = skillDomain ? skillRefusal(failure) : modelRefusal(failure);
            if (denied.getStatusCode().is4xxClientError()) {
                approvals.finish(actor, approvalId, "FAILED", rejectedCode);
                return denied;
            }
            return unknownOutcome(actor, approvalId, unknownFields, unknownMessage);
        }
        if (response != null && response.getStatusCode().is4xxClientError()) {
            approvals.finish(actor, approvalId, "FAILED", rejectedCode);
            return ResponseEntity.status(response.getStatusCode()).build();
        }
        if (!confirmed.test(response)) {
            return unknownOutcome(actor, approvalId, unknownFields, unknownMessage);
        }
        approvals.finish(actor, approvalId, "SUCCEEDED", null);
        return maskBody
                ? ResponseEntity.ok(PlatformConnectionSecrets.masked(json.convertValue(response.getBody(), Object.class)))
                : response;
    }

    // ---- Domain Snapshots ----

    private Map<String, Object> snapshotSkillMetadata(ConnectionIdentity actor, long skillId, String rawDisplayName,
                                                      String rawDescription, boolean descriptionProvided) {
        if (skillId < 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid skillId");
        String displayName = requiredTrimmed(rawDisplayName, 128);
        String explicitDescription = null;
        if (descriptionProvided && rawDescription != null) {
            explicitDescription = rawDescription.trim();
            if (explicitDescription.length() > 1024) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        JsonNode detail = unwrapSuccessBody(port.getSkillDetail(requireSession(actor), skillId));
        JsonNode skill = detail.path("skill");
        if (!skill.path("id").canConvertToLong() || skill.path("id").asLong() != skillId) throw skillChanged();
        if (!detail.path("actions").path("canEdit").asBoolean(false)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);

        String effectiveDescription = descriptionProvided
                ? (explicitDescription == null ? "" : explicitDescription)
                : (skill.hasNonNull("description") ? skill.path("description").asText() : null);
        Map<String, Object> before = new LinkedHashMap<>();
        for (String field : SKILL_SUMMARY_FIELDS) before.put(field, json.convertValue(skill.get(field), Object.class));

        Map<String, Object> command = new LinkedHashMap<>();
        command.put("displayName", displayName); command.put("description", effectiveDescription);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("contractVersion", 1); result.put("operation", "UPDATE_METADATA");
        result.put("skillId", skillId); result.put("before", before); result.put("command", command);
        return canonicalize(result, true);
    }

    private Map<String, Object> snapshotSkillAuthor(ConnectionIdentity actor, String rawPublisher, String rawName,
                                                    String rawDisplayName, String rawDescription, String rawVisibility,
                                                    String rawProjectCode, String rawVersion, String rawSkillMd,
                                                    Boolean rawPublishImmediately) {
        PlatformAuthenticatedSession session = requireSession(actor);
        String name = normalizeStandardSkillName(rawName);
        String displayName = requiredTrimmed(rawDisplayName, 128);
        String description = rawDescription == null ? "" : rawDescription.trim();
        if (description.length() > 1024) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        String visibility = !StringUtils.hasText(rawVisibility) ? "PRIVATE" : rawVisibility.trim().toUpperCase(Locale.ROOT);
        if (!SKILL_VISIBILITIES.contains(visibility)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        String projectCode = normalizeSkillProjectCode(visibility, rawProjectCode);
        String publisher = resolveAndValidatePublisher(rawPublisher, visibility, projectCode);
        String version = !StringUtils.hasText(rawVersion) ? "1.0.0" : rawVersion.trim();
        if (!SKILL_VERSION.matcher(version).matches()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        if (rawSkillMd == null || rawSkillMd.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        String normalizedSkillMd = rawSkillMd.replace("\r\n", "\n");
        if (normalizedSkillMd.getBytes(StandardCharsets.UTF_8).length > MAX_SKILL_FILE_UTF8_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        boolean publishImmediately = Boolean.TRUE.equals(rawPublishImmediately);
        requireSkillAuthorScope(session, visibility, projectCode, publishImmediately);

        JsonNode visibleSkills = unwrapSuccessBody(port.listSkills(session, name));
        Map<String, Object> existingSkill = null;
        if (visibleSkills != null && visibleSkills.isArray()) {
            for (JsonNode item : visibleSkills) {
                if (name.equals(item.path("name").asText())
                        && publisher.equals(item.path("publisher").asText())
                        && visibility.equalsIgnoreCase(item.path("visibility").asText())
                        && Objects.equals(projectCode, textOrNull(item.get("projectCode")))) {
                    if (version.equals(item.path("latestVersion").asText())
                            || version.equals(item.path("defaultVersion").asText())) {
                        throw skillChanged();
                    }
                    existingSkill = new LinkedHashMap<>();
                    for (String k : List.of("id", "versionCount", "latestVersionId", "defaultVersionId", "updatedAt")) {
                        existingSkill.put(k, json.convertValue(item.get(k), Object.class));
                    }
                    break;
                }
            }
        }

        Map<String, Object> command = new LinkedHashMap<>();
        command.put("publisher", publisher); command.put("name", name);
        command.put("displayName", displayName); command.put("description", description);
        command.put("visibility", visibility); command.put("projectCode", projectCode);
        command.put("version", version); command.put("publishImmediately", publishImmediately);
        command.put("skillMdSha256", sha256Hex(normalizedSkillMd)); command.put("skillMd", normalizedSkillMd);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("contractVersion", 1); result.put("operation", "AUTHOR_SKILL");
        result.put("existingSkill", existingSkill); result.put("command", command);
        return canonicalize(result, true);
    }

    private Map<String, Object> snapshotSkillVersionEdit(ConnectionIdentity actor, long skillId, long versionId,
                                                         String rawPath, String rawContent, String rawVersion,
                                                         String rawReleaseNote, Boolean rawPublishImmediately) {
        if (skillId < 1 || versionId < 1 || rawContent == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        String normalizedPath = normalizeEditablePath(rawPath);
        String normalizedContent = rawContent.replace("\r\n", "\n");
        if (normalizedContent.getBytes(StandardCharsets.UTF_8).length > MAX_SKILL_FILE_UTF8_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        String targetVersion = null;
        if (StringUtils.hasText(rawVersion)) {
            targetVersion = rawVersion.trim();
            if (!SKILL_VERSION.matcher(targetVersion).matches()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        String releaseNote = null;
        if (StringUtils.hasText(rawReleaseNote)) {
            releaseNote = rawReleaseNote.trim();
            if (releaseNote.length() > 400) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        boolean publishImmediately = Boolean.TRUE.equals(rawPublishImmediately);

        PlatformAuthenticatedSession session = requireSession(actor);
        JsonNode detail = unwrapSuccessBody(port.getSkillDetail(session, skillId));
        JsonNode skill = detail.path("skill");
        if (!skill.path("id").canConvertToLong() || skill.path("id").asLong() != skillId) throw skillChanged();
        JsonNode actions = detail.path("actions");
        if (!actions.path("canAuthor").asBoolean(false)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if (publishImmediately && (!actions.path("canReview").asBoolean(false) || !actions.path("canPublish").asBoolean(false))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }

        JsonNode baseVersion = null;
        for (JsonNode candidate : detail.path("versions")) {
            if (candidate.path("id").canConvertToLong() && candidate.path("id").asLong() == versionId) baseVersion = candidate;
            if (targetVersion != null && targetVersion.equals(candidate.path("version").asText())) throw skillChanged();
        }
        if (baseVersion == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);

        boolean baseFileExists = false;
        String baseFileSha256 = null;
        ResponseEntity<?> previewRes = port.previewSkillFile(session, skillId, versionId, normalizedPath);
        if (previewRes != null && previewRes.getStatusCode().is2xxSuccessful() && previewRes.getBody() != null) {
            baseFileExists = true;
            baseFileSha256 = textOrNull(json.valueToTree(previewRes.getBody()).get("sha256"));
        } else if (previewRes == null || previewRes.getStatusCode().value() != HttpStatus.NOT_FOUND.value()) {
            throw new ResponseStatusException(previewRes == null ? HttpStatus.SERVICE_UNAVAILABLE : previewRes.getStatusCode());
        }

        Map<String, Object> baseline = new LinkedHashMap<>();
        for (String field : List.of("publisher", "name", "displayName", "visibility", "projectCode",
                "defaultVersionId", "latestVersionId", "versionCount")) {
            baseline.put(field, json.convertValue(skill.get(field), Object.class));
        }
        baseline.put("baseVersion", json.convertValue(baseVersion.get("version"), Object.class));
        baseline.put("baseStatus", json.convertValue(baseVersion.get("status"), Object.class));
        baseline.put("baseSourceSha256", json.convertValue(baseVersion.get("sourceSha256"), Object.class));
        baseline.put("baseContentTreeSha256", json.convertValue(baseVersion.get("contentTreeSha256"), Object.class));
        baseline.put("baseFileExists", baseFileExists);
        baseline.put("baseFileSha256", baseFileSha256);

        Map<String, Object> command = new LinkedHashMap<>();
        command.put("path", normalizedPath); command.put("version", targetVersion);
        command.put("releaseNote", releaseNote); command.put("publishImmediately", publishImmediately);
        command.put("contentSha256", sha256Hex(normalizedContent)); command.put("content", normalizedContent);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("contractVersion", 1); result.put("operation", "EDIT_VERSION_FILE");
        result.put("skillId", skillId); result.put("baseVersionId", versionId);
        result.put("baseline", baseline); result.put("command", command);
        return canonicalize(result, true);
    }

    private Map<String, Object> snapshotModelPriceUpdate(ConnectionIdentity actor, String modelId,
                                                         Map<String, Object> priceFields) {
        JsonNode stored = manageable(requireSession(actor), modelId);
        if (priceFields == null || priceFields.isEmpty() || !PRICE_INPUT_FIELDS.containsAll(priceFields.keySet())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        JsonNode currentPrice = unwrapSuccessBody(port.getModelPrice(modelId));
        if (currentPrice == null || !modelId.equals(currentPrice.path("modelInstanceId").asText())) throw modelChanged();

        BigDecimal beforeInput = parseDecimalOrNull(currentPrice.get("inputPricePerMillion"));
        BigDecimal beforeOutput = parseDecimalOrNull(currentPrice.get("outputPricePerMillion"));
        String beforeCurrency = currentPrice.hasNonNull("currency") && !currentPrice.path("currency").asText().isBlank()
                ? currentPrice.path("currency").asText().trim().toUpperCase(Locale.ROOT) : "CNY";

        BigDecimal afterInput = priceFields.containsKey("inputPricePerMillion")
                ? validatePriceAmount(priceFields.get("inputPricePerMillion")) : beforeInput;
        BigDecimal afterOutput = priceFields.containsKey("outputPricePerMillion")
                ? validatePriceAmount(priceFields.get("outputPricePerMillion")) : beforeOutput;
        String afterCurrency = priceFields.containsKey("currency") && priceFields.get("currency") != null
                ? validateCurrency(priceFields.get("currency")) : beforeCurrency;

        Map<String, Object> instance = new LinkedHashMap<>();
        for (String field : List.of("id", "name", "provider", "modelType", "modelName", "projectCode", "status", "updatedAt")) {
            instance.put(field, PlatformConnectionSecrets.masked(json.convertValue(stored.get(field), Object.class)));
        }
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("inputPricePerMillion", beforeInput);
        before.put("outputPricePerMillion", beforeOutput);
        before.put("currency", beforeCurrency);
        before.put("updatedAt", json.convertValue(currentPrice.get("updatedAt"), Object.class));

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("inputPricePerMillion", afterInput);
        after.put("outputPricePerMillion", afterOutput);
        after.put("currency", afterCurrency);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("contractVersion", 1);
        result.put("operation", "UPDATE_PRICE");
        result.put("modelId", modelId);
        result.put("instance", instance);
        result.put("beforePrice", before);
        result.put("afterPrice", after);
        return canonicalize(result, false);
    }

    private Map<String, Object> snapshotModelConnectionCreate(ConnectionIdentity actor, String sourceModelId,
                                                              String rawName, String rawModelType, String rawModelName) {
        JsonNode stored = manageable(requireSession(actor), sourceModelId);
        if ("ARCHIVED".equals(stored.path("status").asText())
                || (stored.hasNonNull("providerAccountId") && !stored.path("providerAccountId").asText().isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        String name = requiredTrimmed(rawName, 128);
        String modelType = validateModelType(rawModelType);
        String modelName = requiredTrimmed(rawModelName, 256);

        Map<String, Object> source = new LinkedHashMap<>();
        for (String field : STORED_MODEL_FIELDS) {
            source.put(field, PlatformConnectionSecrets.masked(json.convertValue(stored.get(field), Object.class)));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("contractVersion", 1);
        result.put("operation", "CREATE_CONNECTION_MODEL");
        result.put("sourceModelId", sourceModelId);
        result.put("source", source);
        result.put("command", Map.of("name", name, "modelType", modelType, "modelName", modelName));
        return canonicalize(result, false);
    }

    private Map<String, Object> snapshotModelFromTemplateCreate(ConnectionIdentity actor, String templateId,
                                                                Map<String, Object> input, boolean fresh) {
        if (!validId(templateId) || input == null || input.isEmpty() || !TEMPLATE_CREATE_FIELDS.containsAll(input.keySet())
                || !(input.get("name") instanceof String rawName)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        String name = requiredTrimmed(rawName, 128);
        String projectCode = null;
        if (input.get("projectCode") != null) {
            if (!(input.get("projectCode") instanceof String rawProject)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            if (!rawProject.isBlank()) {
                projectCode = rawProject.trim();
                if (!validId(projectCode)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
        }
        requireModelManage(requireSession(actor), projectCode);

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("name", name);
        if (projectCode != null) after.put("projectCode", projectCode);
        if (input.get("modelName") != null) {
            if (!(input.get("modelName") instanceof String mn)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            after.put("modelName", requiredTrimmed(mn, 256));
        }
        if (input.get("status") != null) {
            if (!(input.get("status") instanceof String st) || !MODEL_STATUSES.contains(st)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
            after.put("status", st);
        }
        if (input.get("remark") != null) {
            if (!(input.get("remark") instanceof String rm) || rm.length() > 512) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
            after.put("remark", rm);
        }
        if (input.get("defaultOptions") != null) {
            if (!(input.get("defaultOptions") instanceof Map<?, ?>)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            after.put("defaultOptions", input.get("defaultOptions"));
        }
        if (input.get("paramsSchema") != null) {
            if (!(input.get("paramsSchema") instanceof Map<?, ?>) && !(input.get("paramsSchema") instanceof List<?>)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
            after.put("paramsSchema", input.get("paramsSchema"));
        }
        if (input.containsKey("connection") && input.get("connection") != null) {
            validateTemplateConnection(input.get("connection"), fresh);
            if (fresh) {
                after.put("connection", PlatformConnectionSecrets.fingerprinted(input.get("connection")));
            } else {
                PlatformConnectionSecrets.verifyFingerprints(input.get("connection"));
                after.put("connection", input.get("connection"));
            }
        }

        JsonNode tpl = unwrapSuccessBody(port.getModelTemplate(templateId));
        if (tpl == null || !templateId.equals(tpl.path("id").asText())) throw modelChanged();
        if (tpl.has("enabled") && !tpl.path("enabled").asBoolean(true)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);

        Map<String, Object> templateSnapshot = new LinkedHashMap<>();
        for (String field : List.of("id", "name", "provider", "modelType", "modelName", "protocol", "enabled", "connectionDefaults")) {
            templateSnapshot.put(field, PlatformConnectionSecrets.masked(json.convertValue(tpl.get(field), Object.class)));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("contractVersion", 1);
        result.put("operation", "CREATE_FROM_TEMPLATE");
        result.put("templateId", templateId);
        result.put("template", templateSnapshot);
        result.put("after", after);
        return canonicalize(result, false);
    }

    // ---- Validation & Scope Checks ----

    private static void validateTemplateConnection(Object rawConnection, boolean fresh) {
        if (!(rawConnection instanceof Map<?, ?> conn)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        for (Map.Entry<?, ?> entry : conn.entrySet()) {
            if (!PlatformConnectionSecrets.sensitive(String.valueOf(entry.getKey()))) continue;
            Object val = entry.getValue();
            if (fresh) {
                if (val != null && (!(val instanceof String text) || text.isBlank() || text.contains(PlatformConnectionSecrets.MASK))) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
                }
            } else if (val instanceof Map<?, ?> fp
                    && (!(fp.get("secretSalt") instanceof String) || !(fp.get("secretSha256") instanceof String))) {
                throw modelChanged();
            }
        }
    }

    private JsonNode manageable(PlatformAuthenticatedSession session, String modelId) {
        if (!validId(modelId)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        ResponseEntity<?> response = port.getModelInstance(session, modelId);
        if (response == null || !response.getStatusCode().is2xxSuccessful()) {
            throw new ResponseStatusException(response == null ? HttpStatus.SERVICE_UNAVAILABLE : response.getStatusCode());
        }
        JsonNode body = json.valueToTree(response.getBody());
        JsonNode model = body != null && body.has("data") ? body.get("data") : body;
        if (model == null || !modelId.equals(model.path("id").asText())) throw modelChanged();
        String projectCode = model.path("projectCode").isTextual() && !model.path("projectCode").asText().isBlank()
                ? model.path("projectCode").asText().trim() : null;
        requireModelManage(session, projectCode);
        return model;
    }

    private static void requireModelManage(PlatformAuthenticatedSession session, String projectCode) {
        boolean allowed = projectCode == null
                ? session.hasGlobalPermission(PlatformPermissions.MODEL_MANAGE)
                : session.hasResourcePermission(PlatformPermissions.MODEL_MANAGE, "PROJECT", null, projectCode);
        if (!allowed) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    private static void requireSkillAuthorScope(PlatformAuthenticatedSession session, String visibility,
                                                String projectCode, boolean publishImmediately) {
        if (!hasAnyPermission(session, PlatformPermissions.SKILL_READ)
                || !hasAnyPermission(session, PlatformPermissions.SKILL_IMPORT)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        if (isPlatformAdmin(session)) return;
        if ("PROJECT".equals(visibility)) {
            if (!session.hasResourcePermission(PlatformPermissions.SKILL_IMPORT, "PROJECT", null, projectCode)
                    || (publishImmediately && (!session.hasResourcePermission(PlatformPermissions.SKILL_REVIEW, "PROJECT", null, projectCode)
                        || !session.hasResourcePermission(PlatformPermissions.SKILL_PUBLISH, "PROJECT", null, projectCode)))) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            }
        } else if ("SHARED".equals(visibility) || "PUBLIC".equals(visibility)) {
            if (!session.hasGlobalPermission(PlatformPermissions.SKILL_IMPORT)
                    || (publishImmediately && (!session.hasGlobalPermission(PlatformPermissions.SKILL_REVIEW)
                        || !session.hasGlobalPermission(PlatformPermissions.SKILL_PUBLISH)))) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            }
        } else if (publishImmediately
                && (!hasAnyPermission(session, PlatformPermissions.SKILL_REVIEW)
                    || !hasAnyPermission(session, PlatformPermissions.SKILL_PUBLISH))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    private static boolean hasAnyPermission(PlatformAuthenticatedSession session, String permission) {
        return session != null && session.permissions() != null
                && (session.permissions().contains(PlatformPermissions.ALL) || session.permissions().contains(permission));
    }

    private static boolean isPlatformAdmin(PlatformAuthenticatedSession session) {
        return session != null && session.roles() != null && session.roles().stream().anyMatch("PLATFORM_ADMIN"::equalsIgnoreCase);
    }

    private static PlatformAuthenticatedSession requireSession(ConnectionIdentity actor) {
        if (actor == null || actor.session() == null || actor.session().user() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        return actor.session();
    }

    private static String normalizeStandardSkillName(String rawName) {
        String trimmed = rawName == null ? "" : rawName.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty() || trimmed.length() > 64 || !STANDARD_SKILL_NAME.matcher(trimmed).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return trimmed;
    }

    private static String normalizeSkillProjectCode(String visibility, String rawProjectCode) {
        if ("PROJECT".equals(visibility)) {
            if (!StringUtils.hasText(rawProjectCode) || !validId(rawProjectCode.trim())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            return rawProjectCode.trim();
        }
        if (StringUtils.hasText(rawProjectCode)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return null;
    }

    private static String resolveAndValidatePublisher(String requested, String visibility, String projectCode) {
        if (StringUtils.hasText(requested)) {
            String normalized = requested.trim().toLowerCase(Locale.ROOT);
            if ("reachai".equals(normalized)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            if (!SKILL_PUBLISHER.matcher(normalized).matches()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            return normalized;
        }
        if ("PROJECT".equals(visibility) && StringUtils.hasText(projectCode)) {
            String candidate = projectCode.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "-");
            if (!candidate.isEmpty() && !"reachai".equals(candidate) && Character.isLetterOrDigit(candidate.charAt(0))) {
                return candidate.length() > 64 ? candidate.substring(0, 64) : candidate;
            }
        }
        return "community";
    }

    static String normalizeEditablePath(String rawPath) {
        if (!StringUtils.hasText(rawPath)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        String normalized = rawPath.trim().replace('\\', '/');
        while (normalized.startsWith("/")) normalized = normalized.substring(1);
        if (normalized.isEmpty() || normalized.endsWith("/") || normalized.length() > 240) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        for (String segment : normalized.split("/")) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)
                    || ".git".equalsIgnoreCase(segment) || "__MACOSX".equalsIgnoreCase(segment)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
        }
        return "skill.md".equalsIgnoreCase(normalized) ? "SKILL.md" : normalized;
    }

    private static String requiredTrimmed(String raw, int maxLen) {
        if (!StringUtils.hasText(raw) || raw.trim().length() > maxLen) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return raw.trim();
    }

    private static String validateModelType(String rawModelType) {
        if (rawModelType == null || !MODEL_TYPES.contains(rawModelType)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return rawModelType;
    }

    private static BigDecimal validatePriceAmount(Object raw) {
        if (raw == null) return null;
        BigDecimal decimal;
        if (raw instanceof BigDecimal bd) decimal = bd;
        else if (raw instanceof Number n && Double.isFinite(n.doubleValue())) decimal = new BigDecimal(raw.toString());
        else if (raw instanceof String s && !s.isBlank()) {
            try { decimal = new BigDecimal(s.trim()); }
            catch (NumberFormatException invalid) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST); }
        } else throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        if (decimal.signum() < 0 || decimal.compareTo(MAX_PRICE) > 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return decimal.setScale(4, RoundingMode.HALF_UP).stripTrailingZeros();
    }

    private static BigDecimal parseDecimalOrNull(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) return null;
        try { return new BigDecimal(node.asText()).setScale(4, RoundingMode.HALF_UP).stripTrailingZeros(); }
        catch (NumberFormatException ignored) { return null; }
    }

    private static String validateCurrency(Object raw) {
        if (!(raw instanceof String text) || text.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        String normalized = text.trim().toUpperCase(Locale.ROOT);
        if (!CURRENCIES.contains(normalized)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return normalized;
    }

    private JsonNode unwrapSuccessBody(ResponseEntity<?> response) {
        if (response == null || !response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
            throw new ResponseStatusException(response == null ? HttpStatus.SERVICE_UNAVAILABLE : response.getStatusCode());
        }
        if (response.getBody() instanceof ApiResult<?> api) {
            if (api.getCode() != 200) {
                throw new ResponseStatusException(api.getCode() >= 400 && api.getCode() < 500
                        ? HttpStatus.valueOf(api.getCode()) : HttpStatus.SERVICE_UNAVAILABLE);
            }
            return json.valueToTree(api.getData());
        }
        return json.valueToTree(response.getBody());
    }

    private Map<String, Object> canonicalize(Map<String, Object> payload, boolean skillDomain) {
        try { return json.readValue(json.writeValueAsBytes(payload), MAP); }
        catch (Exception invalid) { throw skillDomain ? skillChanged() : modelChanged(); }
    }

    private boolean confirmedSkillMetadata(ResponseEntity<?> response, long skillId, String expectedDisplayName) {
        JsonNode r = response != null && response.getStatusCode().is2xxSuccessful() && response.getBody() != null
                ? json.valueToTree(response.getBody()) : null;
        return r != null && r.path("id").canConvertToLong() && r.path("id").asLong() == skillId
                && expectedDisplayName.equals(r.path("displayName").asText());
    }

    private boolean confirmedSkillImportResult(ResponseEntity<?> response, Long expectedSkillId, String expectedName) {
        JsonNode r = response != null && response.getStatusCode().is2xxSuccessful() && response.getBody() != null
                ? json.valueToTree(response.getBody()) : null;
        return r != null && r.path("skill").path("id").canConvertToLong() && r.path("version").path("id").canConvertToLong()
                && (expectedSkillId == null || r.path("skill").path("id").asLong() == expectedSkillId)
                && (expectedName == null || expectedName.equals(r.path("skill").path("name").asText()));
    }

    private boolean confirmedModelPrice(ResponseEntity<?> response, String modelId, String expectedCurrency) {
        JsonNode r = response != null && response.getStatusCode().is2xxSuccessful() && response.getBody() != null
                ? json.valueToTree(response.getBody()) : null;
        return r != null && modelId.equals(r.path("modelInstanceId").asText()) && expectedCurrency.equalsIgnoreCase(r.path("currency").asText());
    }

    private boolean confirmedCreatedModel(ResponseEntity<?> response, String expectedName) {
        JsonNode r = response != null && response.getStatusCode().is2xxSuccessful() && response.getBody() != null
                ? json.valueToTree(response.getBody()) : null;
        return r != null && r.path("id").isTextual() && !r.path("id").asText().isBlank() && expectedName.equals(r.path("name").asText());
    }

    private static boolean validId(String value) { return value != null && MODEL_ID_PATTERN.matcher(value).matches(); }

    private static String textOrNull(JsonNode node) {
        return node == null || node.isNull() || !node.isTextual() || node.asText().isBlank() ? null : node.asText().trim();
    }

    static String sha256Hex(String content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static String skillMetadataSubject(long skillId) { return "SKILL:" + skillId + ":METADATA"; }
    private static String skillAuthorSubject(String publisher, String name) { return "SKILL:AUTHOR:" + publisher + ":" + name; }
    private static String skillEditSubject(long skillId, long versionId) { return "SKILL:" + skillId + ":EDIT:" + versionId; }
    private static String modelPriceSubject(String modelId) { return "MODEL_PRICE:" + modelId; }
    private static String modelConnectionSubject(String sourceModelId) { return "MODEL_CONNECTION:" + sourceModelId; }
    private static String modelTemplateSubject(String templateId) { return "MODEL_TEMPLATE:" + templateId; }

    private static ResponseStatusException skillChanged() { return new ResponseStatusException(HttpStatus.CONFLICT, "Skill state changed"); }
    private static ResponseStatusException modelChanged() { return new ResponseStatusException(HttpStatus.CONFLICT, "Model instance state changed"); }
    private static ResponseEntity<?> skillRefusal(RuntimeException failure) { return refusal(failure, SKILL_STATE_CHANGED); }
    private static ResponseEntity<?> modelRefusal(RuntimeException failure) { return refusal(failure, MODEL_STATE_CHANGED); }

    private static ResponseEntity<?> refusal(RuntimeException failure, String conflictCode) {
        int status = failure instanceof ResponseStatusException denied ? denied.getStatusCode().value()
                : failure instanceof FeignException remote && remote.status() > 0 ? remote.status()
                : failure instanceof IllegalArgumentException || failure instanceof ClassCastException
                        || failure instanceof NullPointerException ? 409 : 503;
        return status == 409 ? ResponseEntity.status(409).body(Map.of("code", conflictCode)) : ResponseEntity.status(status).build();
    }

    private ResponseEntity<?> unknownOutcome(ConnectionIdentity actor, String approvalId,
                                             Map<String, Object> fields, String message) {
        approvals.finish(actor, approvalId, "UNKNOWN", "PLATFORM_APPROVAL_EXECUTION_UNKNOWN");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UNKNOWN");
        body.put("approvalId", approvalId);
        body.putAll(fields);
        body.put("message", message);
        return ResponseEntity.accepted().body(body);
    }
}
