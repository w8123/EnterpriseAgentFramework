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
import java.time.Instant;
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
        var query = Wrappers.<RuntimeAutomationEntity>lambdaQuery()
                .eq(RuntimeAutomationEntity::getTenantId, verifiedActor.tenantId())
                .eq(StringUtils.hasText(projectCode), RuntimeAutomationEntity::getProjectCode, trim(projectCode))
                .eq(StringUtils.hasText(status), RuntimeAutomationEntity::getStatus,
                        RuntimeAutomationTypes.upper(status))
                .and(StringUtils.hasText(keyword), nested -> nested
                        .like(RuntimeAutomationEntity::getName, trim(keyword))
                        .or().like(RuntimeAutomationEntity::getAutomationKey, trim(keyword)))
                .orderByDesc(RuntimeAutomationEntity::getUpdatedAt)
                .last("LIMIT " + Math.max(1, Math.min(500, limit)));
        List<RuntimeAutomationEntity> automations = automationMapper.selectList(query);
        Map<Long, RuntimeAutomationVersionEntity> versions = versionsById(automations.stream()
                .map(RuntimeAutomationEntity::getCurrentVersionId).filter(Objects::nonNull).toList());
        return automations.stream().map(item -> summary(item, versions.get(item.getCurrentVersionId()))).toList();
    }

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
        return new AutomationDetailView(
                summary(automation, current),
                current == null ? null : versionView(automation, current),
                versions.stream().map(v -> versionView(automation, v)).toList(),
                occurrences(automationKey, null, 20, verifiedActor),
                issuedWebhookSecret);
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
        RuntimeAutomationEntity current = required(automationKey, verifiedActor);
        requireExpectedRevision(command == null ? null : command.expectedRevision(), current);
        if (!RuntimeAutomationTypes.MUTABLE_STATES.contains(current.getStatus())) {
            throw RuntimeAutomationException.conflict(
                    "AUTOMATION_NOT_MUTABLE", "Automation cannot be edited in state " + current.getStatus());
        }
        RuntimeAutomationVersionEntity previousVersion = current.getCurrentVersionId() == null
                ? null : versionMapper.selectById(current.getCurrentVersionId());
        NormalizedDefinition definition = normalize(command, current, previousVersion, verifiedActor);
        Integer latestVersion = Optional.ofNullable(versionMapper.selectOne(
                        Wrappers.<RuntimeAutomationVersionEntity>lambdaQuery()
                                .eq(RuntimeAutomationVersionEntity::getAutomationId, current.getId())
                                .orderByDesc(RuntimeAutomationVersionEntity::getVersionNo).last("LIMIT 1")))
                .map(RuntimeAutomationVersionEntity::getVersionNo).orElse(0);
        RuntimeAutomationVersionEntity version = newVersion(
                current, latestVersion + 1, definition, verifiedActor, now());
        versionMapper.insert(version);
        String nextStatus = definition.activate() ? "ACTIVE"
                : ("DRAFT".equals(current.getStatus()) ? "DRAFT" : "PAUSED");
        LocalDateTime nextFireAt = "ACTIVE".equals(nextStatus)
                ? RuntimeAutomationScheduleCalculator.utc(scheduleCalculator.next(version, clock.instant())) : null;
        if (automationMapper.updateVersion(
                current.getId(), current.getRevision(), definition.name(), definition.description(),
                definition.target().projectId(), definition.target().projectCode(), version.getId(),
                nextStatus, nextFireAt, verifiedActor.userId()) != 1) {
            throw revisionConflict();
        }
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
        RuntimeAutomationEntity current = required(automationKey, verifiedActor);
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
        String authMode = RuntimeAutomationWebhookSupport.normalizeAuthMode(previous.getWebhookAuthMode());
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
                        .last("LIMIT 1"));
        RuntimeAutomationVersionEntity version = (automation == null || automation.getCurrentVersionId() == null)
                ? null : versionMapper.selectById(automation.getCurrentVersionId());
        if (automation == null || version == null || !"WEBHOOK".equals(version.getTriggerType())) {
            throw new RuntimeAutomationException(
                    HttpStatus.UNAUTHORIZED, "AUTOMATION_WEBHOOK_UNAUTHORIZED", "Invalid webhook endpoint or secret");
        }
        WebhookTriggerRequest safeReq = request == null
                ? new WebhookTriggerRequest("", Map.of(), null) : request;
        RuntimeAutomationWebhookSupport.verifyAuthentication(
                version, safeReq.rawBody(), safeReq.headers(), credentialCipher, clock);
        if (!"ACTIVE".equals(automation.getStatus())) {
            throw RuntimeAutomationException.conflict(
                    "AUTOMATION_NOT_ACTIVE",
                    "Webhook automation is not active (current status: " + automation.getStatus() + ")");
        }
        validateStoredTarget(automation, version);

        String deliveryId = RuntimeAutomationWebhookSupport.normalizeDeliveryId(safeReq.deliveryId());
        String occurrenceKey = deliveryId != null
                ? "webhook:" + automation.getId() + ":" + deliveryId
                : "webhook:" + automation.getId() + ":" + UUID.randomUUID();
        if (deliveryId != null) {
            RuntimeAutomationOccurrenceEntity existingOcc = occurrenceMapper.selectOne(
                    Wrappers.<RuntimeAutomationOccurrenceEntity>lambdaQuery()
                            .eq(RuntimeAutomationOccurrenceEntity::getAutomationId, automation.getId())
                            .eq(RuntimeAutomationOccurrenceEntity::getOccurrenceKey, occurrenceKey)
                            .last("LIMIT 1"));
            if (existingOcc != null) {
                return occurrenceView(automation, existingOcc, attempts(existingOcc.getId()));
            }
        }

        Map<String, Object> baseInput = json.readMap(version.getInputJson());
        Map<String, String> mapping = RuntimeAutomationWebhookSupport.readPayloadMapping(
                version.getWebhookPayloadMappingJson(), json.mapper());
        Map<String, Object> mappedInput = RuntimeAutomationWebhookSupport.buildMappedInput(
                baseInput, safeReq.rawBody(), safeReq.headers(), mapping, deliveryId, clock.instant(), json.mapper());

        RuntimeAutomationOccurrenceEntity occurrence;
        try {
            occurrence = insertOccurrence(
                    automation, version, "WEBHOOK", occurrenceKey, json.write(mappedInput));
        } catch (DuplicateKeyException duplicate) {
            if (deliveryId != null) {
                RuntimeAutomationOccurrenceEntity existingOcc = occurrenceMapper.selectOne(
                        Wrappers.<RuntimeAutomationOccurrenceEntity>lambdaQuery()
                                .eq(RuntimeAutomationOccurrenceEntity::getAutomationId, automation.getId())
                                .eq(RuntimeAutomationOccurrenceEntity::getOccurrenceKey, occurrenceKey)
                                .last("LIMIT 1"));
                if (existingOcc != null) {
                    return occurrenceView(automation, existingOcc, attempts(existingOcc.getId()));
                }
            }
            throw duplicate;
        }
        automationMapper.updateFireTimes(automation.getId(), null, now());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("occurrenceKey", occurrenceKey);
        if (deliveryId != null) {
            detail.put("deliveryId", deliveryId);
        }
        eventWithActorType(automation.getId(), occurrence.getId(), "AUTOMATION_WEBHOOK_TRIGGERED",
                "WEBHOOK", "webhook:" + key, detail);
        return occurrenceView(automation, occurrence, List.of());
    }

    @Transactional
    public AutomationDetailView pause(String automationKey, Long expectedRevision, Actor actor) {
        return transition(automationKey, expectedRevision, "PAUSED", actor);
    }

    @Transactional
    public AutomationDetailView resume(String automationKey, Long expectedRevision, Actor actor) {
        Actor verifiedActor = requireActor(actor);
        RuntimeAutomationEntity automation = required(automationKey, verifiedActor);
        RuntimeAutomationVersionEntity version = requiredCurrentVersion(automation);
        validateStoredTarget(automation, version);
        return transition(automationKey, expectedRevision, "ACTIVE", verifiedActor);
    }

    @Transactional
    public AutomationDetailView archive(String automationKey, Long expectedRevision, Actor actor) {
        return transition(automationKey, expectedRevision, "ARCHIVED", actor);
    }

    @Transactional
    public OccurrenceView runNow(String automationKey, Actor actor) {
        Actor verifiedActor = requireActor(actor);
        RuntimeAutomationEntity automation = required(automationKey, verifiedActor);
        if ("ARCHIVED".equals(automation.getStatus())) {
            throw RuntimeAutomationException.conflict(
                    "AUTOMATION_ARCHIVED", "Archived Automation cannot be run");
        }
        RuntimeAutomationVersionEntity version = requiredCurrentVersion(automation);
        validateStoredTarget(automation, version);
        RuntimeAutomationOccurrenceEntity occurrence = insertManualOccurrence(
                automation, version, "MANUAL", "manual:" + UUID.randomUUID());
        event(automation.getId(), occurrence.getId(), "AUTOMATION_RUN_REQUESTED", verifiedActor, Map.of());
        return occurrenceView(automation, occurrence, List.of());
    }

    @Transactional
    public OccurrenceView retry(String automationKey, Long occurrenceId, Actor actor) {
        Actor verifiedActor = requireActor(actor);
        RuntimeAutomationEntity automation = required(automationKey, verifiedActor);
        RuntimeAutomationOccurrenceEntity original = occurrenceMapper.selectById(occurrenceId);
        if (original == null || !automation.getId().equals(original.getAutomationId())) {
            throw new RuntimeAutomationException(
                    HttpStatus.NOT_FOUND, "AUTOMATION_OCCURRENCE_NOT_FOUND", "Automation occurrence not found");
        }
        if (!RuntimeAutomationTypes.TERMINAL_OCCURRENCE_STATES.contains(original.getStatus())) {
            throw RuntimeAutomationException.conflict(
                    "AUTOMATION_OCCURRENCE_NOT_TERMINAL", "Only a terminal occurrence can be retried");
        }
        RuntimeAutomationVersionEntity version = versionMapper.selectById(original.getAutomationVersionId());
        if (version == null) {
            throw RuntimeAutomationException.conflict(
                    "AUTOMATION_VERSION_MISSING", "Pinned Automation version is missing");
        }
        RuntimeAutomationOccurrenceEntity retry = insertManualOccurrence(
                automation, version, "RETRY", "retry:" + original.getId() + ":" + UUID.randomUUID());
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
        RuntimeAutomationEntity automation = required(automationKey, verifiedActor);
        List<RuntimeAutomationOccurrenceEntity> values = occurrenceMapper.selectList(
                Wrappers.<RuntimeAutomationOccurrenceEntity>lambdaQuery()
                        .eq(RuntimeAutomationOccurrenceEntity::getAutomationId, automation.getId())
                        .eq(StringUtils.hasText(status), RuntimeAutomationOccurrenceEntity::getStatus,
                                RuntimeAutomationTypes.upper(status))
                        .orderByDesc(RuntimeAutomationOccurrenceEntity::getScheduledAt)
                        .orderByDesc(RuntimeAutomationOccurrenceEntity::getId)
                        .last("LIMIT " + Math.max(1, Math.min(500, limit))));
        Map<Long, List<RuntimeAutomationAttemptEntity>> attempts = attemptsByOccurrence(
                values.stream().map(RuntimeAutomationOccurrenceEntity::getId).toList());
        return values.stream().map(item -> occurrenceView(
                automation, item, attempts.getOrDefault(item.getId(), List.of()))).toList();
    }

    public ReadinessView readiness() {
        RuntimeAutomationEnginePort engine = engineProvider.getIfAvailable();
        return new ReadinessView(
                enabled && engine != null,
                engine == null ? "db-scheduler" : engine.engineName(),
                "16.11.0",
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
        RuntimeAutomationEntity current = required(automationKey, verifiedActor);
        if ("ARCHIVED".equals(current.getStatus())) {
            throw RuntimeAutomationException.conflict(
                    "AUTOMATION_ARCHIVED", "Archived Automation is immutable");
        }
        requireExpectedRevision(expectedRevision, current);
        RuntimeAutomationVersionEntity version = requiredCurrentVersion(current);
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
        boolean activate = Boolean.TRUE.equals(command.activate());
        NormalizedWebhook webhook = "WEBHOOK".equals(schedule.type())
                ? normalizeWebhook(command.webhook(), previousVersion)
                : null;
        return new NormalizedDefinition(
                name,
                json.limit(trim(command.description()), 1000),
                tenant,
                target,
                schedule,
                policy,
                input,
                activate,
                webhook);
    }

    private NormalizedWebhook normalizeWebhook(WebhookConfigCommand command,
                                               RuntimeAutomationVersionEntity previousVersion) {
        String authMode = RuntimeAutomationWebhookSupport.normalizeAuthMode(
                command == null ? null : command.authMode());
        Map<String, String> mapping = RuntimeAutomationWebhookSupport.normalizePayloadMapping(
                command == null ? null : command.payloadMapping());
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
        ExecutionPolicyCommand value = command == null
                ? new ExecutionPolicyCommand(null, null, null, null, null, null) : command;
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
        version.setPrincipalType("AUTOMATION_SERVICE_ACCOUNT");
        version.setPrincipalId("automation:" + automation.getAutomationKey());
        Map<String, Object> principal = new LinkedHashMap<>();
        principal.put("principalType", version.getPrincipalType());
        principal.put("principalId", version.getPrincipalId());
        principal.put("tenantId", definition.tenantId());
        principal.put("projectId", definition.target().projectId());
        principal.put("projectCode", definition.target().projectCode());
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

    private RuntimeAutomationOccurrenceEntity insertManualOccurrence(
            RuntimeAutomationEntity automation,
            RuntimeAutomationVersionEntity version,
            String source,
            String key) {
        return insertOccurrence(automation, version, source, key, version.getInputJson());
    }

    private RuntimeAutomationOccurrenceEntity insertOccurrence(
            RuntimeAutomationEntity automation,
            RuntimeAutomationVersionEntity version,
            String source,
            String key,
            String inputSnapshotJson) {
        RuntimeAutomationOccurrenceEntity occurrence = new RuntimeAutomationOccurrenceEntity();
        LocalDateTime now = now();
        occurrence.setOccurrenceKey(key);
        occurrence.setAutomationId(automation.getId());
        occurrence.setAutomationVersionId(version.getId());
        occurrence.setSourceType(source);
        occurrence.setScheduledAt(now);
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

    private void validateStoredTarget(RuntimeAutomationEntity automation,
                                      RuntimeAutomationVersionEntity version) {
        targetValidator.validate(new RuntimeAutomationViews.TargetCommand(
                        version.getTargetType(), version.getTargetId(), version.getTargetVersionId()),
                automation.getProjectId(), automation.getProjectCode());
    }

    private RuntimeAutomationEntity required(String automationKey, Actor actor) {
        if (!StringUtils.hasText(automationKey)) throw RuntimeAutomationException.notFound("Automation not found");
        RuntimeAutomationEntity value = automationMapper.selectOne(
                Wrappers.<RuntimeAutomationEntity>lambdaQuery()
                        .eq(RuntimeAutomationEntity::getAutomationKey, automationKey.trim())
                        .eq(RuntimeAutomationEntity::getTenantId, actor.tenantId())
                        .last("LIMIT 1"));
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
                RuntimeAutomationScheduleCalculator.instantText(automation.getUpdatedAt()));
    }

    private AutomationVersionView versionView(RuntimeAutomationEntity automation,
                                              RuntimeAutomationVersionEntity value) {
        WebhookConfigView webhookView = null;
        if ("WEBHOOK".equals(value.getTriggerType())) {
            webhookView = new WebhookConfigView(
                    RuntimeAutomationWebhookSupport.ENDPOINT_PREFIX + automation.getAutomationKey(),
                    defaultText(value.getWebhookAuthMode(), "BEARER"),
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
                webhookView);
    }

    private OccurrenceView occurrenceView(RuntimeAutomationEntity automation,
                                          RuntimeAutomationOccurrenceEntity occurrence,
                                          List<RuntimeAutomationAttemptEntity> attempts) {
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
                        .map(this::attemptView).toList());
    }

    private AttemptView attemptView(RuntimeAutomationAttemptEntity value) {
        return new AttemptView(
                value.getId(), number(value.getAttemptNo(), 0), value.getStatus(), value.getWorkerId(),
                value.getTraceId(), value.getResultSummary(), value.getErrorCode(), value.getErrorMessage(),
                RuntimeAutomationScheduleCalculator.instantText(value.getStartedAt()),
                RuntimeAutomationScheduleCalculator.instantText(value.getEndedAt()));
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
        if (actor == null || !StringUtils.hasText(actor.userId())) {
            throw new RuntimeAutomationException(
                    HttpStatus.UNAUTHORIZED, "AUTOMATION_ACTOR_REQUIRED", "attested platform actor is required");
        }
        return new Actor(defaultText(actor.tenantId(), "default"), actor.userId().trim());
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
            NormalizedWebhook webhook) {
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
