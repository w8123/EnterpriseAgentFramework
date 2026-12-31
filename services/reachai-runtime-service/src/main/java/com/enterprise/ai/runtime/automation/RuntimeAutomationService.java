package com.enterprise.ai.runtime.automation;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialCipher;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.enterprise.ai.runtime.automation.RuntimeAutomationViews.AutomationDetailView;
import static com.enterprise.ai.runtime.automation.RuntimeAutomationViews.AutomationSummaryView;
import static com.enterprise.ai.runtime.automation.RuntimeAutomationViews.AutomationVersionView;
import static com.enterprise.ai.runtime.automation.RuntimeAutomationViews.AttemptView;
import static com.enterprise.ai.runtime.automation.RuntimeAutomationViews.ExecutionPolicyCommand;
import static com.enterprise.ai.runtime.automation.RuntimeAutomationViews.OccurrenceView;
import static com.enterprise.ai.runtime.automation.RuntimeAutomationViews.ReadinessView;
import static com.enterprise.ai.runtime.automation.RuntimeAutomationViews.UpsertCommand;
import static com.enterprise.ai.runtime.automation.RuntimeAutomationViews.WebhookConfigCommand;
import static com.enterprise.ai.runtime.automation.RuntimeAutomationViews.WebhookConfigView;
import static com.enterprise.ai.runtime.automation.RuntimeAutomationViews.WebhookTriggerRequest;

@Service
@RequiredArgsConstructor
public class RuntimeAutomationService {

    private static final String AUTOMATION_KEY_PATTERN = "aut_[a-f0-9]{32}";

    private final RuntimeAutomationMapper automationMapper;
    private final RuntimeAutomationVersionMapper versionMapper;
    private final RuntimeAutomationOccurrenceMapper occurrenceMapper;
    private final RuntimeAutomationAttemptMapper attemptMapper;
    private final RuntimeAutomationEventMapper eventMapper;
    private final RuntimeAutomationEngineCommandMapper commandMapper;
    private final RuntimeAutomationScheduleCalculator scheduleCalculator;
    private final RuntimeAutomationTargetValidator targetValidator;
    private final RuntimeAutomationJsonSupport json;
    private final ObjectProvider<RuntimeAutomationEnginePort> engineProvider;

    @Autowired(required = false)
    private RuntimeAutomationRunAs runAs;
    @Autowired
    private RuntimeAutomationReportDelivery reports;
    private RuntimeWorkflowCredentialCipher credentialCipher;
    private Clock clock = Clock.systemUTC();

    @Value("${reachai.runtime.automation.enabled:false}")
    private boolean enabled;

    @Autowired(required = false)
    public void setCredentialCipher(RuntimeWorkflowCredentialCipher credentialCipher) {
        this.credentialCipher = credentialCipher;
    }

