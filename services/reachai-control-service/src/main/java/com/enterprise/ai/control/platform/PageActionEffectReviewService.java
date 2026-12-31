package com.enterprise.ai.control.platform;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.common.page.TrustedPageDraftInputContract;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.pageworkbench.application.PageCatalogApplicationService;
import com.enterprise.ai.control.pageworkbench.application.PageActionEffectReviewStore;
import com.enterprise.ai.control.pageworkbench.application.PageActionEffectReviewStore.Review;
import com.enterprise.ai.control.pageworkbench.application.PageReviewStatusPort;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.PageView;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.Locale;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Administrator attestation of host behavior; it is not a remote proof of that behavior. */
@Service
@RequiredArgsConstructor
public class PageActionEffectReviewService implements PageReviewStatusPort {
    private final PageCatalogApplicationService catalog;
    private final PageActionEffectReviewStore reviews;
    private final PlatformAuthAuditService audit;
    private final ObjectMapper objectMapper;
    private final PlatformPageActionEventMapper events;

    private record Location(String page, String action) {}

    @Transactional
    public ContractPreview preview(PlatformAuthenticatedSession actor, String projectCode, String pageKey, String actionKey) {
        requirePublisher(actor, projectCode);
        var locked = locked(projectCode, pageKey, actionKey);
        Long revision = reviews.lockGeneration(locked.action().id());
        return new ContractPreview(locked.page().id(), locked.action().id(), locked.page().projectCode(),
                locked.page().pageKey(), locked.action().actionKey(), locked.page().routePattern(),
                locked.action().title(), locked.action().description(), locked.action().implementationRef(),
                locked.action().inputSchema(), locked.action().riskLevel(), locked.action().confirmRequired(),
                PageActionContractFingerprint.of(locked.action(), locked.page(), objectMapper), revision == null ? 0 : revision,
                resolveApprovedForUpdate(projectCode, pageKey, actionKey).orElse(null),
                readable(locked.action(), locked.page()) && !locked.action().confirmRequired()
                        && "ACTIVE".equals(locked.action().status()) && "ACTIVE".equals(locked.page().lifecycleStatus()));
    }

