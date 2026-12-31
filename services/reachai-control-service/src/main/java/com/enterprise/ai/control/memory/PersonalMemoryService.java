package com.enterprise.ai.control.memory;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Control-owned long-term memory. A memory belongs to one person and is shared by every Agent and AI
 * tool that reads personal memory. It lives in the personal layer or one project's layer, inside one of
 * the owner's groups; each row records where it came from. The owner manages it by adding, editing and
 * deleting; nothing else is logged about it.
 */
@Service
public class PersonalMemoryService {

    public static final String SOURCE_MANUAL = "MANUAL";
    public static final String SOURCE_CONVERSATION = "CONVERSATION";
    public static final String SOURCE_AI_TOOL = "AI_TOOL";
    public static final String ERASE_ALL_CONFIRMATION = "ERASE_ALL_PERSONAL_MEMORIES";

    static final Set<String> ALLOWED_TYPES = Set.of("FACT", "PREFERENCE", "RULE", "NOTE");
    private static final Set<String> SOURCES = Set.of(SOURCE_MANUAL, SOURCE_CONVERSATION, SOURCE_AI_TOOL);
    private static final Set<String> PREFERENCE_KEYS = Set.of(
            semanticSourceRef("response-detail"),
            semanticSourceRef("response-language"));
    private static final int MAX_TITLE_CHARS = 256;
    private static final List<String> ERASE_ALL_RETAINED_DOMAINS = List.of(
            "RUNTIME_SESSION",
            "RUNOPS_TRACE_INTERACTION",
            "BUSINESS_SOURCE_SYSTEM",
            "BACKUP_EXPIRY_AND_RESTORE");

    private final PersonalMemoryMapper memoryMapper;
    private final PersonalMemoryGroupService groupService;
    private final ObjectMapper objectMapper;
    private final PersonalMemoryIndexOutboxService indexOutboxService;
    private final PersonalMemoryKnowledgeQueryClient knowledgeQueryClient;
    private final PersonalMemoryRetrievalTelemetry retrievalTelemetry;
    private final int maxActivePerOwner;
    private final PersonalMemoryWriteGuard guard;
    private PersonalInputDefaultStore defaults;
    private PersonalMemorySettingsService settings;

    @Autowired
    void useSettings(PersonalMemorySettingsService settings) {
        this.settings = settings;
    }

    @Autowired
    void useDefaults(PersonalInputDefaultStore defaults) {
        this.defaults = defaults;
    }

    public PersonalMemoryService(PersonalMemoryMapper memoryMapper,
                                 PersonalMemoryGroupService groupService,
                                 ObjectMapper objectMapper,
                                 PersonalMemoryWriteGuard guard,
                                 PersonalMemoryIndexOutboxService indexOutboxService,
                                 PersonalMemoryKnowledgeQueryClient knowledgeQueryClient,
                                 PersonalMemoryRetrievalTelemetry retrievalTelemetry,
                                 @Value("${reachai.context.personal-memory.max-active-items-per-owner:1000}")
                                 int maxActivePerOwner) {
        if (maxActivePerOwner < 1 || maxActivePerOwner > 100_000) {
            throw new IllegalArgumentException(
                    "personal memory max-active-items-per-owner must be between 1 and 100000");
        }
        this.guard = Objects.requireNonNull(guard, "personal memory write guard");
        this.memoryMapper = memoryMapper;
        this.groupService = groupService;
        this.objectMapper = objectMapper;
        this.indexOutboxService = indexOutboxService;
        this.knowledgeQueryClient = knowledgeQueryClient;
        this.retrievalTelemetry = retrievalTelemetry;
        this.maxActivePerOwner = maxActivePerOwner;
    }

    /** Blank lists all owned records. "project" combines authorized projects; "project:<code>" selects one. */
    @Transactional(readOnly = true)
    public MemoryPage list(PersonalMemoryPrincipal principal, String scope, Long groupId, String agentId,
                           String keyword, Integer limit, Integer offset) {
        return listScoped(principal, scope, groupId, agentId, keyword, limit, offset, false);
    }

    /** A shared view excludes any row whose project metadata contradicts the personal layer. */
    @Transactional(readOnly = true)
    public MemoryPage listPersonalForSharing(PersonalMemoryPrincipal principal, String keyword, Integer limit, Integer offset) {
        return listScoped(principal, PersonalMemoryScope.PERSONAL_KEY, null, null, keyword, limit, offset, true);
    }