    void setClock(Clock clock) {
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public List<AutomationSummaryView> list(String tenantId,
                                            String projectCode,
                                            String status,
                                            String keyword,
                                            int limit,
                                            Actor actor) {
        Actor verifiedActor = requireActor(actor);
        if (StringUtils.hasText(tenantId) && !verifiedActor.tenantId().equals(tenantId.trim())) {
            throw new RuntimeAutomationException(
                    HttpStatus.FORBIDDEN, "AUTOMATION_TENANT_FORBIDDEN",
                    "Automation tenant scope does not match the attested platform identity");
        }
        var filter = new RuntimeAutomationMapper.Filter(verifiedActor.tenantId(), trim(projectCode),
                StringUtils.hasText(status) ? RuntimeAutomationTypes.upper(status) : null,
                trim(keyword), null, null, null, false);
        var automations = automationMapper.page(filter, Math.max(1, Math.min(500, limit)), 0);
        Map<Long, RuntimeAutomationVersionEntity> versions = versionsById(automations.stream()
                .map(RuntimeAutomationEntity::getCurrentVersionId).filter(Objects::nonNull).toList());
        return automations.stream().map(item -> summary(item, versions.get(item.getCurrentVersionId()))).toList();
    }

    public RuntimeAutomationViews.Page<AutomationSummaryView> page(String project, String status, String keyword,
            String targetType, String targetId, boolean attention, int page, int size, Actor actor) {
        var filter = new RuntimeAutomationMapper.Filter(requireActor(actor).tenantId(), trim(project),
                trim(status), trim(keyword), null, trim(targetType), trim(targetId), attention);
        int limit = Math.max(1, Math.min(100, size));
        int current = Math.max(1, page);
        var rows = automationMapper.page(filter, limit, (current - 1L) * limit);
        var versions = versionsById(rows.stream().map(RuntimeAutomationEntity::getCurrentVersionId)
                .filter(Objects::nonNull).toList());
        return new RuntimeAutomationViews.Page<>(rows.stream()
                .map(item -> summary(item, versions.get(item.getCurrentVersionId()))).toList(),
                automationMapper.countPage(filter), current, limit);
    }

    public Map<String, Object> scope(String key, Actor actor) {
        var row = required(key, requireActor(actor));
        return Map.of("projectCode", defaultText(row.getProjectCode(), ""), "revision", row.getRevision());
    }

    public RuntimeAutomationViews.Preview preview(String projectCode, Long projectId,
            RuntimeAutomationViews.TargetCommand target, RuntimeAutomationViews.ScheduleCommand schedule,
            Boolean requireEmployee, Actor actor) {
        var verified = requireActor(actor);
        var snapshot = targetValidator.validate(target, projectId, projectCode);
        var times = schedule == null ? List.<String>of()
                : scheduleCalculator.preview(scheduleCalculator.normalize(schedule), clock.instant());
        var decision = checkIdentity(verified, snapshot, !Boolean.FALSE.equals(requireEmployee)
                || Boolean.TRUE.equals(snapshot.metadata().get("fileOutput"))
                || Boolean.TRUE.equals(snapshot.metadata().get("employeeOnly")));
        return new RuntimeAutomationViews.Preview(times, readiness().enabled(), verified.userId(),
                decision == null ? "UNKNOWN" : decision.reason(), snapshot.metadata());
    }

    private RuntimeAutomationRunAs.Decision checkIdentity(Actor actor, RuntimeAutomationTargetValidator.TargetSnapshot target, boolean employee) {
        var plan = new RuntimeAutomationEntity();
        plan.setTenantId(actor.tenantId());
        plan.setProjectId(target.projectId());
        plan.setProjectCode(target.projectCode());
        var version = new RuntimeAutomationVersionEntity();
        version.setRunAsUserId(actor.userId());
        version.setCreatedBy(actor.userId());
        version.setPrincipalId("automation:preview");
        version.setTargetType(target.type());
        version.setRequireEmployee(employee);
        return runAs == null ? null : runAs.resolve(plan, version);
    }

    @Transactional(readOnly = true)
    public AutomationDetailView get(String automationKey, Actor actor) {
        return getWithIssuedSecret(automationKey, actor, null);
    }

    private AutomationDetailView getWithIssuedSecret(String automationKey, Actor actor, String issuedWebhookSecret) {
        Actor verifiedActor = requireActor(actor);
        RuntimeAutomationEntity automation = required(automationKey, verifiedActor);
        List<RuntimeAutomationVersionEntity> versions = versionMapper.selectList(
                Wrappers.<RuntimeAutomationVersionEntity>lambdaQuery()
                        .eq(RuntimeAutomationVersionEntity::getAutomationId, automation.getId())
                        .orderByDesc(RuntimeAutomationVersionEntity::getVersionNo));
        RuntimeAutomationVersionEntity current = versions.stream()
                .filter(item -> Objects.equals(item.getId(), automation.getCurrentVersionId()))
                .findFirst().orElse(null);
        var projected = automationMapper.page(new RuntimeAutomationMapper.Filter(verifiedActor.tenantId(),
                null, null, null, automationKey, null, null, false), 1, 0);
        // Never return a newer edit token alongside an older version's form values.
        var view = projected.isEmpty() ? automation : projected.get(0);
        if (!Objects.equals(view.getRevision(), automation.getRevision())
                || !Objects.equals(view.getCurrentVersionId(), automation.getCurrentVersionId())
                || !Objects.equals(view.getDraftVersionId(), automation.getDraftVersionId())) {
            throw revisionConflict();
        }
        return new AutomationDetailView(
                summary(view, current),
                current == null ? null : versionView(automation, current),
                versions.stream().map(v -> versionView(automation, v)).toList(),
                occurrences(automationKey, null, 20, verifiedActor),
                issuedWebhookSecret, automation.getDraftName(), automation.getDraftDescription(),
                versions.stream().filter(v -> v.getId().equals(automation.getDraftVersionId()))
                        .map(v -> versionView(automation, v)).findFirst().orElse(null));
    }

    @Transactional
    public AutomationDetailView create(UpsertCommand command, Actor actor) {
        Actor verifiedActor = requireActor(actor);
        NormalizedDefinition definition = normalize(command, null, null, verifiedActor);
        LocalDateTime now = now();
        RuntimeAutomationEntity automation = new RuntimeAutomationEntity();
        automation.setAutomationKey("aut_" + UUID.randomUUID().toString().replace("-", ""));
        automation.setTenantId(definition.tenantId());
        automation.setProjectId(definition.target().projectId());
        automation.setProjectCode(definition.target().projectCode());
        automation.setName(definition.name());
        automation.setDescription(definition.description());
        automation.setStatus(definition.activate() ? "ACTIVE" : "DRAFT");
        automation.setRevision(1L);
        automation.setCreatedBy(verifiedActor.userId());
        automation.setUpdatedBy(verifiedActor.userId());
        automation.setCreatedAt(now);
        automation.setUpdatedAt(now);
        automationMapper.insert(automation);

        RuntimeAutomationVersionEntity version = newVersion(automation, 1, definition, verifiedActor, now);
        versionMapper.insert(version);
        automation.setCurrentVersionId(version.getId());
        automation.setNextFireAt(definition.activate()
                ? RuntimeAutomationScheduleCalculator.utc(scheduleCalculator.next(version, clock.instant())) : null);
        automationMapper.updateById(automation);
        boolean scheduleEngineActive = definition.activate() && !"WEBHOOK".equals(version.getTriggerType());
        command(automation, version, scheduleEngineActive ? "UPSERT" : "CANCEL");
        event(automation.getId(), null, "AUTOMATION_CREATED", verifiedActor,
                Map.of("status", automation.getStatus(), "versionId", version.getId()));
        return getWithIssuedSecret(automation.getAutomationKey(), verifiedActor,
                definition.webhook() == null ? null : definition.webhook().issuedSecret());
    }

    @Transactional
    public AutomationDetailView update(String automationKey, UpsertCommand command, Actor actor) {
        Actor verifiedActor = requireActor(actor);
        RuntimeAutomationEntity current = locked(automationKey, verifiedActor);
        requireExpectedRevision(command == null ? null : command.expectedRevision(), current);
        if (!RuntimeAutomationTypes.MUTABLE_STATES.contains(current.getStatus())) {
            throw RuntimeAutomationException.conflict(
                    "AUTOMATION_NOT_MUTABLE", "Automation cannot be edited in state " + current.getStatus());
        }
        RuntimeAutomationVersionEntity previousVersion = current.getCurrentVersionId() == null
                ? null : versionMapper.selectById(current.getCurrentVersionId());
        if (!Objects.equals(current.getDraftVersionId(), command.draftVersionId())) throw revisionConflict();
        if (Boolean.TRUE.equals(command.activate()) && previousVersion != null
                && !Objects.equals(RuntimeAutomationRunAs.authorizedBy(previousVersion), verifiedActor.userId())
                && !Boolean.TRUE.equals(command.reauthorize())) {
            throw RuntimeAutomationException.conflict("AUTOMATION_REAUTHORIZE_REQUIRED",
                    "当前版本由其他人授权，请明确确认以本人身份重新授权");
        }
        NormalizedDefinition definition = normalize(command, current, previousVersion, verifiedActor);
        Integer latestVersion = Optional.ofNullable(versionMapper.selectOne(
                        Wrappers.<RuntimeAutomationVersionEntity>lambdaQuery()
                                .eq(RuntimeAutomationVersionEntity::getAutomationId, current.getId())
                                .orderByDesc(RuntimeAutomationVersionEntity::getVersionNo).last("LIMIT 1")))
                .map(RuntimeAutomationVersionEntity::getVersionNo).orElse(0);
        RuntimeAutomationVersionEntity version = newVersion(
                current, latestVersion + 1, definition, verifiedActor, now());
        versionMapper.insert(version);
        if (!definition.activate() && !"DRAFT".equals(current.getStatus())) {
            if (automationMapper.saveDraft(current.getId(), current.getRevision(), version.getId(),
                    definition.name(), definition.description(), verifiedActor.userId()) != 1) throw revisionConflict();
            event(current.getId(), null, "AUTOMATION_DRAFT_SAVED", verifiedActor, Map.of("versionId", version.getId()));
            return get(automationKey, verifiedActor);
        }
        String nextStatus = definition.activate() ? "ACTIVE" : "DRAFT";
        LocalDateTime nextFireAt = "ACTIVE".equals(nextStatus)
                ? RuntimeAutomationScheduleCalculator.utc(scheduleCalculator.next(version, clock.instant())) : null;
        if (automationMapper.updateVersion(
                current.getId(), current.getRevision(), definition.name(), definition.description(),
                definition.target().projectId(), definition.target().projectCode(), version.getId(),
                nextStatus, nextFireAt, verifiedActor.userId()) != 1) {
            throw revisionConflict();
        }
        if (current.getDraftVersionId() != null
                && automationMapper.clearDraft(current.getId(), current.getDraftVersionId()) != 1) throw revisionConflict();
        RuntimeAutomationEntity updated = automationMapper.selectById(current.getId());
        boolean scheduleEngineActive = "ACTIVE".equals(nextStatus) && !"WEBHOOK".equals(version.getTriggerType());
        command(updated, version, scheduleEngineActive ? "UPSERT" : "CANCEL");
        if (!"ACTIVE".equals(nextStatus)) occurrenceMapper.cancelPendingForAutomation(current.getId());
        event(current.getId(), null, "AUTOMATION_VERSION_CREATED", verifiedActor,
                Map.of("versionId", version.getId(), "status", nextStatus));
        return getWithIssuedSecret(automationKey, verifiedActor,
                definition.webhook() == null ? null : definition.webhook().issuedSecret());
    }

    @Transactional
    public AutomationDetailView rotateWebhookSecret(String automationKey, Long expectedRevision, Actor actor) {
        Actor verifiedActor = requireActor(actor);
        RuntimeAutomationEntity current = locked(automationKey, verifiedActor);
        requireExpectedRevision(expectedRevision, current);
        if (!RuntimeAutomationTypes.MUTABLE_STATES.contains(current.getStatus())) {
            throw RuntimeAutomationException.conflict(
                    "AUTOMATION_NOT_MUTABLE", "Automation cannot rotate webhook secret in state " + current.getStatus());
        }
        RuntimeAutomationVersionEntity previous = requiredCurrentVersion(current);
        if (!"WEBHOOK".equals(previous.getTriggerType())) {
            throw RuntimeAutomationException.badRequest(
                    "AUTOMATION_NOT_WEBHOOK", "Only WEBHOOK automations have a webhook secret");
        }
        String authMode = RuntimeAutomationWebhookSupport.storedAuthMode(previous);
        Map<String, String> mapping = RuntimeAutomationWebhookSupport.readPayloadMapping(
                previous.getWebhookPayloadMappingJson(), json.mapper());
        String newSecret = RuntimeAutomationWebhookSupport.generateSecret();
        String newCiphertext = encryptWebhookSecret(newSecret, authMode);
        Integer latestVersion = Optional.ofNullable(versionMapper.selectOne(
                        Wrappers.<RuntimeAutomationVersionEntity>lambdaQuery()
                                .eq(RuntimeAutomationVersionEntity::getAutomationId, current.getId())
                                .orderByDesc(RuntimeAutomationVersionEntity::getVersionNo).last("LIMIT 1")))
                .map(RuntimeAutomationVersionEntity::getVersionNo).orElse(0);

        RuntimeAutomationVersionEntity rotated = new RuntimeAutomationVersionEntity();
        rotated.setAutomationId(current.getId());
        rotated.setVersionNo(latestVersion + 1);
        rotated.setTargetType(previous.getTargetType());
        rotated.setTargetId(previous.getTargetId());
        rotated.setTargetVersionId(previous.getTargetVersionId());
        rotated.setTargetSnapshotJson(previous.getTargetSnapshotJson());
        rotated.setTriggerType("WEBHOOK");
        rotated.setTimeZone(previous.getTimeZone());
        rotated.setWebhookAuthMode(authMode);
        rotated.setWebhookSecretHash(RuntimeAutomationWebhookSupport.sha256Hex(newSecret));
        rotated.setWebhookSecretCiphertext(newCiphertext);
        rotated.setWebhookSecretHint(RuntimeAutomationWebhookSupport.secretHint(newSecret));
        rotated.setWebhookPayloadMappingJson(mapping.isEmpty() ? null : json.write(mapping));
        rotated.setMisfirePolicy(previous.getMisfirePolicy());
        rotated.setMisfireGraceSeconds(previous.getMisfireGraceSeconds());
        rotated.setMaxCatchUp(previous.getMaxCatchUp());
        rotated.setConcurrencyPolicy(previous.getConcurrencyPolicy());
        rotated.setMaxConcurrentRuns(previous.getMaxConcurrentRuns());
        rotated.setTimeoutSeconds(previous.getTimeoutSeconds());
        rotated.setMaxAttempts(previous.getMaxAttempts());
        rotated.setInitialBackoffSeconds(previous.getInitialBackoffSeconds());
        rotated.setMaxBackoffSeconds(previous.getMaxBackoffSeconds());
        rotated.setInputJson(previous.getInputJson());
        rotated.setRunAsUserId(RuntimeAutomationRunAs.authorizedBy(previous));
        rotated.setRequireEmployee(previous.getRequireEmployee());
        rotated.setPrincipalType(previous.getPrincipalType());
        rotated.setPrincipalId(previous.getPrincipalId());
        rotated.setPrincipalSnapshotJson(previous.getPrincipalSnapshotJson());
        rotated.setInteractionPolicy(previous.getInteractionPolicy());
        rotated.setFingerprintSha256(json.fingerprint(Map.of(
                "previousFingerprint", defaultText(previous.getFingerprintSha256(), ""),
                "rotatedVersion", latestVersion + 1,
                "secretHint", rotated.getWebhookSecretHint())));
        rotated.setCreatedBy(verifiedActor.userId());
        rotated.setCreatedAt(now());
        versionMapper.insert(rotated);

        if (automationMapper.updateVersion(
                current.getId(), current.getRevision(), current.getName(), current.getDescription(),
                current.getProjectId(), current.getProjectCode(), rotated.getId(),
                current.getStatus(), null, verifiedActor.userId()) != 1) {
            throw revisionConflict();
        }
        command(current, rotated, "CANCEL");
        event(current.getId(), null, "AUTOMATION_WEBHOOK_SECRET_ROTATED", verifiedActor,
                Map.of("versionId", rotated.getId(), "secretHint", rotated.getWebhookSecretHint()));
        return getWithIssuedSecret(automationKey, verifiedActor, newSecret);
    }

    @Transactional
    public OccurrenceView triggerWebhook(String automationKey, WebhookTriggerRequest request) {
        if (!StringUtils.hasText(automationKey) || !automationKey.trim().matches(AUTOMATION_KEY_PATTERN)) {
            throw RuntimeAutomationException.badRequest("AUTOMATION_KEY_INVALID", "invalid Automation key");
        }
        String key = automationKey.trim();
        RuntimeAutomationEntity automation = automationMapper.selectOne(
                Wrappers.<RuntimeAutomationEntity>lambdaQuery()
                        .eq(RuntimeAutomationEntity::getAutomationKey, key)
                        .last("LIMIT 1 FOR UPDATE"));
        RuntimeAutomationVersionEntity version = (automation == null || automation.getCurrentVersionId() == null)
                ? null : versionMapper.selectById(automation.getCurrentVersionId());
        if (automation == null || version == null || !"WEBHOOK".equals(version.getTriggerType())) {
            throw new RuntimeAutomationException(
                    HttpStatus.UNAUTHORIZED, "AUTOMATION_WEBHOOK_UNAUTHORIZED", "Invalid webhook endpoint or secret");
        }
        WebhookTriggerRequest safeReq = request == null
                ? new WebhookTriggerRequest("", Map.of(), null) : request;
        RuntimeAutomationWebhookSupport.verifyAuthentication(
                version, safeReq.rawBody(), safeReq.deliveryId(), safeReq.headers(), credentialCipher, clock);
        if (!"ACTIVE".equals(automation.getStatus())) {
            throw RuntimeAutomationException.conflict(
                    "AUTOMATION_NOT_ACTIVE",
                    "Webhook automation is not active (current status: " + automation.getStatus() + ")");
        }
        requireEngine();
        validateStoredExecution(automation, version);

        String deliveryId = RuntimeAutomationWebhookSupport.normalizeDeliveryId(safeReq.deliveryId());
        if (deliveryId == null) throw RuntimeAutomationException.badRequest("AUTOMATION_WEBHOOK_DELIVERY_ID_REQUIRED",
                "每个事件必须提供唯一 X-Delivery-Id，重发请保持原标识和正文");
        String occurrenceKey = "webhook:" + automation.getId() + ":" + deliveryId;
        var existing = webhookReceipt(automation, occurrenceKey, safeReq.rawBody());
        if (existing != null) return existing;

        Map<String, Object> baseInput = json.readMap(version.getInputJson());
        Map<String, String> mapping = RuntimeAutomationWebhookSupport.readPayloadMapping(
                version.getWebhookPayloadMappingJson(), json.mapper());
        Map<String, Object> mappedInput = RuntimeAutomationWebhookSupport.buildMappedInput(
                baseInput, safeReq.rawBody(), "HMAC_SHA256".equals(version.getWebhookAuthMode()) ? Map.of() : safeReq.headers(),
                mapping, deliveryId, clock.instant(), json.mapper());

        validateRequiredInputs(json.readMap(version.getTargetSnapshotJson()), mappedInput, Map.of());
        RuntimeAutomationOccurrenceEntity occurrence;
        try {
            occurrence = insertOccurrence(
                    automation, version, "WEBHOOK", occurrenceKey, json.write(mappedInput));
        } catch (DuplicateKeyException duplicate) {
            var winner = webhookReceipt(automation, occurrenceKey, safeReq.rawBody());
            if (winner != null) return winner;
            throw duplicate;
        }
        automationMapper.updateFireTimes(automation.getId(), null, now());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("occurrenceKey", occurrenceKey);
        detail.put("deliveryId", deliveryId);
        eventWithActorType(automation.getId(), occurrence.getId(), "AUTOMATION_WEBHOOK_TRIGGERED",
                "WEBHOOK", "webhook:" + key, detail);
        return occurrenceView(automation, occurrence, List.of());
    }

    private OccurrenceView webhookReceipt(RuntimeAutomationEntity automation, String key, String rawBody) {
        var row = occurrenceMapper.selectOne(Wrappers.<RuntimeAutomationOccurrenceEntity>lambdaQuery()
                .eq(RuntimeAutomationOccurrenceEntity::getAutomationId, automation.getId())
                .eq(RuntimeAutomationOccurrenceEntity::getOccurrenceKey, key)
                .last("LIMIT 1 FOR UPDATE"));
        if (row == null) return null;
        Object meta = json.readMap(row.getInputSnapshotJson()).get("_webhook");
        if (!key.equals(row.getOccurrenceKey()) || !(meta instanceof Map<?, ?> event)
                || !RuntimeAutomationWebhookSupport.sha256Hex(rawBody).equals(event.get("bodyDigest"))) {
            throw RuntimeAutomationException.conflict("AUTOMATION_WEBHOOK_DELIVERY_CONFLICT",
                    "此投递标识已用于其他事件，不能覆盖原事件");
        }
        return occurrenceView(automation, row, attempts(row.getId()));
    }

    @Transactional
    public AutomationDetailView pause(String automationKey, Long expectedRevision, Actor actor) {
        return transition(automationKey, expectedRevision, "PAUSED", actor);
    }

    @Transactional
    public AutomationDetailView resume(String automationKey, Long expectedRevision, Actor actor) {
        return transition(automationKey, expectedRevision, "ACTIVE", actor);
    }

    @Transactional
    public AutomationDetailView archive(String automationKey, Long expectedRevision, Actor actor) {
        return transition(automationKey, expectedRevision, "ARCHIVED", actor);
    }

    @Transactional
    public OccurrenceView runNow(String automationKey, RuntimeAutomationViews.RunCommand command, Actor actor) {
        var verifiedActor = requireActor(actor);
        var automation = locked(automationKey, verifiedActor);
        requireEngine();
        requireExpectedRevision(command.expectedRevision(), automation);
        if (!"ACTIVE".equals(automation.getStatus()) && !"COMPLETED".equals(automation.getStatus())) {
            throw RuntimeAutomationException.conflict("AUTOMATION_NOT_ACTIVE", "请先启用计划");
        }
        String requestId = requireText(command.requestId(), "requestId", 64);
        if (!requestId.matches("[A-Za-z0-9_-]{8,64}")) {
            throw RuntimeAutomationException.badRequest("AUTOMATION_REQUEST_INVALID", "无效的操作标识");
        }
        String key = "manual:" + automation.getId() + ":" + requestId;
        var existing = occurrenceMapper.selectOne(Wrappers.<RuntimeAutomationOccurrenceEntity>lambdaQuery()
                .eq(RuntimeAutomationOccurrenceEntity::getOccurrenceKey, key));
        if (existing != null) return occurrenceView(automation, existing, attempts(existing.getId()));
        RuntimeAutomationVersionEntity version = requiredCurrentVersion(automation);
        validateStoredExecution(automation, version);
        if ("WEBHOOK".equals(version.getTriggerType())) throw RuntimeAutomationException.conflict(
                "AUTOMATION_EVENT_REQUIRED", "Webhook 计划需要真实事件输入");
        RuntimeAutomationOccurrenceEntity occurrence = insertOccurrence(
                automation, version, "MANUAL", key, version.getInputJson());
        event(automation.getId(), occurrence.getId(), "AUTOMATION_RUN_REQUESTED", verifiedActor, Map.of());
        return occurrenceView(automation, occurrence, List.of());
    }

    public OccurrenceView retryDelivery(String key, Long occurrenceId, String deliveryId, Actor actor) {
        var verified = requireActor(actor);
        requireEngine();
        var plan = required(key, verified);
        String receipt = requireText(deliveryId, "deliveryId", 64);
        var row = occurrenceMapper.selectById(occurrenceId);
        if (row == null || !plan.getId().equals(row.getAutomationId()) || !receipt.matches("[a-f0-9]{64}")) {
            throw RuntimeAutomationException.badRequest("AUTOMATION_DELIVERY_INVALID", "交付标识无效");
        }
        event(plan.getId(), occurrenceId, "AUTOMATION_DELIVERY_RETRY_REQUESTED", verified, Map.of("deliveryId", receipt));
        reports.retry(plan, occurrenceId, receipt);
        return occurrenceView(plan, occurrenceMapper.selectById(occurrenceId), attempts(occurrenceId));
    }

    @Transactional
    public OccurrenceView retry(String automationKey, Long occurrenceId, Actor actor) {
        Actor verifiedActor = requireActor(actor);
        requireEngine();
        RuntimeAutomationEntity automation = locked(automationKey, verifiedActor);
        RuntimeAutomationOccurrenceEntity original = occurrenceMapper.selectById(occurrenceId);
        if (original == null || !automation.getId().equals(original.getAutomationId())) {
            throw new RuntimeAutomationException(
                    HttpStatus.NOT_FOUND, "AUTOMATION_OCCURRENCE_NOT_FOUND", "Automation occurrence not found");
        }
        if (!RuntimeAutomationReplayPolicy.candidate(automation, original)) throw RuntimeAutomationException.conflict(
                "AUTOMATION_RETRY_UNSAFE", "仅可重试已确认未调用目标的失败实例，请核对状态和交付记录");
        RuntimeAutomationVersionEntity version = versionMapper.selectById(original.getAutomationVersionId());
        if (version == null || !automation.getId().equals(version.getAutomationId())
                || !StringUtils.hasText(original.getInputSnapshotJson())) {
            throw RuntimeAutomationException.conflict("AUTOMATION_SNAPSHOT_MISSING", "无法恢复原始输入或版本");
        }
        var current = requiredCurrentVersion(automation);
        if (!RuntimeAutomationReplayPolicy.sameAuthorization(current, version)) {
            throw RuntimeAutomationException.conflict("AUTOMATION_RETRY_AUTHORIZATION_CHANGED",
                    "执行授权已变更，无法按旧身份重试");
        }
        validateStoredExecution(automation, version);
        Map<String, Object> snapshot = json.readMap(original.getInputSnapshotJson());
        if (snapshot == null || ("WEBHOOK".equals(version.getTriggerType())
                && !(snapshot.get("_webhook") instanceof Map<?, ?>))) {
            throw RuntimeAutomationException.conflict("AUTOMATION_SNAPSHOT_MISSING", "原事件不可恢复");
        }
        if (occurrenceMapper.update(null, Wrappers.<RuntimeAutomationOccurrenceEntity>lambdaUpdate()
                .eq(RuntimeAutomationOccurrenceEntity::getId, occurrenceId)
                .eq(RuntimeAutomationOccurrenceEntity::getReplaySafe, true)
                .set(RuntimeAutomationOccurrenceEntity::getReplaySafe, false)) != 1) throw revisionConflict();
        RuntimeAutomationOccurrenceEntity retry = insertOccurrence(automation, version, "RETRY",
                "retry:" + original.getId(), original.getInputSnapshotJson(), original.getScheduledAt());
        event(automation.getId(), retry.getId(), "AUTOMATION_RETRY_REQUESTED", verifiedActor,
                Map.of("originalOccurrenceId", original.getId()));
        return occurrenceView(automation, retry, List.of());
    }

    @Transactional
    public OccurrenceView cancelOccurrence(String automationKey,
                                           Long occurrenceId,
                                           String reason,
                                           Actor actor) {
        Actor verifiedActor = requireActor(actor);
        RuntimeAutomationEntity automation = required(automationKey, verifiedActor);
        RuntimeAutomationOccurrenceEntity occurrence = occurrenceMapper.selectById(occurrenceId);
        if (occurrence == null || !automation.getId().equals(occurrence.getAutomationId())) {
            throw new RuntimeAutomationException(
                    HttpStatus.NOT_FOUND, "AUTOMATION_OCCURRENCE_NOT_FOUND", "Automation occurrence not found");
        }
        if (occurrenceMapper.cancelPending(occurrenceId,
                json.limit(defaultText(reason, "Cancelled by operator"), 1000)) != 1) {
            throw RuntimeAutomationException.conflict(
                    "AUTOMATION_OCCURRENCE_NOT_CANCELLABLE", "Only pending occurrences can be cancelled");
        }
        event(automation.getId(), occurrenceId, "AUTOMATION_OCCURRENCE_CANCELLED", verifiedActor, Map.of());
        return occurrenceView(automation, occurrenceMapper.selectById(occurrenceId), attempts(occurrenceId));
    }

    public List<OccurrenceView> occurrences(String automationKey,
                                            String status,
                                            int limit,
                                            Actor actor) {
        Actor verifiedActor = requireActor(actor);
        return historyPage(automationKey, status, 1, limit, verifiedActor).items();
    }

    public record WorkItem(String automationKey, String projectCode, String name, String occurrenceId,
                           String status, long updatedAt, List<String> receipts) {}

    public List<WorkItem> personalWork(Actor actor) {
        Actor subject = requireActor(actor);
        return occurrenceMapper.personalWork(subject.tenantId(), subject.userId(), now().minusDays(30))
                .stream().map(row -> new WorkItem(row.automationKey(), row.projectCode(), row.name(),
                        row.occurrenceId().toString(), row.status(),
                        row.updatedAt().toInstant(java.time.ZoneOffset.UTC).toEpochMilli(),
                        RuntimeAutomationReportDelivery.personalReceipts(row.snapshot(), subject.userId(), json)))
                .toList();
    }

    public RuntimeAutomationViews.Page<OccurrenceView> historyPage(String automationKey, String status, int page,
                                                                  int size, Actor actor) {
        return historyPage(automationKey, status, page, size, actor, null);
    }

    public RuntimeAutomationViews.Page<OccurrenceView> historyPage(String automationKey, String status, int page,
                                                                  int size, Actor actor, Long occurrenceId) {
        RuntimeAutomationEntity automation = required(automationKey, requireActor(actor));
        int limit = Math.min(500, Math.max(1, size));
        int current = Math.max(1, page);
        var filter = Wrappers.<RuntimeAutomationOccurrenceEntity>lambdaQuery()
                .eq(RuntimeAutomationOccurrenceEntity::getAutomationId, automation.getId())
                .eq(occurrenceId != null, RuntimeAutomationOccurrenceEntity::getId, occurrenceId)
                .eq(StringUtils.hasText(status), RuntimeAutomationOccurrenceEntity::getStatus, RuntimeAutomationTypes.upper(status));
        long total = occurrenceMapper.selectCount(filter);
        List<RuntimeAutomationOccurrenceEntity> values = occurrenceMapper.selectList(filter
                .orderByDesc(RuntimeAutomationOccurrenceEntity::getId)
                .last("LIMIT " + limit + " OFFSET " + ((current - 1L) * limit)));
        Map<Long, List<RuntimeAutomationAttemptEntity>> attempts = attemptsByOccurrence(
                values.stream().map(RuntimeAutomationOccurrenceEntity::getId).toList());
        var replayVersions = values.stream().filter(item -> RuntimeAutomationReplayPolicy.candidate(automation, item))
                .map(RuntimeAutomationOccurrenceEntity::getAutomationVersionId).collect(Collectors.toSet());
        if (!replayVersions.isEmpty()) replayVersions.add(automation.getCurrentVersionId());
        var versions = versionsById(replayVersions);
        return new RuntimeAutomationViews.Page<>(values.stream().map(item -> occurrenceView(
                automation, item, attempts.getOrDefault(item.getId(), List.of()), versions)).toList(), total, current, limit);
    }

    private void requireEngine() {
        if (!readiness().enabled()) throw RuntimeAutomationException.conflict(
                "AUTOMATION_ENGINE_DISABLED", "调度服务未开启，只能保存草稿");
    }

    public ReadinessView readiness() {
        RuntimeAutomationEnginePort engine = engineProvider.getIfAvailable();
        return new ReadinessView(
                enabled && engine != null,
                engine == null ? "db-scheduler" : engine.engineName(),
                com.github.kagkarlsson.scheduler.Scheduler.class.getPackage().getImplementationVersion(),
                "db-scheduler materializes idempotent occurrences only",
                "Runtime leased worker executes exact published targets",
                "UTC in runtime_scheduler_task and Automation timestamps",
                enabled ? "Automation engine is enabled" : "Set REACHAI_AUTOMATION_ENABLED=true after applying SQL");
    }

    private AutomationDetailView transition(String automationKey,
                                            Long expectedRevision,
                                            String nextStatus,
                                            Actor actor) {
        Actor verifiedActor = requireActor(actor);
        RuntimeAutomationEntity current = locked(automationKey, verifiedActor);
        if ("ARCHIVED".equals(current.getStatus())) {
            throw RuntimeAutomationException.conflict(
                    "AUTOMATION_ARCHIVED", "Archived Automation is immutable");
        }
        requireExpectedRevision(expectedRevision, current);
        if ("ACTIVE".equals(nextStatus)) {
            requireEngine();
            if (!"PAUSED".equals(current.getStatus())) throw RuntimeAutomationException.conflict(
                    "AUTOMATION_RESUME_INVALID", "只能恢复已暂停的计划，草稿请通过编辑启用");
        } else if ("PAUSED".equals(nextStatus) && !"ACTIVE".equals(current.getStatus())) {
            throw RuntimeAutomationException.conflict("AUTOMATION_PAUSE_INVALID", "只能暂停已启用的计划");
        }
        RuntimeAutomationVersionEntity version = requiredCurrentVersion(current);
        if ("ACTIVE".equals(nextStatus)) validateStoredExecution(current, version);
        LocalDateTime nextFire = "ACTIVE".equals(nextStatus)
                ? RuntimeAutomationScheduleCalculator.utc(scheduleCalculator.next(version, clock.instant())) : null;
        if ("ACTIVE".equals(nextStatus) && !"WEBHOOK".equals(version.getTriggerType()) && nextFire == null) {
            throw RuntimeAutomationException.conflict(
                    "AUTOMATION_SCHEDULE_EXHAUSTED",
                    "The pinned schedule has no future fire time; create a new version instead");
        }
        if (automationMapper.transition(current.getId(), current.getRevision(), nextStatus,
                nextFire, verifiedActor.userId()) != 1) {
            throw revisionConflict();
        }
        RuntimeAutomationEntity updated = automationMapper.selectById(current.getId());
        boolean scheduleEngineActive = "ACTIVE".equals(nextStatus) && !"WEBHOOK".equals(version.getTriggerType());
        command(updated, version, scheduleEngineActive ? "UPSERT" : "CANCEL");
        if (!"ACTIVE".equals(nextStatus)) occurrenceMapper.cancelPendingForAutomation(current.getId());
        event(current.getId(), null, "AUTOMATION_" + nextStatus, verifiedActor, Map.of());
        return get(automationKey, verifiedActor);
    }

    private NormalizedDefinition normalize(UpsertCommand command,
                                           RuntimeAutomationEntity existing,
                                           RuntimeAutomationVersionEntity previousVersion,
                                           Actor actor) {
        if (command == null) {
            throw RuntimeAutomationException.badRequest(
                    "AUTOMATION_COMMAND_REQUIRED", "Automation definition is required");
        }
        String name = requireText(command.name(), "name", 128);
        String tenant = defaultText(command.tenantId(), existing == null ? actor.tenantId() : existing.getTenantId());
        if (!tenant.equals(actor.tenantId())) {
            throw RuntimeAutomationException.badRequest(
                    "AUTOMATION_TENANT_MISMATCH", "Automation tenant must match the attested actor tenant");
        }
        RuntimeAutomationTargetValidator.TargetSnapshot target = targetValidator.validate(
                command.target(),
                command.projectId() == null && existing != null ? existing.getProjectId() : command.projectId(),
                !StringUtils.hasText(command.projectCode()) && existing != null
                        ? existing.getProjectCode() : command.projectCode());
        RuntimeAutomationScheduleCalculator.NormalizedSchedule schedule = scheduleCalculator.normalize(command.schedule());
        NormalizedExecutionPolicy policy = normalizePolicy(command.executionPolicy());
        Map<String, Object> input = json.normalizeInput(command.input());
        if (existing != null && (!Objects.equals(existing.getProjectCode(), target.projectCode())
                || !Objects.equals(existing.getProjectId(), target.projectId()))) {
            throw RuntimeAutomationException.conflict("AUTOMATION_PROJECT_CHANGED", "已有计划不能切换所属项目");
        }
        boolean activate = Boolean.TRUE.equals(command.activate());
        if (activate) {
            requireEngine();
            if (!"WEBHOOK".equals(schedule.type()) && scheduleCalculator.preview(schedule, clock.instant()).isEmpty()) {
                throw RuntimeAutomationException.badRequest("AUTOMATION_SCHEDULE_EXHAUSTED", "计划没有未来的触发时间");
            }
        }
        NormalizedWebhook webhook = "WEBHOOK".equals(schedule.type())
                ? normalizeWebhook(command.webhook(), previousVersion)
                : null;
        boolean requireEmployee = command.executionPolicy().requireEmployee();
        RuntimeAutomationRunAs.Decision delegation = null;
        if (activate) {
            RuntimeAutomationTargetValidator.requireUnattended(target.metadata(), requireEmployee);
            delegation = checkIdentity(actor, target, requireEmployee);
            requireIdentity(delegation, requireEmployee);
            validateRequiredInputs(target.metadata(), input, webhook == null ? Map.of() : webhook.payloadMapping());
        }
        return new NormalizedDefinition(
                name,
                json.limit(trim(command.description()), 1000),
                tenant,
                target,
                schedule,
                policy,
                input,
                activate, webhook, requireEmployee, delegation);
    }

    private static void validateRequiredInputs(Map<String, Object> target, Map<String, Object> input,
                                               Map<String, String> mapping) {
        if (!(target.get("requiredFields") instanceof List<?> required)) return;
        for (Object field : required) {
            if (mapping.containsKey(field)) continue;
            Object value = input.get(field);
            if (value == null && input.get("params") instanceof Map<?, ?> params) value = params.get(field);
            if (value == null || value instanceof String text && text.isBlank()) {
                throw RuntimeAutomationException.badRequest("AUTOMATION_INPUT_REQUIRED", "缺少必填参数 " + field);
            }
        }
    }

    private NormalizedWebhook normalizeWebhook(WebhookConfigCommand command,
                                               RuntimeAutomationVersionEntity previousVersion) {
        String authMode = RuntimeAutomationWebhookSupport.normalizeAuthMode(
                command == null ? null : command.authMode());
        Map<String, String> mapping = RuntimeAutomationWebhookSupport.normalizePayloadMapping(
                command == null ? null : command.payloadMapping());
        if ("HMAC_SHA256".equals(authMode) && mapping.values().stream().anyMatch(path -> path.startsWith("headers."))) {
            throw RuntimeAutomationException.badRequest("AUTOMATION_WEBHOOK_MAPPING_INVALID", "HMAC 签名仅支持映射已签名正文");
        }
        boolean rotateRequested = command != null && Boolean.TRUE.equals(command.rotateSecret());
        boolean canReusePrevious = !rotateRequested
                && previousVersion != null
                && "WEBHOOK".equals(previousVersion.getTriggerType())
                && StringUtils.hasText(previousVersion.getWebhookSecretHash())
                && (!"HMAC_SHA256".equals(authMode) || StringUtils.hasText(previousVersion.getWebhookSecretCiphertext()));
        if (canReusePrevious) {
            return new NormalizedWebhook(
                    authMode,
                    previousVersion.getWebhookSecretHash(),
                    previousVersion.getWebhookSecretCiphertext(),
                    previousVersion.getWebhookSecretHint(),
                    mapping,
                    null);
        }
        String rawSecret = RuntimeAutomationWebhookSupport.generateSecret();
        String ciphertext = encryptWebhookSecret(rawSecret, authMode);
        return new NormalizedWebhook(
                authMode,
                RuntimeAutomationWebhookSupport.sha256Hex(rawSecret),
                ciphertext,
                RuntimeAutomationWebhookSupport.secretHint(rawSecret),
                mapping,
                rawSecret);
    }

    private String encryptWebhookSecret(String rawSecret, String authMode) {
        if (credentialCipher != null) {
            return credentialCipher.encrypt(rawSecret);
        }
        if ("HMAC_SHA256".equals(authMode)) {
            throw new RuntimeAutomationException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "AUTOMATION_WEBHOOK_HMAC_UNAVAILABLE",
                    "Webhook HMAC-SHA256 mode requires AGENT_WORKFLOW_CREDENTIAL_SECRET encryption key");
        }
        return null;
    }