    @Transactional
    public ActiveApproval approve(PlatformAuthenticatedSession actor, String projectCode, String pageKey,
                                  String actionKey, ReviewCommand command) {
        requirePublisher(actor, projectCode);
        if (command == null || !command.responsibilityAccepted()
                || command.effect() == null || !Set.of("PAGE_LOCAL_DRAFT", "PAGE_READ", "PERSISTENT").contains(command.effect())
                || !StringUtils.hasText(command.expectedCatalogHash())
                || command.expectedRevision() == null || command.expectedRevision() < 0
                || !StringUtils.hasText(command.implementationVersion())
                || command.implementationVersion().trim().length() > 160
                || containsControl(command.implementationVersion())
                || !StringUtils.hasText(command.targetAlias())
                || command.targetAlias().trim().length() < 2 || command.targetAlias().trim().length() > 80) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "effect, version, target and responsibility acceptance are required");
        }
        var locked = locked(projectCode, pageKey, actionKey);
        String hash = PageActionContractFingerprint.of(locked.action(), locked.page(), objectMapper);
        if (!Objects.equals(hash, command.expectedCatalogHash())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "page action declaration changed");
        }
        Map<String, String> fieldLabels = validateFieldLabels(locked.action().inputSchema(), command.fieldLabels(), command.effect());
        if ("PAGE_LOCAL_DRAFT".equals(command.effect())) validateTrustedDraft(locked.page().projectCode(),
                locked.page().pageKey(), locked.action().actionKey(), locked.action().title(), locked.page().routePattern(),
                command.implementationVersion().trim(), command.targetAlias().trim(), locked.action().inputSchema());
        if ("PAGE_READ".equals(command.effect()) && !readable(locked.action(), locked.page()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "read review requires a read action, static route and scalar inputs");
        long currentRevision = reviews.generation(locked.action().id(), locked.page().id());
        if (currentRevision != command.expectedRevision()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "effect review changed; refresh before approval");
        }
        long revision = currentRevision + 1;
        reviews.invalidateAction(locked.action().id());
        String fieldLabelsJson;
        try { fieldLabelsJson = objectMapper.writeValueAsString(fieldLabels); }
        catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalArgumentException("field labels cannot be serialized", invalid);
        }
        var row = reviews.insert(newRecord(actor, locked, revision, "APPROVED").toBuilder()
                .effect(command.effect()).catalogHash(hash)
                .implementationVersion(command.implementationVersion().trim())
                .targetAlias(command.targetAlias().trim()).fieldLabelsJson(fieldLabelsJson).build());
        audit.record(actor, "PAGE_ACTION_EFFECT_APPROVED", "PAGE_ACTION", String.valueOf(locked.action().id()),
                Map.of("projectCode", projectCode, "approvalId", row.getId(), "effect", row.getEffect(), "revision", revision));
        return view(row, locked, true);
    }

    @Transactional
    public void revoke(PlatformAuthenticatedSession actor, String projectCode, String pageKey, String actionKey,
                       RevokeCommand command) {
        requirePublisher(actor, projectCode);
        if (command == null || command.expectedApprovalId() == null || command.expectedRevision() == null
                || !StringUtils.hasText(command.expectedCatalogHash())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "current effect review version is required");
        }
        var locked = locked(projectCode, pageKey, actionKey);
        var current = resolveApprovedForUpdate(projectCode, pageKey, actionKey)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "effect review is no longer active"));
        if (!Objects.equals(current.approvalId(), command.expectedApprovalId())
                || current.revision() != command.expectedRevision()
                || !Objects.equals(current.catalogHash(), command.expectedCatalogHash())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "effect review changed; refresh before revocation");
        }
        long revision = reviews.generation(locked.action().id(), locked.page().id());
        reviews.invalidateAction(locked.action().id());
        var row = reviews.insert(newRecord(actor, locked, revision + 1, "REVOKED"));
        audit.record(actor, "PAGE_ACTION_EFFECT_REVOKED", "PAGE_ACTION", String.valueOf(locked.action().id()),
                Map.of("projectCode", projectCode, "reviewId", row.getId(), "revision", revision + 1));
    }

    /** Must be called inside the transaction that pins/uses the returned approval. */
    @Transactional
    public Optional<ActiveApproval> resolveApproved(String projectCode, String pageKey, String actionKey) {
        return resolveApprovedForUpdate(projectCode, pageKey, actionKey);
    }

    public Optional<ActiveApproval> resolveApprovedForUpdate(String projectCode, String pageKey, String actionKey) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("transaction is required");
        var locked = catalog.findActiveActionAndPageForUpdate(projectCode, pageKey, actionKey).orElse(null);
        if (locked == null) return Optional.empty();
        Long generation = reviews.lockGeneration(locked.action().id());
        if (generation == null) return Optional.empty();
        var row = reviews.latest(locked.action().id());
        if (!Objects.equals(projectCode, locked.page().projectCode()) || !Objects.equals(pageKey, locked.page().pageKey())
                || !Objects.equals(actionKey, locked.action().actionKey())) return Optional.empty();
        return effectiveApproval(locked, generation, row);
    }

    @Override
    public List<ReviewedPage> withReviewStatuses(String projectCode, List<PageView> pages) {
        if (pages.isEmpty()) return List.of();
        var latest = reviews.latestForProject(projectCode);
        var receipts = new LinkedHashMap<Location, PlatformPageActionEventEntity>();
        boolean unavailable = false;
        try {
            for (var event : events.latestReceipts(projectCode)) {
                receipts.put(new Location(event.getTargetPageKey(), event.getActionKey()), event);
            }
        } catch (org.springframework.dao.DataAccessException ex) {
            unavailable = true;
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("Cannot load page receipts for {}", projectCode, ex);
        }
        boolean unavailableReceipts = unavailable;
        return pages.stream().map(page -> {
            var evidence = new LinkedHashMap<Long, Verification>();
            var statuses = new LinkedHashMap<Long, Status>();
            for (var action : page.actions()) {
                var row = latest.get(action.id());
                Status status = Status.PENDING;
                if (row != null && "APPROVED".equals(row.getDecision()) && Objects.equals(projectCode, page.projectCode())) {
                    var declared = new PageCatalogApplicationService.LockedPageAction(page, action);
                    status = effectiveApproval(declared, row.getCurrentRevision(), row).isPresent()
                            && "ACTIVE".equals(page.lifecycleStatus()) && "ACTIVE".equals(action.status())
                            ? Status.APPROVED : Status.CONTRACT_CHANGED;
                }
                statuses.put(action.id(), status);
                var event = receipts.get(new Location(page.pageKey(), action.actionKey()));
                if (unavailableReceipts || !Objects.equals(page.projectCode(), projectCode)) {
                    evidence.put(action.id(), new Verification("UNKNOWN", null));
                } else if (event != null) {
                    boolean sameContract = event.getActionContractHash() != null && event.getActionContractHash()
                            .equals(PageActionContractFingerprint.of(action, page, objectMapper));
                    boolean sameApproval = event.getEffectApprovalId() == null
                            ? event.getEffectApprovalRevision() == null
                            : status == Status.APPROVED && event.getEffectApprovalId().equals(row.getId())
                                && Objects.equals(event.getEffectApprovalRevision(), row.getRevision());
                    String state = sameContract && sameApproval ? event.getStatus() : "EXPIRED";
                    evidence.put(action.id(), new Verification(state, event.getCompletedAt()));
                }
            }
            return new ReviewedPage(page, statuses, evidence);
        }).toList();
    }

    private Optional<ActiveApproval> effectiveApproval(PageCatalogApplicationService.LockedPageAction locked,
                                                       Long generation, Review row) {
        if (row == null || generation == null || !"APPROVED".equals(row.getDecision()) || !Objects.equals(generation, row.getRevision())
                || !Objects.equals(row.getActionId(), locked.action().id())
                || !Objects.equals(row.getPageId(), locked.page().id())
                || !Objects.equals(row.getProjectId(), locked.page().projectId())
                || !Objects.equals(row.getProjectCode(), locked.page().projectCode()) || !Objects.equals(row.getPageKey(), locked.page().pageKey())
                || !Objects.equals(row.getActionKey(), locked.action().actionKey())
                || !Objects.equals(row.getCatalogHash(), PageActionContractFingerprint.of(locked.action(), locked.page(), objectMapper))
                || !validVersion(row.getImplementationVersion())
                || !StringUtils.hasText(row.getTargetAlias()) || row.getTargetAlias().trim().length() < 2
                || row.getEffect() == null || !Set.of("PAGE_LOCAL_DRAFT", "PAGE_READ", "PERSISTENT").contains(row.getEffect())) return Optional.empty();
        try {
            var raw = objectMapper.readTree(row.getFieldLabelsJson());
            if (raw == null || !raw.isObject()) return Optional.empty();
            Map<String, String> labels = new LinkedHashMap<>();
            var entries = raw.fields();
            while (entries.hasNext()) {
                var entry = entries.next();
                if (!entry.getValue().isTextual()) return Optional.empty();
                labels.put(entry.getKey(), entry.getValue().textValue());
            }
            validateFieldLabels(locked.action().inputSchema(), labels, row.getEffect());
        } catch (Exception invalid) { return Optional.empty(); }
        return Optional.of(view(row, locked, true));
    }

    static boolean readable(com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.ActionView action,
                            com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.PageView page) {
        var schema = action.inputSchema();
        return Boolean.FALSE.equals(PageActionRiskFloor.requiresConfirmation(action.riskLevel()))
                && TrustedPageDraftInputContract.staticRoute(page.routePattern())
                && schema != null && "object".equals(schema.path("type").asText())
                && (com.enterprise.ai.common.page.ReviewedPageReadInput.validSchema(schema)
                    || ((!schema.has("properties") || (schema.path("properties").isObject() && schema.path("properties").isEmpty()))
                        && (!schema.has("required") || (schema.path("required").isArray() && schema.path("required").isEmpty()))
                        && (!schema.has("additionalProperties") || (schema.path("additionalProperties").isBoolean()
                            && !schema.path("additionalProperties").booleanValue()))
                        && schema.path("minProperties").asInt(0) == 0));
    }

    private Map<String, String> validateFieldLabels(com.fasterxml.jackson.databind.JsonNode schema,
                                                     Map<String, String> labels, String effect) {
        if (schema == null || !schema.isObject() || !"object".equals(schema.path("type").asText()) || labels == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "an object input schema and field labels are required");
        var properties = schema.get("properties");
        if (properties != null && !properties.isObject())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "input schema properties must be an object");
        var keys = new java.util.LinkedHashSet<String>();
        if (properties != null) properties.fieldNames().forEachRemaining(keys::add);
        if (keys.size() > 100 || ("PAGE_LOCAL_DRAFT".equals(effect) && keys.isEmpty()) || !keys.equals(labels.keySet()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "field labels must cover all input fields exactly");
        var result = new LinkedHashMap<String, String>();
        var normalized = new ArrayList<String>();
        for (String key : keys) {
            var field = properties.get(key);
            if (field == null || !field.isObject() || !Set.of("string", "number", "integer", "boolean").contains(field.path("type").asText()))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "only scalar input fields are supported");
            String raw = labels.get(key);
            if (!StringUtils.hasText(raw) || containsControl(raw))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "each field needs a readable label");
            String label = raw.trim();
            if (label.length() < 2 || label.length() > 40)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "field labels must be 2 to 40 characters");
            String canonical = java.text.Normalizer.normalize(label, java.text.Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
            if (normalized.stream().anyMatch(other -> other.contains(canonical) || canonical.contains(other)))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "field labels must not overlap");
            normalized.add(canonical);
            result.put(key, label);
        }
        return result;
    }
    /** Also called before creating a draft so older reviews cannot bypass newer constraints. */
    static void validateTrustedDraft(String project, String page, String action, String title, String route,
                                     String implementationVersion, String targetAlias, com.fasterxml.jackson.databind.JsonNode schema) {
        if (!TrustedPageDraftInputContract.literal(project) || !TrustedPageDraftInputContract.literal(page)
                || !TrustedPageDraftInputContract.literal(action) || !TrustedPageDraftInputContract.literal(title)
                || !TrustedPageDraftInputContract.literal(implementationVersion) || !TrustedPageDraftInputContract.literal(targetAlias)
                || !TrustedPageDraftInputContract.staticRoute(route) || !TrustedPageDraftInputContract.validSchema(schema)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "page draft requires a static route and supported scalar input schema with simple field names");
        }
    }
    private static boolean containsControl(String value) {
        return value != null && value.codePoints().anyMatch(Character::isISOControl);
    }
    private static boolean validVersion(String value) {
        return StringUtils.hasText(value) && value.trim().length() <= 160 && !containsControl(value);
    }

    private PageCatalogApplicationService.LockedPageAction locked(String project, String page, String action) {
        return catalog.findActiveActionAndPageForUpdate(project, page, action)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "active page action not found"));
    }
    private Review newRecord(PlatformAuthenticatedSession actor,
            PageCatalogApplicationService.LockedPageAction locked, long revision, String decision) {
        return Review.builder().actionId(locked.action().id()).pageId(locked.page().id())
                .projectId(locked.page().projectId()).projectCode(locked.page().projectCode())
                .pageKey(locked.page().pageKey()).actionKey(locked.action().actionKey())
                .revision(revision).decision(decision).actorUserId(actor.user().getId())
                .actorSessionId(actor.sessionId()).createdAt(LocalDateTime.now()).build();
    }
    private static void requirePublisher(PlatformAuthenticatedSession actor, String projectCode) {
        if (actor == null || actor.user() == null || actor.user().getId() == null || !StringUtils.hasText(actor.sessionId()))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "live platform session is required");
        if (!StringUtils.hasText(projectCode)
                || !actor.hasResourcePermission(PlatformPermissions.WORKFLOW_PUBLISH, "PROJECT", null, projectCode)
                || !actor.hasResourcePermission(PlatformPermissions.EMBED_MANAGE, "PROJECT", null, projectCode))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "project publish and embed management permissions are required");
    }
    private ActiveApproval view(Review row, PageCatalogApplicationService.LockedPageAction locked, boolean active) {
        Map<String, String> labels;
        try { labels = objectMapper.readValue(row.getFieldLabelsJson(), new com.fasterxml.jackson.core.type.TypeReference<>() { }); }
        catch (Exception invalid) { throw new IllegalStateException("review field labels are unavailable", invalid); }
        return new ActiveApproval(row.getId(), row.getRevision(), row.getEffect(), row.getCatalogHash(),
                row.getImplementationVersion(), row.getTargetAlias(), row.getProjectCode(), row.getPageKey(),
                row.getActionKey(), row.getPageId(), row.getActionId(), locked.page().routePattern(),
                locked.action().title(), locked.action().description(), active, locked.action().inputSchema(), labels);
    }
    public record ReviewCommand(String effect, String expectedCatalogHash, String implementationVersion,
                                String targetAlias, Long expectedRevision, boolean responsibilityAccepted,
                                Map<String, String> fieldLabels) { }
    public record RevokeCommand(Long expectedApprovalId, Long expectedRevision, String expectedCatalogHash) { }
    public record ContractPreview(Long pageId, Long actionId, String projectCode, String pageKey, String actionKey,
            String routePattern, String actionTitle, String actionDescription, String implementationVersion,
            com.fasterxml.jackson.databind.JsonNode inputSchema, String riskLevel, boolean confirmRequired,
            String catalogHash, long currentRevision, ActiveApproval approval, boolean readReviewSupported) { }
    public record ActiveApproval(Long approvalId, long revision, String effect, String catalogHash,
            String implementationVersion, String targetAlias, String projectCode, String pageKey, String actionKey,
            Long pageId, Long actionId, String routePattern, String actionTitle, String actionDescription, boolean active,
            com.fasterxml.jackson.databind.JsonNode inputSchema, Map<String, String> fieldLabels) { }
}