    private MemoryPage listScoped(PersonalMemoryPrincipal principal, String scope, Long groupId, String agentId,
                                  String keyword, Integer limit, Integer offset, boolean strictPersonal) {
        int boundedLimit = Math.max(1, Math.min(limit == null ? 50 : limit, 200));
        int boundedOffset = Math.max(0, offset == null ? 0 : offset);
        boolean projectsOnly = "project".equalsIgnoreCase(trim(scope));
        PersonalMemoryScope layer = projectsOnly ? null : PersonalMemoryScope.parseFilter(scope);
        String word = trim(keyword);
        var query = active(principal, LocalDateTime.now())
                .apply(strictPersonal || projectsOnly, VALID_SCOPE)
                .isNotNull(projectsOnly, PersonalMemoryEntity::getProjectCode)
                .eq(layer != null, PersonalMemoryEntity::getScopeKey, layer == null ? null : layer.key())
                .isNull(strictPersonal, PersonalMemoryEntity::getProjectCode)
                .eq(groupId != null, PersonalMemoryEntity::getGroupId, groupId)
                .eq(StringUtils.hasText(agentId), PersonalMemoryEntity::getSourceAgentId, trim(agentId))
                .and(word != null, q -> q.like(PersonalMemoryEntity::getTitle, word)
                        .or().like(PersonalMemoryEntity::getContent, word));
        if (projectsOnly) {
            // Enforce project visibility and group ownership before counting and paging.
            var visible = groupService.visibleProjects(principal);
            var codes = memoryMapper.selectList(query.clone().select(PersonalMemoryEntity::getProjectCode)
                            .groupBy(PersonalMemoryEntity::getProjectCode))
                    .stream().map(PersonalMemoryEntity::getProjectCode).filter(visible).toList();
            if (codes.isEmpty()) return new MemoryPage(List.of(), 0L, boundedLimit, boundedOffset);
            query.in(PersonalMemoryEntity::getProjectCode, codes);
        }
        long total = memoryMapper.selectCount(query);
        query.orderByDesc(PersonalMemoryEntity::getUpdatedAt).orderByDesc(PersonalMemoryEntity::getId);
        Map<Long, PersonalMemoryGroupEntity> groups = groupService.groupsById(principal);
        List<MemoryView> items = memoryMapper.selectList(query.last("LIMIT " + boundedLimit + " OFFSET " + boundedOffset))
                .stream().map(memory -> view(memory, groups)).toList();
        return new MemoryPage(items, total, boundedLimit, boundedOffset);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RememberResult remember(PersonalMemoryPrincipal principal, RememberCommand command) {
        if (command == null) {
            throw badRequest("personal memory command is required");
        }
        String content = PersonalMemoryContentPolicy.validate(command.content());
        if (StringUtils.hasText(command.type())) validatedType(command.type());
        String defaultKind = command.defaultGroupKind();
        if (defaultKind != null && (command.groupId() != null
                || !Set.of(PersonalMemoryGroupService.KIND_PREFERENCE, PersonalMemoryGroupService.KIND_NOTE).contains(defaultKind))) {
            throw badRequest("请指定已有分组，或选择默认的偏好或笔记分组");
        }
        String title = safeTitle(command.title());
        String tagData = tags(command.tags());
        LocalDateTime expires = parseDate(command.expiresAt());
        String semanticKey = bounded(command.semanticKey(), 128, "semanticKey");
        if (SOURCE_MANUAL.equals(command.source())) semanticKey = PersonalMemoryIntent.preferenceKey(command.type(),content);
        String semantic = semanticKey == null ? null : semanticSourceRef(semanticKey);
        if (semantic != null && !PREFERENCE_KEYS.contains(semantic)) {
            throw badRequest("unsupported personal memory semantic key");
        }
        String clientRequestId = bounded(command.clientRequestId(), 128, "clientRequestId");
        String source = command.source() == null ? SOURCE_MANUAL : command.source();
        if (!SOURCES.contains(source)) {
            throw badRequest("unsupported personal memory source");
        }
        String memoryKey = clientRequestId == null
                ? "pm-" + UUID.randomUUID().toString().replace("-", "")
                : "pm-" + sha256(scopedRequestKey(principal, clientRequestId));
        long generation = guard.lock(principal);
        if (settings != null && !SOURCE_MANUAL.equals(source)) {
            var policy = settings.get(principal);
            if (!policy.writeEnabled() || (semantic != null && !policy.readEnabled())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前记忆设置不允许此操作");
            }
        }
        String request = clientRequestId == null ? null : "request:" + sha256(scopedRequestKey(principal, clientRequestId));
        String contentHash = contentHash(content);
        String digest = request == null ? null : fingerprint(request, command.groupId(), command.projectCode(),
                command.type(), title, content, semantic, tagData, expires, source, command.agentId(), command.sessionId());
        if (digest != null && defaultKind != null) digest = fingerprint(digest, defaultKind);
        if (request != null) {
            var receipt = guard.lookup(request, generation);
            if (receipt != null) {
                var replay = memoryMapper.selectByIdForUpdate(receipt.id());
                if (replay == null || !owns(replay, principal) || expired(replay)
                        || !receipt.digest().equals(fingerprint(digest, revision(replay)))) {
                    throw PersonalMemoryWriteGuard.staleRequest();
                }
                requireUsableGroup(principal, replay);
                return new RememberResult(view(replay), false, true, false);
            }
            // An expired receipt cannot prove the payload of a retried request.
            if (byKey(memoryKey) != null) throw PersonalMemoryWriteGuard.staleRequest();
        }

        PersonalMemoryGroupEntity group = groupService.target(principal,
                PersonalMemoryScope.of(command.projectCode()), command.groupId(),
                defaultKind == null ? command.type() : defaultKind);
        PersonalMemoryScope scope = verifiedGroupScope(principal, group);
        if ((command.groupId() == null || command.projectCode() != null)
                && !PersonalMemoryScope.of(command.projectCode()).equals(scope)) {
            throw badRequest("memory group is outside the requested scope");
        }
        if (SOURCE_MANUAL.equals(source)) groupService.requireVisibleProject(principal, scope.projectCode());
        String type = PersonalMemoryGroupService.typeFor(group.getKind(), command.type());
        PersonalMemoryEntity existing = semantic == null ? null : activeOrDelete(principal,
                memoryMapper.selectOne(inLayer(principal, scope)
                        .eq(PersonalMemoryEntity::getSemanticKey, semantic).last("LIMIT 1 FOR UPDATE")));
        PersonalMemoryEntity duplicate = activeOrDelete(principal, byContent(principal, scope, contentHash));
        if (existing != null) {
            if (duplicate != null && !duplicate.getId().equals(existing.getId())) throw conflict();
            if (Objects.equals(existing.getContent(), content))
                return rememberResult(request, generation, digest, existing, false);
            // A recognized preference alone cannot authorize overwriting an earlier choice.
            return new RememberResult(view(existing), false, false, true);
        }
        if (duplicate != null) {
            if (semantic != null && !semantic.equals(duplicate.getSemanticKey())) throw conflict();
            return rememberResult(request, generation, digest, duplicate, false);
        }
        ensureQuota(principal);
        LocalDateTime now = LocalDateTime.now();
        PersonalMemoryEntity entity = new PersonalMemoryEntity();
        entity.setMemoryKey(memoryKey);
        entity.setRevisionKey(UUID.randomUUID().toString());
        entity.setTenantId(principal.tenantId());
        entity.setOwnerId(principal.runtimeUserId());
        entity.setOwnerDomain(principal.ownerDomain());
        entity.setScopeKey(scope.key());
        entity.setProjectCode(scope.projectCode());
        entity.setGroupId(group.getId());
        entity.setMemoryType(type);
        entity.setTitle(title);
        entity.setContent(content);
        entity.setContentSha256(contentHash);
        entity.setSemanticKey(semantic);
        entity.setTagsJson(tagData);
        entity.setSourceType(source);
        entity.setSourceAgentId(trim(command.agentId()));
        entity.setSourceSessionId(trim(command.sessionId()));
        entity.setExpiresAt(expires);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        try {
            if (memoryMapper.insert(entity) != 1 || entity.getId() == null) throw PersonalMemoryWriteGuard.staleRequest();
        } catch (DuplicateKeyException race) {
            throw conflict();
        }
        return rememberResult(request, generation, digest, persisted(principal, entity), true);
    }

    private RememberResult rememberResult(String key, long generation, String digest, PersonalMemoryEntity row,
                                          boolean created) {
        if (key != null) guard.record(key, generation, row.getId(), fingerprint(digest, revision(row)));
        return new RememberResult(view(row), created, !created, false);
    }

    private PersonalMemoryEntity activeOrDelete(PersonalMemoryPrincipal owner, PersonalMemoryEntity row) {
        if (row == null) return null;
        requireOwner(row, owner, HttpStatus.CONFLICT);
        requireUsableGroup(owner, row);
        if (!expired(row)) return row;
        delete(owner, row, null);
        return null;
    }

    MemoryView currentPreference(PersonalMemoryPrincipal principal, String project, String type, String text) {
        String key = PersonalMemoryIntent.preferenceKey(type,text);
        if (key == null) return null;
        var existing = memoryMapper.selectOne(inLayer(principal, PersonalMemoryScope.of(project))
                .eq(PersonalMemoryEntity::getSemanticKey, semanticSourceRef(key)).last("LIMIT 1 FOR UPDATE"));
        if (existing == null || expired(existing)) return null;
        requireUsableGroup(principal,existing);
        return view(existing);
    }

    public void ensureQuota(PersonalMemoryPrincipal principal) {
        long active = memoryMapper.selectCount(active(principal, LocalDateTime.now()));
        if (defaults != null) active += defaults.countActive(principal);
        if (active >= maxActivePerOwner) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "personal memory active item quota exceeded");
        }
    }

    @Transactional(readOnly = true)
    public MemoryView get(PersonalMemoryPrincipal principal, Long id) {
        return view(requireOwned(principal, id, false));
    }

    /** Internal ownership probe for choosing a deletion path; never grants access on its own. */
    @Transactional(readOnly = true)
    public boolean isOwnedBy(PersonalMemoryPrincipal principal, Long id) {
        PersonalMemoryEntity memory = id == null ? null : memoryMapper.selectById(id);
        return memory != null && owns(memory, principal);
    }

    /** Group changes only refile the item. A type change must be explicit. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public MemoryView update(PersonalMemoryPrincipal principal, Long id, UpdateCommand command) {
        return updateChecked(principal, id, command, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public MemoryView updateInProjects(PersonalMemoryPrincipal principal, Long id, UpdateCommand command,
                                       Set<String> allowedProjects) {
        requireConversationMutation(principal);
        return updateChecked(principal, id, command, allowedProjects == null ? Set.of() : allowedProjects);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public MemoryView updatePersonalOnly(PersonalMemoryPrincipal principal, Long id, UpdateCommand command) {
        if (command == null || command.groupId() != null) throw badRequest("shared memory cannot be moved to another group");
        return updateChecked(principal, id, command, Set.of());
    }

    private MemoryView updateChecked(PersonalMemoryPrincipal principal, Long id, UpdateCommand command,
                                     Set<String> allowedProjects) {
        if (command == null) throw badRequest("personal memory update is required");
        guard.lock(principal);
        PersonalMemoryGroupEntity target = command.groupId() == null ? null :
                groupService.target(principal, PersonalMemoryScope.PERSONAL, command.groupId(), null);
        PersonalMemoryEntity memory = requireOwned(principal, id, true);
        requireAllowed(principal, memory, allowedProjects);
        checkRevision(command.expectedRevision(), memory);
        if (allowedProjects == null) groupService.requireVisibleProject(principal, memory.getProjectCode());
        if (command.type() != null) memory.setMemoryType(validatedType(command.type()));
        if (target != null && !command.groupId().equals(memory.getGroupId())) {
            PersonalMemoryScope scope = verifiedGroupScope(principal, target);
            if (allowedProjects == null) groupService.requireVisibleProject(principal, scope.projectCode());
            if (allowedProjects != null && !scope.personal() && !allowedProjects.contains(scope.projectCode())) {
                throw notFound();
            }
            memory.setGroupId(target.getId());
            memory.setScopeKey(scope.key());
            memory.setProjectCode(scope.projectCode());
        }
        if (command.title() != null) memory.setTitle(safeTitle(command.title()));
        if (command.content() != null) {
            memory.setContent(PersonalMemoryContentPolicy.validate(command.content()));
            memory.setContentSha256(contentHash(memory.getContent()));
        }
        if (command.type() != null || command.content() != null) {
            String oldKey = memory.getSemanticKey();
            if (oldKey == null || oldKey.equals(semanticSourceRef("response-language"))
                    || oldKey.equals(semanticSourceRef("response-detail"))) {
                String key = PersonalMemoryIntent.preferenceKey(memory.getMemoryType(),memory.getContent());
                memory.setSemanticKey(key == null ? null : semanticSourceRef(key));
            }
        }
        if (command.tags() != null) memory.setTagsJson(tags(command.tags()));
        if (command.expiresAt() != null) memory.setExpiresAt(parseDate(command.expiresAt()));
        return view(updateOrConflict(principal, memory));
    }

    private void requireConversationMutation(PersonalMemoryPrincipal owner) {
        guard.lock(owner);
        if (settings != null) {
            var current = settings.get(owner);
            if (!current.writeEnabled() || !current.readEnabled())
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前记忆设置不允许此操作");
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ForgetView forgetFromConversation(PersonalMemoryPrincipal principal, Long id, Set<String> projects, String revision) {
        requireConversationMutation(principal);
        return forgetInProjects(principal,id,projects,revision);
    }

    /** Owners can remove even inconsistent historical records without exposing them to assistants. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ForgetView forget(PersonalMemoryPrincipal principal, Long id, String expectedRevision) {
        guard.lock(principal);
        PersonalMemoryEntity memory = requireOwned(principal, id, true);
        checkRevision(expectedRevision, memory);
        delete(principal, memory, null);
        return new ForgetView(id, LocalDateTime.now());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ForgetView forgetInProjects(PersonalMemoryPrincipal principal, Long id, Set<String> allowedProjects,
                                       String expectedRevision) {
        guard.lock(principal);
        PersonalMemoryEntity memory = requireOwned(principal, id, true);
        requireAllowed(principal, memory, allowedProjects == null ? Set.of() : allowedProjects);
        checkRevision(expectedRevision, memory);
        delete(principal, memory, null);
        return new ForgetView(id, LocalDateTime.now());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ErasePreview erasePreview(PersonalMemoryPrincipal principal) {
        long generation = guard.lock(principal);
        return preview(principal, generation, memoryMapper.selectOwnedForUpdate(principal.tenantId(),
                principal.runtimeUserId(), principal.ownerDomain()));
    }

    private ErasePreview preview(PersonalMemoryPrincipal owner, long generation, List<PersonalMemoryEntity> rows) {
        var groups = groupService.groupsById(owner);
        var values = defaults == null ? List.<PersonalInputDefaultStore.Item>of() : defaults.list(owner);
        StringBuilder state = new StringBuilder(PersonalMemoryWriteGuard.ownerKey(owner)).append('/').append(generation);
        rows.forEach(row -> state.append("/m").append(row.getId()).append('=').append(revision(row)));
        groups.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> state.append("/g")
                .append(entry.getKey()).append('=').append(PersonalMemoryGroupService.revision(entry.getValue())));
        values.stream().sorted(Comparator.comparingLong(PersonalInputDefaultStore.Item::id)).forEach(item ->
                state.append("/d").append(item.id()).append('=').append(item.revision()));
        return new ErasePreview(sha256(state.toString()), rows.size() + values.size(), groups.size(), values.size());
    }

    /**
     * Erases the owner's whole Control personal-memory domain, groups included. Runtime sessions,
     * business source systems, RunOps and backups are separate domains with their own owners.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public EraseAllView eraseAll(PersonalMemoryPrincipal principal, EraseAllCommand command) {
        return eraseAll(principal, command, null);
    }

    /** Entry point for the durable cross-domain erasure workflow. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public EraseAllView eraseAll(PersonalMemoryPrincipal principal, EraseAllCommand command, String correlationId) {
        if (command == null || !ERASE_ALL_CONFIRMATION.equals(command.confirmation())) {
            throw badRequest("explicit personal memory erase-all confirmation is required");
        }
        LocalDateTime now = LocalDateTime.now();
        long generation = guard.lock(principal);
        List<PersonalMemoryEntity> memories =
                memoryMapper.selectOwnedForUpdate(principal.tenantId(), principal.runtimeUserId(), principal.ownerDomain());
        if ((correlationId == null && command.expectedRevision() == null)
                || (command.expectedRevision() != null
                && !command.expectedRevision().equals(preview(principal, generation, memories).revision()))) {
            throw PersonalMemoryWriteGuard.staleRequest();
        }
        guard.advance(principal);
        int defaultCount = defaults == null ? 0 : defaults.deleteAll(principal);
        for (PersonalMemoryEntity memory : memories) {
            removeRow(principal, memory, correlationId);
        }
        int groupsErased = groupService.deleteAll(principal);
        return new EraseAllView("CONTROL_PERSONAL_MEMORY_ERASED", memories.size() + defaultCount, groupsErased, now,
                memories.isEmpty() && defaultCount == 0 && groupsErased == 0, ERASE_ALL_RETAINED_DOMAINS);
    }

    /** Prevent account-wide erasure from silently omitting business-scoped records or groups. */
    @Transactional(readOnly = true)
    public boolean hasScopedOwnerData(String tenantId, String userId) {
        return memoryMapper.selectCount(Wrappers.<PersonalMemoryEntity>lambdaQuery()
                .eq(PersonalMemoryEntity::getTenantId, tenantId)
                .eq(PersonalMemoryEntity::getOwnerId, userId)
                .ne(PersonalMemoryEntity::getOwnerDomain, PersonalMemoryPrincipal.PLATFORM_DOMAIN)) > 0
                || groupService.hasScopedOwnerGroups(tenantId, userId)
                || defaults != null && defaults.hasScopedOwnerData(tenantId, userId);
    }

    /** Deletes memories whose expires_at has passed. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public int expireDue(int requestedBatchSize) {
        int batchSize = Math.max(1, Math.min(requestedBatchSize, 500));
        LocalDateTime now = LocalDateTime.now();
        List<PersonalMemoryEntity> due = memoryMapper.selectList(Wrappers.<PersonalMemoryEntity>lambdaQuery()
                .isNotNull(PersonalMemoryEntity::getExpiresAt)
                .le(PersonalMemoryEntity::getExpiresAt, now)
                .orderByAsc(PersonalMemoryEntity::getExpiresAt)
                .orderByAsc(PersonalMemoryEntity::getId)
                .last("LIMIT " + batchSize));
        int expired = 0;
        // Lifecycle batches acquire owner locks in a stable order, just like linked mutations.
        for (PersonalMemoryEntity candidate : due.stream().sorted(Comparator.comparing(candidate ->
                PersonalMemoryWriteGuard.ownerKey(ownerOf(candidate)))).toList()) {
            guard.lock(ownerOf(candidate));
            PersonalMemoryEntity memory = memoryMapper.selectByIdForUpdate(candidate.getId());
            if (memory == null || memory.getExpiresAt() == null || memory.getExpiresAt().isAfter(now)) continue;
            PersonalMemoryPrincipal owner = new PersonalMemoryPrincipal(
                    memory.getTenantId(), memory.getOwnerId(), null, null, null, memory.getOwnerDomain());
            delete(owner, memory, null);
            expired++;
        }
        guard.purgeExpired(batchSize);
        if (defaults != null) expired += defaults.expireDue(batchSize);
        return expired;
    }

    @Transactional(readOnly = true)
    public QueryResult query(PersonalMemoryPrincipal principal, QueryCommand command) {
        return queryWithin(principal,command,false);
    }

    @Transactional(readOnly = true)
    public QueryResult queryProjectOnly(PersonalMemoryPrincipal principal, QueryCommand command) {
        if (command == null || !StringUtils.hasText(command.projectCode())) throw badRequest("project is required");
        return queryWithin(principal,command,true);
    }

    private QueryResult queryWithin(PersonalMemoryPrincipal principal, QueryCommand command, boolean projectOnly) {
        if (command == null) throw badRequest("personal memory query is required");
        var plan = new PersonalMemoryLocalRecall(command);
        var source = candidates(principal,command,projectOnly,plan);
        var results = plan.select(source.hits().stream().map(hit ->
                new PersonalMemorySharedQueryService.SharedHit(principal,null,hit)).toList(),source.truncated(),false);
        return new QueryResult(results.hits().stream().map(PersonalMemorySharedQueryService.SharedHit::hit).toList(),
                source.candidateCount(),results.usedChars(),plan.maxChars,results.truncated());
    }

    // Internal candidates retain full values until conflicts and the cross-source budget have been resolved.
    @Transactional(readOnly = true)
    QueryResult queryCandidates(PersonalMemoryPrincipal owner, QueryCommand command, PersonalMemoryLocalRecall plan) {
        return candidates(owner,command,false,plan);
    }

    private QueryResult candidates(PersonalMemoryPrincipal principal, QueryCommand command, boolean projectOnly,
                                   PersonalMemoryLocalRecall plan) {
        int topK = plan.topK;
        int maxChars = plan.maxChars;
        Set<String> types = validatedTypes(command.types());
        String project = PersonalMemoryScope.of(command.projectCode()).projectCode();
        List<String> layers = projectOnly ? List.of(PersonalMemoryScope.of(project).key()) : recallLayers(project);
        LocalDateTime now = LocalDateTime.now();
        int limit = Math.min(1000,Math.max(500,maxActivePerOwner));
        var rows = memoryMapper.selectList(recallable(principal,types,layers,now)
                .orderByDesc(PersonalMemoryEntity::getUpdatedAt,PersonalMemoryEntity::getId)
                .last("LIMIT " + (limit+1)));
        var unique = new LinkedHashMap<Long,PersonalMemoryEntity>();
        for (var row : rows) {
            if (owns(row,principal) && layers.contains(row.getScopeKey()) && valid(row,types,now))
                unique.putIfAbsent(row.getId(),row);
        }
        boolean truncated = unique.size() > limit;
        if (truncated) {
            unique.remove(rows.get(rows.size()-1).getId());
            // Only an oversized owner needs the extra query for older profile settings.
            for (var row : memoryMapper.selectList(recallable(principal,types,layers,now)
                    .in(PersonalMemoryEntity::getSemanticKey,PREFERENCE_KEYS).last("LIMIT 12"))) {
                if (owns(row,principal) && layers.contains(row.getScopeKey()) && valid(row,types,now))
                    unique.putIfAbsent(row.getId(),row);
            }
        }
        Set<String> overrides = new java.util.HashSet<>();
        for (var row : unique.values()) {
            if (row.getProjectCode() != null && row.getSemanticKey() != null) overrides.add(row.getSemanticKey());
        }
        List<PersonalMemoryEntity> candidates = unique.values().stream()
                .filter(row -> row.getProjectCode() != null || !overrides.contains(row.getSemanticKey())).toList();
        var knowledgeAttempt = knowledgeQueryClient == null ? null :
                knowledgeQueryClient.queryScoped(principal,command,candidates,topK * 3);
        if (knowledgeAttempt == null) knowledgeAttempt = PersonalMemoryKnowledgeQueryClient.QueryAttempt.off();
        Set<Long> projected = knowledgeAttempt.successful() && knowledgeAttempt.mode().affectsRanking()
                ? Set.copyOf(knowledgeAttempt.ids()) : Set.of();
        var hits = new ArrayList<QueryHit>();
        for (var row : candidates) {
            addCandidate(plan,hits,row,projected.contains(row.getId()));
        }
        hits.sort(Comparator.comparingDouble(QueryHit::score).reversed());
        if (knowledgeQueryClient != null && retrievalTelemetry != null) {
            knowledgeQueryClient.record(retrievalTelemetry,knowledgeAttempt,hits.stream().filter(h -> h.score()>0)
                    .map(QueryHit::id).limit(topK).toList(),unique.keySet(),topK);
        }
        return new QueryResult(List.copyOf(hits),unique.size(),0,maxChars,truncated);
    }

    private static boolean valid(PersonalMemoryEntity row, Set<String> types, LocalDateTime now) {
        return row.getId() != null && StringUtils.hasText(row.getContent())
                && row.getMemoryType() != null && ALLOWED_TYPES.contains(row.getMemoryType())
                && (types.isEmpty() || types.contains(row.getMemoryType()))
                && (row.getExpiresAt() == null || row.getExpiresAt().isAfter(now))
                && (row.getProjectCode() == null ? "personal" : "project:" + row.getProjectCode()).equals(row.getScopeKey());
    }

    private void addCandidate(PersonalMemoryLocalRecall plan, List<QueryHit> hits,
                              PersonalMemoryEntity row, boolean projected) {
        double score = plan.score(row,readTags(row.getTagsJson()),projected);
        // A non-matching owner slot still prevents a contradictory linked value winning by lexical overlap.
        if (score <= 0 && row.getSemanticKey() == null) return;
        hits.add(new QueryHit(row.getId(),row.getMemoryType(),row.getTitle(),row.getContent(),score,
                row.getUpdatedAt(),row.getProjectCode(),revision(row),row.getSemanticKey()));
    }

    /** Peer reads are canonical, personal-only and local. Never send the caller's query to each peer's index. */
    @Transactional(readOnly = true, timeout = 2)
    Map<PersonalMemoryPrincipal,List<QueryHit>> linkedCandidates(List<PersonalMemoryPrincipal> owners,
            QueryCommand command, PersonalMemoryLocalRecall plan) {
        if (owners.isEmpty() || owners.size() > 8) throw badRequest("invalid memory batch");
        Set<String> types = validatedTypes(command.types());
        var now = LocalDateTime.now();
        var query = Wrappers.<PersonalMemoryEntity>lambdaQuery().apply(VALID_SCOPE)
                .eq(PersonalMemoryEntity::getScopeKey,PersonalMemoryScope.PERSONAL_KEY)
                .isNull(PersonalMemoryEntity::getProjectCode)
                .in(!types.isEmpty(),PersonalMemoryEntity::getMemoryType,types)
                .and(q -> q.isNull(PersonalMemoryEntity::getExpiresAt).or().gt(PersonalMemoryEntity::getExpiresAt,now))
                .and(q -> {
                    for (var owner : owners) q.or(part -> part.eq(PersonalMemoryEntity::getTenantId,owner.tenantId())
                            .eq(PersonalMemoryEntity::getOwnerDomain,owner.ownerDomain())
                            .eq(PersonalMemoryEntity::getOwnerId,owner.runtimeUserId()));
                });
        // This only narrows the rows sent over JDBC. Java still checks ownership, exact identifiers
        // and relevance. Never lose semantic conflict blockers or escaped JSON labels.
        var terms = plan.peerTerms();
        if (!terms.isEmpty()) {
            query.and(q -> {
                q.isNotNull(PersonalMemoryEntity::getSemanticKey).or().apply("INSTR(tags_json, {0}) > 0", "\\u");
                for (String term : terms) {
                    q.or().apply("INSTR(LOWER(title), {0}) > 0 OR INSTR(LOWER(content), {0}) > 0 "
                            + "OR INSTR(LOWER(tags_json), {0}) > 0", term);
                }
            });
        }
        int bound = owners.size() * 1000;
        var rows = memoryMapper.selectList(query.last("LIMIT " + (bound+1)));
        if (rows.size() > bound) throw new IllegalStateException("Incomplete linked memory batch");
        var result = new LinkedHashMap<PersonalMemoryPrincipal,List<QueryHit>>();
        for (var owner : owners) result.put(owner,new ArrayList<>());
        for (var row : rows) {
            if (row.getProjectCode() != null || !valid(row,types,now)) continue;
            for (var owner : owners) {
                if (!owns(row,owner)) continue;
                addCandidate(plan,result.get(owner),row,false);
                break;
            }
        }
        return result;
    }

    @Transactional(readOnly = true)
    public ExportView export(PersonalMemoryPrincipal principal) {
        Map<Long, PersonalMemoryGroupEntity> groups = groupService.groupsById(principal);
        List<MemoryView> memories = memoryMapper.selectList(owned(principal)
                        .orderByAsc(PersonalMemoryEntity::getCreatedAt)
                        .orderByAsc(PersonalMemoryEntity::getId))
                .stream().map(memory -> view(memory, groups)).toList();
        var values = defaults == null ? List.<PersonalInputDefaultStore.Item>of() : defaults.list(principal);
        return new ExportView("reachai-personal-memory-v5",
                LocalDateTime.now(), principal.tenantId(), principal.runtimeUserId(), principal.ownerDomain(), memories, values);
    }

    /** The owner's memory in this layer with exactly this normalized content, if any. */
    PersonalMemoryEntity byContent(PersonalMemoryPrincipal principal, PersonalMemoryScope scope, String contentHash) {
        return memoryMapper.selectOne(inLayer(principal, scope)
                .eq(PersonalMemoryEntity::getContentSha256, contentHash).last("LIMIT 1 FOR UPDATE"));
    }

    private void delete(PersonalMemoryPrincipal principal, PersonalMemoryEntity memory, String correlationId) {
        guard.cancelPending(principal, memory.getId());
        removeRow(principal, memory, correlationId);
    }

    private void removeRow(PersonalMemoryPrincipal principal, PersonalMemoryEntity memory, String correlationId) {
        if (memoryMapper.deleteById(memory.getId()) != 1) throw PersonalMemoryWriteGuard.staleRequest();
        if (indexOutboxService != null) {
            indexOutboxService.enqueueDelete(principal, memory.getId(), correlationId);
        }
    }

    private static ResponseStatusException conflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "该范围已有相同内容或同一项设置，请刷新后选择要修改的记录");
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "personal memory not found");
    }

    private PersonalMemoryEntity updateOrConflict(PersonalMemoryPrincipal owner, PersonalMemoryEntity memory) {
        memory.setRevisionKey(UUID.randomUUID().toString());
        memory.setUpdatedAt(LocalDateTime.now());
        try {
            if (memoryMapper.updateById(memory) != 1) throw PersonalMemoryWriteGuard.staleRequest();
        } catch (DuplicateKeyException duplicate) {
            throw conflict();
        }
        return persisted(owner, memory);
    }

    private PersonalMemoryEntity persisted(PersonalMemoryPrincipal owner, PersonalMemoryEntity changed) {
        PersonalMemoryEntity row = requireOwned(owner, changed.getId(), true);
        requireUsableGroup(owner, row);
        if (!Objects.equals(row.getRevisionKey(), changed.getRevisionKey())
                || !Objects.equals(row.getScopeKey(), changed.getScopeKey())
                || !Objects.equals(row.getGroupId(), changed.getGroupId())) {
            throw PersonalMemoryWriteGuard.staleRequest();
        }
        if (!expired(row)) enqueueUpsert(owner, row);
        return row;
    }

    private static PersonalMemoryPrincipal ownerOf(PersonalMemoryEntity row) {
        return new PersonalMemoryPrincipal(row.getTenantId(), row.getOwnerId(), null, null, null, row.getOwnerDomain());
    }

    private static boolean expired(PersonalMemoryEntity row) {
        return row.getExpiresAt() != null && !row.getExpiresAt().isAfter(LocalDateTime.now());
    }

    private static PersonalMemoryScope verifiedGroupScope(PersonalMemoryPrincipal owner, PersonalMemoryGroupEntity group) {
        if (group == null || !owner.tenantId().equals(group.getTenantId())
                || !owner.ownerDomain().equals(group.getOwnerDomain())
                || !owner.runtimeUserId().equals(group.getOwnerId())) throw notFound();
        var scope = PersonalMemoryScope.of(group.getProjectCode());
        if (!scope.key().equals(group.getScopeKey()) || !Objects.equals(scope.projectCode(), group.getProjectCode())) {
            throw notFound();
        }
        return scope;
    }

    private void requireUsableGroup(PersonalMemoryPrincipal owner, PersonalMemoryEntity row) {
        var scope = PersonalMemoryScope.of(row.getProjectCode());
        if (!scope.key().equals(row.getScopeKey()) || !Objects.equals(scope.projectCode(), row.getProjectCode())) {
            throw notFound();
        }
        if (row.getGroupId() == null || !scope.equals(verifiedGroupScope(owner,
                groupService.groupsById(owner).get(row.getGroupId())))) throw notFound();
    }

    private void requireAllowed(PersonalMemoryPrincipal owner, PersonalMemoryEntity memory, Set<String> allowedProjects) {
        requireUsableGroup(owner, memory);
        if (expired(memory) || (allowedProjects != null && memory.getProjectCode() != null
                && !allowedProjects.contains(memory.getProjectCode()))) throw notFound();
    }

    private static void checkRevision(String expected, PersonalMemoryEntity memory) {
        if (!StringUtils.hasText(expected) || !expected.equals(revision(memory))) throw PersonalMemoryWriteGuard.staleRequest();
    }

    private static String revision(PersonalMemoryEntity row) {
        if (!StringUtils.hasText(row.getRevisionKey())) throw PersonalMemoryWriteGuard.staleRequest();
        return row.getRevisionKey();
    }

    private static String fingerprint(Object... values) {
        StringBuilder text = new StringBuilder();
        for (Object value : values) text.append(value == null ? "-1:" : framed(value.toString()));
        return sha256(text.toString());
    }

    private PersonalMemoryEntity requireOwned(PersonalMemoryPrincipal principal, Long id, boolean forUpdate) {
        PersonalMemoryEntity memory = id == null ? null
                : forUpdate ? memoryMapper.selectByIdForUpdate(id) : memoryMapper.selectById(id);
        if (memory == null || !owns(memory, principal)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "personal memory not found");
        }
        return memory;
    }

    private static void requireOwner(PersonalMemoryEntity memory, PersonalMemoryPrincipal principal,
                                     HttpStatus status) {
        if (!owns(memory, principal)) {
            throw new ResponseStatusException(status, "idempotency key belongs to another memory");
        }
    }

    private static boolean owns(PersonalMemoryEntity memory, PersonalMemoryPrincipal principal) {
        return principal.tenantId().equals(memory.getTenantId())
                && principal.runtimeUserId().equals(memory.getOwnerId())
                && principal.ownerDomain().equals(memory.getOwnerDomain());
    }

    private PersonalMemoryEntity byKey(String memoryKey) {
        return memoryMapper.selectOne(Wrappers.<PersonalMemoryEntity>lambdaQuery()
                .eq(PersonalMemoryEntity::getMemoryKey, memoryKey).last("LIMIT 1"));
    }

    // Shared and automatic reads require an existing group in this owner and scope.
    private static final String VALID_SCOPE = """
            ((scope_key='personal' AND project_code IS NULL)
              OR (project_code IS NOT NULL AND scope_key=CONCAT('project:',project_code)))
            AND EXISTS (
                SELECT 1 FROM control_personal_memory_group g
                 WHERE g.id=control_personal_memory.group_id
                   AND g.tenant_id=control_personal_memory.tenant_id
                   AND g.owner_domain=control_personal_memory.owner_domain
                   AND g.owner_id=control_personal_memory.owner_id
                   AND g.scope_key=control_personal_memory.scope_key
                   AND ((g.project_code IS NULL AND control_personal_memory.project_code IS NULL)
                        OR g.project_code=control_personal_memory.project_code))
            """;

    private static com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<PersonalMemoryEntity> active(
            PersonalMemoryPrincipal owner, LocalDateTime now) {
        return owned(owner).and(q -> q.isNull(PersonalMemoryEntity::getExpiresAt)
                .or().gt(PersonalMemoryEntity::getExpiresAt, now));
    }

    private static List<String> recallLayers(String projectCode) {
        PersonalMemoryScope project = PersonalMemoryScope.of(projectCode);
        return project.personal() ? List.of(PersonalMemoryScope.PERSONAL_KEY)
                : List.of(PersonalMemoryScope.PERSONAL_KEY, project.key());
    }

    private static com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<PersonalMemoryEntity> owned(
            PersonalMemoryPrincipal principal) {
        return Wrappers.<PersonalMemoryEntity>lambdaQuery()
                .eq(PersonalMemoryEntity::getTenantId, principal.tenantId())
                .eq(PersonalMemoryEntity::getOwnerId, principal.runtimeUserId())
                .eq(PersonalMemoryEntity::getOwnerDomain, principal.ownerDomain());
    }

    private static com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<PersonalMemoryEntity> inLayer(
            PersonalMemoryPrincipal principal, PersonalMemoryScope scope) {
        return owned(principal).eq(PersonalMemoryEntity::getScopeKey, scope.key());
    }

    private static com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<PersonalMemoryEntity> recallable(
            PersonalMemoryPrincipal principal, Set<String> types, List<String> layers, LocalDateTime now) {
        return active(principal, now).apply(VALID_SCOPE)
                .in(PersonalMemoryEntity::getScopeKey, layers)
                .in(!types.isEmpty(), PersonalMemoryEntity::getMemoryType, types);
    }

    private void enqueueUpsert(PersonalMemoryPrincipal principal, PersonalMemoryEntity memory) {
        if (indexOutboxService != null) {
            indexOutboxService.enqueueUpsert(principal, memory);
        }
    }

    private MemoryView view(PersonalMemoryEntity entity) {
        PersonalMemoryGroupEntity group = entity.getGroupId() == null ? null
                : groupService.groupsById(new PersonalMemoryPrincipal(entity.getTenantId(), entity.getOwnerId(),
                        null, null, null, entity.getOwnerDomain())).get(entity.getGroupId());
        return view(entity, group == null ? Map.of() : Map.of(group.getId(), group));
    }

    private MemoryView view(PersonalMemoryEntity entity, Map<Long, PersonalMemoryGroupEntity> groups) {
        PersonalMemoryGroupEntity group = entity.getGroupId() == null ? null : groups.get(entity.getGroupId());
        String projectCode = entity.getProjectCode();
        String layerName = projectCode == null ? "个人记忆"
                : firstText(group == null ? null : group.getProjectName(), projectCode);
        return new MemoryView(entity.getId(), entity.getMemoryType(), entity.getTitle(), entity.getContent(),
                readTags(entity.getTagsJson()), projectCode == null ? "PERSONAL" : "PROJECT",
                Objects.requireNonNullElse(entity.getScopeKey(), PersonalMemoryScope.PERSONAL_KEY), projectCode,
                layerName, entity.getGroupId(), group == null ? null : group.getName(),
                entity.getSourceType(), entity.getSourceAgentId(),
                entity.getExpiresAt(), entity.getCreatedAt(), entity.getUpdatedAt(), revision(entity));
    }

    private static String firstText(String... values) {
        for (String value : values) if (StringUtils.hasText(value)) return value.trim();
        return null;
    }

    private static String safeTitle(String value) {
        String title = bounded(value, MAX_TITLE_CHARS, "title");
        return title == null ? null : PersonalMemoryContentPolicy.validate(title);
    }

    private String tags(List<String> rawTags) {
        if (rawTags == null) return null;
        List<String> tags = rawTags.stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .map(tag -> bounded(PersonalMemoryContentPolicy.validate(tag), 64, "tag"))
                .distinct()
                .limit(20)
                .toList();
        if (tags.isEmpty()) return null;
        try {
            return objectMapper.writeValueAsString(tags);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize personal memory tags", e);
        }
    }

    private List<String> readTags(String tagsJson) {
        if (!StringUtils.hasText(tagsJson)) return List.of();
        try {
            var tags = objectMapper.readValue(tagsJson, new TypeReference<List<String>>() { });
            return tags == null ? List.of() : tags;
        } catch (JsonProcessingException e) {
            return List.of();
        }
    }

    static String validatedType(String value) {
        String type = StringUtils.hasText(value) ? value.trim().toUpperCase(Locale.ROOT) : "NOTE";
        if (!ALLOWED_TYPES.contains(type)) {
            throw badRequest("personal memory type must be FACT, PREFERENCE, RULE, or NOTE");
        }
        return type;
    }

    private static Set<String> validatedTypes(List<String> values) {
        if (values == null || values.isEmpty()) return Set.of();
        Set<String> types = new LinkedHashSet<>();
        values.forEach(value -> types.add(validatedType(value)));
        return Set.copyOf(types);
    }

    private static String bounded(String value, int max, String field) {
        String result = trim(value);
        if (result != null && result.length() > max) {
            throw badRequest("personal memory " + field + " exceeds " + max + " characters");
        }
        return result;
    }

    private static String scopedRequestKey(PersonalMemoryPrincipal principal, String requestId) {
        // Length framing prevents delimiter-bearing external identifiers from aliasing each other.
        return framed(principal.tenantId()) + framed(principal.ownerDomain())
                + framed(principal.runtimeUserId()) + framed(requestId);
    }

    private static String framed(String value) {
        return value.length() + ":" + value;
    }

    static String contentHash(String content) {
        return sha256(normalize(content));
    }

    static String semanticSourceRef(String key) {
        return "personal-key:" + sha256(key.trim().toLowerCase(Locale.ROOT));
    }

    public static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(64);
            for (byte valueByte : digest) {
                result.append(String.format("%02x", valueByte));
            }
            return result.toString();
        } catch (Exception impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    static Set<String> profileIntents(String query) {
        var keys = new LinkedHashSet<String>();
        if (containsAny(query, "语言", "中文", "英文", "英语", "language", "chinese", "english"))
            keys.add(semanticSourceRef("response-language"));
        return keys;
    }

    private static boolean containsAny(String value, String... fragments) {
        for (String fragment : fragments) {
            if (value.contains(fragment)) return true;
        }
        return false;
    }


    private static LocalDateTime parseDate(String value) {
        String date = trim(value);
        if (date == null) return null;
        try {
            // Keep the same wall clock as DATETIME and all lifecycle comparisons.
            return OffsetDateTime.parse(date).atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
        } catch (Exception ignored) {
            try {
                return LocalDateTime.parse(date);
            } catch (Exception invalid) {
                throw badRequest("invalid personal memory expiresAt");
            }
        }
    }

    static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    static String trim(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    /**
     * {@code source} is MANUAL (default), CONVERSATION or AI_TOOL. {@code groupId} files it into that
     * group; otherwise {@code projectCode} picks the layer (empty means personal) and
     * {@code defaultGroupKind} picks its default group independently of the usage, falling back to type.
     */
    public record RememberCommand(String type, String semanticKey, String title, String content,
                                  List<String> tags, String expiresAt, String clientRequestId,
                                  String source, String sessionId, String traceId, String agentId,
                                  String projectCode, Long groupId, String defaultGroupKind) {
        /** A page may choose the destination and usage, never claim another source or agent. */
        public RememberCommand asManual() {
            return new RememberCommand(type, semanticKey, title, content, tags, expiresAt, clientRequestId,
                    SOURCE_MANUAL, null, null, null, projectCode, groupId, defaultGroupKind);
        }
    }

    public record UpdateCommand(String type, String title, String content, List<String> tags, String expiresAt,
                                Long groupId, String expectedRevision) {
    }

    public record ErasePreview(String revision, int total, int groups, int defaults) {}

    public record EraseAllCommand(String confirmation, String expectedRevision) {
    }

    public record EraseAllView(String status, int memoriesErased, int groupsErased,
                               LocalDateTime erasedAt, boolean idempotent, List<String> retainedDomains) {
    }

    /** {@code projectCode} adds that project's layer to the personal layer. */
    public record QueryCommand(String query, List<String> types, Integer topK, Integer maxChars,
                               String sessionId, String traceId, String agentId, String projectCode,
                               @com.fasterxml.jackson.annotation.JsonIgnore boolean automatic) {
        public QueryCommand(String query, List<String> types, Integer topK, Integer maxChars,
                            String sessionId, String traceId, String agentId, String projectCode) {
            this(query, types, topK, maxChars, sessionId, traceId, agentId, projectCode, false);
        }

        /** Only the trusted context builder requests a small allowance for stable response preferences. */
        public QueryCommand forTurn() {
            return new QueryCommand(query, types, topK, maxChars, sessionId, traceId, agentId, projectCode, true);
        }
    }

    /** {@code layer} is PERSONAL or PROJECT; {@code scope} is {@code personal} or {@code project:<code>}. */
    public record MemoryView(Long id, String type, String title, String content, List<String> tags,
                             String layer, String scope, String projectCode, String layerName,
                             Long groupId, String groupName,
                             String sourceType, String sourceAgentId, LocalDateTime expiresAt,
                             LocalDateTime createdAt, LocalDateTime updatedAt, String revision) {
    }

    public record MemoryPage(List<MemoryView> items, long total, int limit, int offset) {
    }

    public record RememberResult(MemoryView memory, boolean created, boolean idempotentReplay,
                                 boolean requiresConfirmation) {}

    public record ForgetView(Long id, LocalDateTime deletedAt) {
    }

    public record QueryHit(Long id, String type, String title, String content, double score,
                           LocalDateTime updatedAt, String projectCode, String revision,
                           @com.fasterxml.jackson.annotation.JsonIgnore String semanticKey) {
    }

    public record QueryResult(List<QueryHit> hits, int candidateCount, int usedChars, int maxChars,
                              boolean truncated) {
    }

    public record ExportView(String schema, LocalDateTime exportedAt, String tenantId, String userId,
                             String ownerDomain, List<MemoryView> memories, List<PersonalInputDefaultStore.Item> defaults) {
        public ExportView(String schema, LocalDateTime exportedAt, String tenantId, String userId,
                          String ownerDomain, List<MemoryView> memories) {
            this(schema, exportedAt, tenantId, userId, ownerDomain, memories, List.of());
        }
    }
}