    private NormalizedExecutionPolicy normalizePolicy(ExecutionPolicyCommand command) {
        if (command == null || command.requireEmployee() == null) {
            throw RuntimeAutomationException.badRequest("AUTOMATION_MODE_REQUIRED", "请选择员工委托或服务账号");
        }
        ExecutionPolicyCommand value = command;
        String concurrency = defaultText(RuntimeAutomationTypes.upper(value.concurrencyPolicy()), "QUEUE");
        if (!RuntimeAutomationTypes.CONCURRENCY_POLICIES.contains(concurrency)) {
            throw RuntimeAutomationException.badRequest(
                    "AUTOMATION_CONCURRENCY_INVALID", "unsupported concurrency policy: " + concurrency);
        }
        int maxConcurrent = bounded(value.maxConcurrentRuns(), 1, 1, 32, "maxConcurrentRuns");
        if (!"ALLOW".equals(concurrency)) maxConcurrent = 1;
        return new NormalizedExecutionPolicy(
                concurrency,
                maxConcurrent,
                bounded(value.timeoutSeconds(), 900, 10, 86_400, "timeoutSeconds"),
                bounded(value.maxAttempts(), 3, 1, 20, "maxAttempts"),
                bounded(value.initialBackoffSeconds(), 10, 1, 3600, "initialBackoffSeconds"),
                bounded(value.maxBackoffSeconds(), 300, 1, 86_400, "maxBackoffSeconds"));
    }

    private RuntimeAutomationVersionEntity newVersion(RuntimeAutomationEntity automation,
                                                        int versionNo,
                                                        NormalizedDefinition definition,
                                                        Actor actor,
                                                        LocalDateTime now) {
        RuntimeAutomationVersionEntity version = new RuntimeAutomationVersionEntity();
        version.setAutomationId(automation.getId());
        version.setVersionNo(versionNo);
        version.setTargetType(definition.target().type());
        version.setTargetId(definition.target().id());
        version.setTargetVersionId(definition.target().versionId());
        Map<String, Object> targetSnapshot = new LinkedHashMap<>(definition.target().metadata());
        targetSnapshot.put("fingerprintSha256", definition.target().fingerprint());
        version.setTargetSnapshotJson(json.write(targetSnapshot));
        version.setTriggerType(definition.schedule().type());
        version.setCronExpression(definition.schedule().cronExpression());
        version.setFireAt(RuntimeAutomationScheduleCalculator.utc(definition.schedule().fireAt()));
        version.setTimeZone(definition.schedule().timeZone().getId());
        if (definition.webhook() != null) {
            version.setWebhookAuthMode(definition.webhook().authMode());
            version.setWebhookSecretHash(definition.webhook().secretHash());
            version.setWebhookSecretCiphertext(definition.webhook().secretCiphertext());
            version.setWebhookSecretHint(definition.webhook().secretHint());
            version.setWebhookPayloadMappingJson(
                    definition.webhook().payloadMapping().isEmpty() ? null : json.write(definition.webhook().payloadMapping()));
        }
        version.setMisfirePolicy(definition.schedule().misfirePolicy());
        version.setMisfireGraceSeconds(definition.schedule().misfireGraceSeconds());
        version.setMaxCatchUp(definition.schedule().maxCatchUp());
        version.setConcurrencyPolicy(definition.policy().concurrencyPolicy());
        version.setMaxConcurrentRuns(definition.policy().maxConcurrentRuns());
        version.setTimeoutSeconds(definition.policy().timeoutSeconds());
        version.setMaxAttempts(definition.policy().maxAttempts());
        version.setInitialBackoffSeconds(definition.policy().initialBackoffSeconds());
        version.setMaxBackoffSeconds(definition.policy().maxBackoffSeconds());
        version.setInputJson(json.write(definition.input()));
        version.setPrincipalType(definition.requireEmployee() ? RuntimeAutomationRunAs.EMPLOYEE : RuntimeAutomationRunAs.SERVICE_ACCOUNT);
        version.setPrincipalId(definition.delegation() == null ? "draft:" + automation.getAutomationKey()
                : RuntimeAutomationRunAs.principal(automation, definition.delegation()));
        Map<String, Object> principal = new LinkedHashMap<>();
        principal.put("principalType", version.getPrincipalType());
        principal.put("principalId", version.getPrincipalId());
        principal.put("tenantId", definition.tenantId());
        principal.put("projectId", definition.target().projectId());
        principal.put("projectCode", definition.target().projectCode());
        version.setRunAsUserId(actor.userId());
        version.setRequireEmployee(definition.requireEmployee());
        principal.put("requireEmployee", definition.requireEmployee());
        principal.put("authorizedBy", actor.userId());
        principal.put("authorizationSource", "CONTROL_PLATFORM_SESSION");
        principal.put("userTrusted", false);
        version.setPrincipalSnapshotJson(json.write(principal));
        version.setInteractionPolicy("FAIL_CLOSED");
        Map<String, Object> fingerprint = new LinkedHashMap<>();
        fingerprint.put("target", targetSnapshot);
        fingerprint.put("triggerType", version.getTriggerType());
        fingerprint.put("cronExpression", version.getCronExpression());
        fingerprint.put("fireAt", definition.schedule().fireAt());
        fingerprint.put("timeZone", version.getTimeZone());
        fingerprint.put("misfirePolicy", version.getMisfirePolicy());
        fingerprint.put("concurrencyPolicy", version.getConcurrencyPolicy());
        fingerprint.put("input", definition.input());
        fingerprint.put("principal", principal);
        version.setFingerprintSha256(json.fingerprint(fingerprint));
        version.setCreatedBy(actor.userId());
        version.setCreatedAt(now);
        return version;
    }

    @Transactional
    public OccurrenceView review(String key, Long id, String note, Actor actor) {
        var automation = locked(key, requireActor(actor));
        String evidence = requireText(note, "note", 500);
        if ("ARCHIVED".equals(automation.getStatus()) || occurrenceMapper.update(null,
                Wrappers.<RuntimeAutomationOccurrenceEntity>lambdaUpdate()
                        .eq(RuntimeAutomationOccurrenceEntity::getAutomationId, automation.getId())
                        .eq(RuntimeAutomationOccurrenceEntity::getId, id)
                        .eq(RuntimeAutomationOccurrenceEntity::getStatus, "REVIEW")
                        .set(RuntimeAutomationOccurrenceEntity::getReviewedBy, actor.userId())
                        .set(RuntimeAutomationOccurrenceEntity::getReviewNote, evidence)
                        .set(RuntimeAutomationOccurrenceEntity::getStatus, "REVIEWED")) != 1) {
            throw RuntimeAutomationException.conflict("AUTOMATION_REVIEW_INVALID", "该记录无法核对或已处理");
        }
        event(automation.getId(), id, "AUTOMATION_REVIEWED", actor, Map.of());
        return occurrenceView(automation, occurrenceMapper.selectById(id), attempts(id));
    }

    private RuntimeAutomationOccurrenceEntity insertOccurrence(RuntimeAutomationEntity automation,
            RuntimeAutomationVersionEntity version, String source, String key, String inputSnapshotJson) {
        return insertOccurrence(automation, version, source, key, inputSnapshotJson, now());
    }

    private RuntimeAutomationOccurrenceEntity insertOccurrence(RuntimeAutomationEntity automation,
            RuntimeAutomationVersionEntity version, String source, String key, String inputSnapshotJson,
            LocalDateTime scheduledAt) {
        RuntimeAutomationOccurrenceEntity occurrence = new RuntimeAutomationOccurrenceEntity();
        LocalDateTime now = now();
        occurrence.setOccurrenceKey(key);
        occurrence.setAutomationId(automation.getId());
        occurrence.setAutomationVersionId(version.getId());
        occurrence.setSourceType(source);
        occurrence.setScheduledAt(scheduledAt);
        occurrence.setAvailableAt(now);
        occurrence.setStatus("PENDING");
        occurrence.setPriority(100);
        occurrence.setAttemptCount(0);
        occurrence.setMaxAttempts(version.getMaxAttempts());
        occurrence.setInputSnapshotJson(inputSnapshotJson);
        occurrence.setPrincipalSnapshotJson(version.getPrincipalSnapshotJson());
        occurrence.setCreatedAt(now);
        occurrence.setUpdatedAt(now);
        occurrenceMapper.insert(occurrence);
        return occurrence;
    }

    private void validateStoredExecution(RuntimeAutomationEntity automation, RuntimeAutomationVersionEntity version) {
        var target = validateStoredTarget(automation, version);
        // Restoring a plan or replaying an input never transfers authority to the operator.
        RuntimeAutomationTargetValidator.requireStored(automation, version, target, json);
        requireIdentity(runAs == null ? null : runAs.decide(automation, version), Boolean.TRUE.equals(version.getRequireEmployee()));
    }

    private void requireIdentity(RuntimeAutomationRunAs.Decision decision, boolean employee) {
        if (decision == null || decision.identity() == null) {
            throw RuntimeAutomationException.conflict(employee ? "AUTOMATION_EMPLOYEE_REQUIRED" : "AUTOMATION_AUTHORIZATION_REQUIRED",
                    employee ? "执行授权或原员工账号无效，请核实授权人、账号归属及项目权限。换绑后请重新授权。"
                            : "服务用途未获授权，请核实授权人的项目及目标权限并重新启用。");
        }
    }

    private RuntimeAutomationTargetValidator.TargetSnapshot validateStoredTarget(
            RuntimeAutomationEntity automation, RuntimeAutomationVersionEntity version) {
        return targetValidator.validate(new RuntimeAutomationViews.TargetCommand(
                        version.getTargetType(), version.getTargetId(), version.getTargetVersionId()),
                automation.getProjectId(), automation.getProjectCode());
    }

    private RuntimeAutomationEntity locked(String key, Actor actor) {
        return required(key, actor, true);
    }

    private RuntimeAutomationEntity required(String key, Actor actor) {
        return required(key, actor, false);
    }

    private RuntimeAutomationEntity required(String automationKey, Actor actor, boolean lock) {
        if (!StringUtils.hasText(automationKey)) throw RuntimeAutomationException.notFound("Automation not found");
        RuntimeAutomationEntity value = automationMapper.selectOne(
                Wrappers.<RuntimeAutomationEntity>lambdaQuery()
                        .eq(RuntimeAutomationEntity::getAutomationKey, automationKey.trim())
                        .eq(RuntimeAutomationEntity::getTenantId, actor.tenantId())
                        .last(lock ? "LIMIT 1 FOR UPDATE" : "LIMIT 1"));
        if (value == null) throw RuntimeAutomationException.notFound("Automation not found: " + automationKey);
        return value;
    }

    private RuntimeAutomationVersionEntity requiredCurrentVersion(RuntimeAutomationEntity automation) {
        RuntimeAutomationVersionEntity version = automation.getCurrentVersionId() == null
                ? null : versionMapper.selectById(automation.getCurrentVersionId());
        if (version == null || !automation.getId().equals(version.getAutomationId())) {
            throw RuntimeAutomationException.conflict(
                    "AUTOMATION_VERSION_MISSING", "Automation has no valid current version");
        }
        return version;
    }

    private void command(RuntimeAutomationEntity automation,
                         RuntimeAutomationVersionEntity version,
                         String type) {
        RuntimeAutomationEngineCommandEntity command = new RuntimeAutomationEngineCommandEntity();
        command.setAutomationId(automation.getId());
        command.setAutomationVersionId(version == null ? null : version.getId());
        command.setCommandType(type);
        command.setStatus("PENDING");
        command.setAttemptCount(0);
        command.setAvailableAt(now());
        command.setCreatedAt(now());
        command.setUpdatedAt(now());
        commandMapper.insert(command);
    }

    private void event(Long automationId,
                       Long occurrenceId,
                       String type,
                       Actor actor,
                       Map<String, Object> detail) {
        eventWithActorType(automationId, occurrenceId, type, "PLATFORM_USER", actor.userId(), detail);
    }

    private void eventWithActorType(Long automationId,
                                    Long occurrenceId,
                                    String type,
                                    String actorType,
                                    String actorId,
                                    Map<String, Object> detail) {
        RuntimeAutomationEventEntity event = new RuntimeAutomationEventEntity();
        event.setAutomationId(automationId);
        event.setOccurrenceId(occurrenceId);
        event.setEventType(type);
        event.setActorType(actorType);
        event.setActorId(actorId);
        event.setDetailJson(json.write(detail));
        event.setCreatedAt(now());
        eventMapper.insert(event);
    }

    private AutomationSummaryView summary(RuntimeAutomationEntity automation,
                                           RuntimeAutomationVersionEntity version) {
        Map<String, Object> target = version == null ? Map.of() : json.readMap(version.getTargetSnapshotJson());
        Object release = target.getOrDefault("versionNo", target.get("version"));
        return new AutomationSummaryView(
                automation.getAutomationKey(), automation.getName(), automation.getDescription(),
                automation.getTenantId(), automation.getProjectId(), automation.getProjectCode(),
                automation.getStatus(), value(automation.getRevision(), 0L),
                version == null ? null : version.getTargetType(),
                version == null ? null : version.getTargetId(),
                version == null ? null : version.getTargetVersionId(),
                version == null ? null : version.getTriggerType(),
                scheduleLabel(automation, version),
                version == null ? null : version.getTimeZone(),
                RuntimeAutomationScheduleCalculator.instantText(automation.getNextFireAt()),
                RuntimeAutomationScheduleCalculator.instantText(automation.getLastFireAt()),
                RuntimeAutomationScheduleCalculator.instantText(automation.getUpdatedAt()),
                Objects.toString(target.get("name"), null), Objects.toString(release, null),
                version == null ? null : RuntimeAutomationRunAs.authorizedBy(version),
                version != null && Boolean.TRUE.equals(version.getRequireEmployee()),
                automation.getDraftVersionId(), automation.getLastStatus(),
                RuntimeAutomationScheduleCalculator.instantText(automation.getLastRunAt()), automation.getSyncStatus(),
                automation.getPendingCount(), automation.getRunningCount(), automation.getReviewCount(), automation.isNeedsAttention(), version != null && !RuntimeAutomationRunAs.pinned(version));
    }

    private AutomationVersionView versionView(RuntimeAutomationEntity automation,
                                              RuntimeAutomationVersionEntity value) {
        WebhookConfigView webhookView = null;
        if ("WEBHOOK".equals(value.getTriggerType())) {
            webhookView = new WebhookConfigView(
                    RuntimeAutomationWebhookSupport.ENDPOINT_PREFIX + automation.getAutomationKey(),
                    RuntimeAutomationWebhookSupport.storedAuthMode(value),
                    value.getWebhookSecretHint(),
                    RuntimeAutomationWebhookSupport.readPayloadMapping(
                            value.getWebhookPayloadMappingJson(), json.mapper()));
        }
        return new AutomationVersionView(
                value.getId(), number(value.getVersionNo(), 0), value.getTargetType(), value.getTargetId(),
                value.getTargetVersionId(), json.readMap(value.getTargetSnapshotJson()),
                value.getTriggerType(), value.getCronExpression(),
                RuntimeAutomationScheduleCalculator.instantText(value.getFireAt()), value.getTimeZone(),
                value.getMisfirePolicy(), number(value.getMisfireGraceSeconds(), 60),
                number(value.getMaxCatchUp(), 10), value.getConcurrencyPolicy(),
                number(value.getMaxConcurrentRuns(), 1), number(value.getTimeoutSeconds(), 900),
                number(value.getMaxAttempts(), 3), number(value.getInitialBackoffSeconds(), 10),
                number(value.getMaxBackoffSeconds(), 300), json.readMap(value.getInputJson()),
                value.getPrincipalType(), value.getPrincipalId(), value.getFingerprintSha256(),
                value.getCreatedBy(), RuntimeAutomationScheduleCalculator.instantText(value.getCreatedAt()),
                webhookView, RuntimeAutomationRunAs.authorizedBy(value), Boolean.TRUE.equals(value.getRequireEmployee()));
    }

    private OccurrenceView occurrenceView(RuntimeAutomationEntity automation,
                                          RuntimeAutomationOccurrenceEntity occurrence,
                                          List<RuntimeAutomationAttemptEntity> attempts) {
        return occurrenceView(automation, occurrence, attempts, Map.of());
    }

    private OccurrenceView occurrenceView(RuntimeAutomationEntity automation,
                                          RuntimeAutomationOccurrenceEntity occurrence,
                                          List<RuntimeAutomationAttemptEntity> attempts,
                                          Map<Long, RuntimeAutomationVersionEntity> versions) {
        boolean retryAllowed = RuntimeAutomationReplayPolicy.candidate(automation, occurrence)
                && !versions.isEmpty() && RuntimeAutomationReplayPolicy.sameAuthorization(
                versions.get(automation.getCurrentVersionId()), versions.get(occurrence.getAutomationVersionId()));
        return new OccurrenceView(
                occurrence.getId(), occurrence.getOccurrenceKey(), automation.getAutomationKey(),
                occurrence.getAutomationVersionId(), occurrence.getSourceType(),
                RuntimeAutomationScheduleCalculator.instantText(occurrence.getScheduledAt()),
                RuntimeAutomationScheduleCalculator.instantText(occurrence.getAvailableAt()),
                occurrence.getStatus(), number(occurrence.getAttemptCount(), 0),
                number(occurrence.getMaxAttempts(), 0), occurrence.getTraceId(), occurrence.getInteractionId(),
                occurrence.getLastErrorCode(), occurrence.getLastErrorMessage(),
                RuntimeAutomationScheduleCalculator.instantText(occurrence.getStartedAt()),
                RuntimeAutomationScheduleCalculator.instantText(occurrence.getCompletedAt()),
                RuntimeAutomationScheduleCalculator.instantText(occurrence.getCreatedAt()),
                attempts.stream().sorted(Comparator.comparing(RuntimeAutomationAttemptEntity::getAttemptNo))
                        .map(this::attemptView).toList(), retryAllowed,
                occurrence.getReviewedBy(), occurrence.getReviewNote(),
                RuntimeAutomationReportDelivery.views(automation, occurrence, json));
    }

    private AttemptView attemptView(RuntimeAutomationAttemptEntity value) {
        return new AttemptView(
                value.getId(), number(value.getAttemptNo(), 0), value.getStatus(), value.getWorkerId(),
                value.getTraceId(), value.getResultSummary(), value.getErrorCode(), value.getErrorMessage(),
                RuntimeAutomationScheduleCalculator.instantText(value.getStartedAt()),
                RuntimeAutomationScheduleCalculator.instantText(value.getEndedAt()), value.getIdentityMode(), value.getIdentityReason());
    }

    private Map<Long, RuntimeAutomationVersionEntity> versionsById(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) return Map.of();
        return versionMapper.selectBatchIds(ids).stream().collect(Collectors.toMap(
                RuntimeAutomationVersionEntity::getId, Function.identity()));
    }

    private Map<Long, List<RuntimeAutomationAttemptEntity>> attemptsByOccurrence(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return Map.of();
        return attemptMapper.selectList(Wrappers.<RuntimeAutomationAttemptEntity>lambdaQuery()
                        .in(RuntimeAutomationAttemptEntity::getOccurrenceId, ids)
                        .orderByAsc(RuntimeAutomationAttemptEntity::getOccurrenceId)
                        .orderByAsc(RuntimeAutomationAttemptEntity::getAttemptNo))
                .stream().collect(Collectors.groupingBy(
                        RuntimeAutomationAttemptEntity::getOccurrenceId, LinkedHashMap::new, Collectors.toList()));
    }

    private List<RuntimeAutomationAttemptEntity> attempts(Long occurrenceId) {
        return attemptMapper.selectList(Wrappers.<RuntimeAutomationAttemptEntity>lambdaQuery()
                .eq(RuntimeAutomationAttemptEntity::getOccurrenceId, occurrenceId)
                .orderByAsc(RuntimeAutomationAttemptEntity::getAttemptNo));
    }

    private void requireExpectedRevision(Long expected, RuntimeAutomationEntity automation) {
        if (expected == null) {
            throw RuntimeAutomationException.badRequest(
                    "AUTOMATION_REVISION_REQUIRED", "expectedRevision is required");
        }
        if (!expected.equals(automation.getRevision())) throw revisionConflict();
    }

    private RuntimeAutomationException revisionConflict() {
        return RuntimeAutomationException.conflict(
                "AUTOMATION_REVISION_CONFLICT", "Automation changed; refresh before saving again");
    }

    private Actor requireActor(Actor actor) {
        if (actor == null || !StringUtils.hasText(actor.tenantId()) || !StringUtils.hasText(actor.userId())) {
            throw new RuntimeAutomationException(
                    HttpStatus.UNAUTHORIZED, "AUTOMATION_ACTOR_REQUIRED", "attested platform actor is required");
        }
        return new Actor(actor.tenantId().trim(), actor.userId().trim());
    }

    private int bounded(Integer raw, int fallback, int min, int max, String field) {
        int value = raw == null ? fallback : raw;
        if (value < min || value > max) {
            throw RuntimeAutomationException.badRequest(
                    "AUTOMATION_POLICY_INVALID", field + " must be between " + min + " and " + max);
        }
        return value;
    }

    private int number(Integer value, int fallback) {
        return value == null ? fallback : value;
    }

    private long value(Long value, long fallback) {
        return value == null ? fallback : value;
    }

    private String scheduleLabel(RuntimeAutomationEntity automation, RuntimeAutomationVersionEntity version) {
        if (version == null) return null;
        if ("WEBHOOK".equals(version.getTriggerType())) {
            return RuntimeAutomationWebhookSupport.ENDPOINT_PREFIX + automation.getAutomationKey();
        }
        return "CRON".equals(version.getTriggerType())
                ? version.getCronExpression()
                : RuntimeAutomationScheduleCalculator.instantText(version.getFireAt());
    }

    private String requireText(String value, String field, int maximum) {
        if (!StringUtils.hasText(value)) {
            throw RuntimeAutomationException.badRequest(
                    "AUTOMATION_FIELD_REQUIRED", field + " is required");
        }
        String normalized = value.trim();
        if (normalized.length() > maximum) {
            throw RuntimeAutomationException.badRequest(
                    "AUTOMATION_FIELD_TOO_LONG", field + " must not exceed " + maximum + " characters");
        }
        return normalized;
    }

    private String defaultText(String value, String fallback) {
        return StringUtils.hasText(value) ? value.trim() : fallback;
    }

    private String trim(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    public record Actor(String tenantId, String userId) {
    }

    private record NormalizedDefinition(
            String name,
            String description,
            String tenantId,
            RuntimeAutomationTargetValidator.TargetSnapshot target,
            RuntimeAutomationScheduleCalculator.NormalizedSchedule schedule,
            NormalizedExecutionPolicy policy,
            Map<String, Object> input,
            boolean activate,
            NormalizedWebhook webhook, boolean requireEmployee, RuntimeAutomationRunAs.Decision delegation) {
    }

    private record NormalizedWebhook(
            String authMode,
            String secretHash,
            String secretCiphertext,
            String secretHint,
            Map<String, String> payloadMapping,
            String issuedSecret) {
    }

    private record NormalizedExecutionPolicy(
            String concurrencyPolicy,
            int maxConcurrentRuns,
            int timeoutSeconds,
            int maxAttempts,
            int initialBackoffSeconds,
            int maxBackoffSeconds) {
    }
}
