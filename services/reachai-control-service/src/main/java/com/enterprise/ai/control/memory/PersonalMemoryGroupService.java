package com.enterprise.ai.control.memory;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.memory.PersonalMemoryProjectCatalog.ProjectOption;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Two fixed layers, personal and one per project, each holding owner-defined groups. A layer gets
 * 「偏好」 and 「笔记」 the first time it is used; memories written before groups existed are filed into
 * them by type. A group suggests the initial type only. Filing a memory never changes its usage.
 */
@Service
public class PersonalMemoryGroupService {

    public static final String KIND_PREFERENCE = "PREFERENCE";
    public static final String KIND_NOTE = "NOTE";
    private static final String DEFAULT = "DEFAULT";
    private static final String PINNED = "PINNED";
    private static final String USER = "USER";
    static final int MAX_GROUPS_PER_LAYER = 30;
    private static final int MAX_NAME_CHARS = 64;
    private static final Set<String> PREFERENCE_TYPES = Set.of("PREFERENCE", "RULE");

    private final PersonalMemoryGroupMapper groupMapper;
    private final PersonalMemoryMapper memoryMapper;
    private final ObjectProvider<PersonalMemoryProjectCatalog> projectCatalog;
    private PersonalMemoryWriteGuard guard;
    private PersonalMemoryProjectVisibility visibility;

    @Autowired
    void useVisibility(PersonalMemoryProjectVisibility visibility) {
        this.visibility = visibility;
    }

    void requireVisibleProject(PersonalMemoryPrincipal owner, String projectCode) {
        if (projectCode != null && !visibleProjects(owner).test(projectCode)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该项目不可用，请重新选择");
        }
    }

    Predicate<String> visibleProjects(PersonalMemoryPrincipal owner) {
        return visibility.permitted(owner);
    }

    @Autowired
    void useGuard(PersonalMemoryWriteGuard guard) {
        this.guard = guard;
    }

    private void lock(PersonalMemoryPrincipal principal) {
        guard.lock(principal);
    }

    public PersonalMemoryGroupService(PersonalMemoryGroupMapper groupMapper,
                                      PersonalMemoryMapper memoryMapper,
                                      ObjectProvider<PersonalMemoryProjectCatalog> projectCatalog) {
        this.groupMapper = groupMapper;
        this.memoryMapper = memoryMapper;
        this.projectCatalog = projectCatalog;
    }

    /** Every layer the owner has, personal first, with group counts and the projects still addable. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TreeView tree(PersonalMemoryPrincipal principal) {
        lock(principal);
        Map<String, String> projectNames = projectNames();
        Predicate<String> visible = visibleProjects(principal);
        ensureLayer(principal, PersonalMemoryScope.PERSONAL, null);
        record Key(String scope, String project, Long id) {}
        Map<Key, Long> counts = new HashMap<>();
        long total = 0;
        for (Map<String, Object> row : counts(principal)) {
            long count = ((Number) row.get("total")).longValue();
            total += count;
            if (row.get("groupId") instanceof Number id) {
                counts.put(new Key((String) row.get("scopeKey"), (String) row.get("projectCode"), id.longValue()), count);
            }
        }
        Map<String, List<PersonalMemoryGroupEntity>> byLayer = new LinkedHashMap<>();
        for (PersonalMemoryGroupEntity group : ownedGroups(principal)) {
            String code = group.getProjectCode();
            String expected = code == null ? PersonalMemoryScope.PERSONAL_KEY : "project:" + code;
            if (!expected.equals(group.getScopeKey()) || (code != null && !visible.test(code))) continue;
            byLayer.computeIfAbsent(group.getScopeKey(), ignored -> new ArrayList<>()).add(group);
        }
        List<LayerView> layers = new ArrayList<>();
        Set<String> opened = new HashSet<>();
        for (Map.Entry<String, List<PersonalMemoryGroupEntity>> entry : byLayer.entrySet()) {
            PersonalMemoryGroupEntity first = entry.getValue().get(0);
            String name = first.getProjectCode() == null ? "个人记忆"
                    : firstText(projectNames.get(first.getProjectCode()), first.getProjectName(), first.getProjectCode());
            List<GroupView> groups = entry.getValue().stream()
                    .map(group -> view(group, counts.getOrDefault(
                            new Key(group.getScopeKey(), group.getProjectCode(), group.getId()), 0L))).toList();
            long count = groups.stream().mapToLong(GroupView::count).sum();
            // Empty auto-created layers return to the picker. An explicit project or a user group stays.
            if (first.getProjectCode() != null && count == 0 && groups.stream().allMatch(g -> DEFAULT.equals(g.origin()))) {
                continue;
            }
            opened.add(entry.getKey());
            layers.add(new LayerView(first.getProjectCode() == null ? "PERSONAL" : "PROJECT", entry.getKey(),
                    first.getProjectCode(), name, count, groups));
        }
        layers.sort(Comparator.comparing((LayerView layer) -> !"PERSONAL".equals(layer.layer()))
                .thenComparing(LayerView::name));
        List<ProjectOption> addable = projectNames.entrySet().stream()
                .filter(entry -> visible.test(entry.getKey()))
                .filter(entry -> !opened.contains(PersonalMemoryScope.of(entry.getKey()).key()))
                .map(entry -> new ProjectOption(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparing(ProjectOption::name))
                .toList();
        return new TreeView(layers, addable, total);
    }

    /** Explicitly opened projects remain in the tree even before saving the first item. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public LayerView addProject(PersonalMemoryPrincipal principal, String projectCode) {
        lock(principal);
        PersonalMemoryScope scope = PersonalMemoryScope.of(projectCode);
        if (scope.personal()) {
            throw badRequest("请选择一个项目");
        }
        requireVisibleProject(principal, scope.projectCode());
        String name = projectNames().get(scope.projectCode());
        List<PersonalMemoryGroupEntity> existing = ensureLayer(principal, scope, name, PINNED);
        for (PersonalMemoryGroupEntity group : existing) {
            if (!DEFAULT.equals(group.getGroupOrigin())) continue;
            group.setGroupOrigin(PINNED);
            group.setRevisionKey(UUID.randomUUID().toString());
            group.setUpdatedAt(LocalDateTime.now());
            if (groupMapper.updateById(group) != 1) throw PersonalMemoryWriteGuard.staleRequest();
        }
        List<GroupView> groups = existing.stream().map(group -> view(group, 0L)).toList();
        return new LayerView("PROJECT", scope.key(), scope.projectCode(), firstText(name, scope.projectCode()),
                0L, groups);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public GroupView createGroup(PersonalMemoryPrincipal principal, CreateGroupCommand command) {
        lock(principal);
        if (command == null) throw badRequest("group is required");
        PersonalMemoryScope scope = PersonalMemoryScope.of(command.projectCode());
        requireVisibleProject(principal, scope.projectCode());
        String name = validName(command.name());
        List<PersonalMemoryGroupEntity> existing = ensureLayer(principal, scope,
                scope.personal() ? null : projectNames().get(scope.projectCode()));
        PersonalMemoryGroupEntity sameName = existing.stream()
                .filter(group -> group.getName().equals(name)).findFirst().orElse(null);
        if (sameName != null) {
            // An empty project default is hidden in the directory. Creating it explicitly makes it visible.
            if (!scope.personal() && isDefault(sameName) && activeCount(principal, sameName.getId()) == 0) {
                return saveUserGroup(principal, sameName, name, validKind(command.kind()));
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已经有同名分组");
        }
        if (existing.size() >= MAX_GROUPS_PER_LAYER) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "每一层最多 " + MAX_GROUPS_PER_LAYER + " 个分组");
        }
        PersonalMemoryGroupEntity group = newGroup(principal, scope, existing.get(0).getProjectName(), name,
                validKind(command.kind()), nextOrder(existing), USER);
        try {
            groupMapper.insert(group);
        } catch (DuplicateKeyException duplicate) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已经有同名分组");
        }
        return view(group, 0L);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public GroupView updateGroup(PersonalMemoryPrincipal principal, Long id, UpdateGroupCommand command) {
        lock(principal);
        if (command == null) throw badRequest("group update is required");
        PersonalMemoryGroupEntity group = requireOwned(principal, id, true);
        checkRevision(command.expectedRevision(), group);
        requireVisibleProject(principal, group.getProjectCode());
        String name = command.name() == null ? group.getName() : validName(command.name());
        String kind = command.kind() == null ? group.getKind() : validKind(command.kind());
        if (Objects.equals(name, group.getName()) && Objects.equals(kind, group.getKind())) {
            return view(group, activeCount(principal, id));
        }
        return saveUserGroup(principal, group, name, kind);
    }

    private GroupView saveUserGroup(PersonalMemoryPrincipal principal, PersonalMemoryGroupEntity group,
                                    String name, String kind) {
        Long id = group.getId();
        group.setName(name);
        group.setKind(kind);
        group.setGroupOrigin(USER);
        group.setRevisionKey(UUID.randomUUID().toString());
        group.setUpdatedAt(LocalDateTime.now());
        try {
            if (groupMapper.updateById(group) != 1) throw PersonalMemoryWriteGuard.staleRequest();
        } catch (DuplicateKeyException duplicate) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已经有同名分组");
        }
        return view(requireOwned(principal, id, true), activeCount(principal, id));
    }

    private long activeCount(PersonalMemoryPrincipal principal, Long id) {
        return memoryMapper.selectCount(owned(principal)
                .eq(PersonalMemoryEntity::getGroupId, id)
                .and(q -> q.isNull(PersonalMemoryEntity::getExpiresAt)
                        .or().gt(PersonalMemoryEntity::getExpiresAt, LocalDateTime.now())));
    }

    /** Deletes an empty group. A layer whose last group is deleted disappears from the tree. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteGroup(PersonalMemoryPrincipal principal, Long id, String expectedRevision) {
        lock(principal);
        PersonalMemoryGroupEntity group = requireOwned(principal, id, true);
        checkRevision(expectedRevision, group);
        LocalDateTime asOf = LocalDateTime.now();
        long inside = memoryMapper.selectCount(owned(principal).eq(PersonalMemoryEntity::getGroupId, id)
                .and(q -> q.isNull(PersonalMemoryEntity::getExpiresAt).or().gt(PersonalMemoryEntity::getExpiresAt, asOf)));
        if (inside > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "分组里还有 " + inside + " 条记忆，请先删除或移到其他分组");
        }
        if (group.getProjectCode() == null && ownedGroups(principal).stream()
                .filter(other -> other.getProjectCode() == null).count() <= 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "个人记忆至少保留一个分组");
        }
        // Expired records are invisible and will be physically removed by the normal lifecycle,
        // including projection deletion. They must not prevent removing an otherwise empty group.
        memoryMapper.update(null, Wrappers.<PersonalMemoryEntity>lambdaUpdate()
                .eq(PersonalMemoryEntity::getTenantId, principal.tenantId())
                .eq(PersonalMemoryEntity::getOwnerDomain, principal.ownerDomain())
                .eq(PersonalMemoryEntity::getOwnerId, principal.runtimeUserId())
                .eq(PersonalMemoryEntity::getGroupId, id)
                .le(PersonalMemoryEntity::getExpiresAt, asOf)
                .set(PersonalMemoryEntity::getGroupId, null));
        if (groupMapper.deleteById(id) != 1) throw PersonalMemoryWriteGuard.staleRequest();
    }

    /** An explicit target wins. Automatic filing never selects an arbitrary user-created group. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Long targetGroupId(PersonalMemoryPrincipal principal, PersonalMemoryScope scope,
                              Long groupId, String type) {
        return target(principal, scope, groupId, type).getId();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PersonalMemoryGroupEntity target(PersonalMemoryPrincipal principal, PersonalMemoryScope scope,
                                            Long groupId, String type) {
        lock(principal);
        if (groupId != null) {
            return requireOwned(principal, groupId, true);
        }
        List<PersonalMemoryGroupEntity> groups = ensureLayer(principal, scope,
                scope.personal() ? null : projectNames().get(scope.projectCode()));
        return defaultTarget(principal, scope, groups, kindFor(type));
    }

    private static boolean isDefault(PersonalMemoryGroupEntity group) {
        return DEFAULT.equals(group.getGroupOrigin()) || PINNED.equals(group.getGroupOrigin());
    }

    private static String defaultName(String kind) {
        return KIND_PREFERENCE.equals(kind) ? "偏好" : "笔记";
    }

    private static PersonalMemoryGroupEntity existingTarget(List<PersonalMemoryGroupEntity> groups, String kind) {
        for (var group : groups) {
            if (kind.equals(group.getKind()) && isDefault(group)) return group;
        }
        return null;
    }

    private static int nextOrder(List<PersonalMemoryGroupEntity> groups) {
        return groups.stream().mapToInt(group -> group.getSortOrder() == null ? 0 : group.getSortOrder())
                .max().orElse(0) + 10;
    }

    private PersonalMemoryGroupEntity defaultTarget(PersonalMemoryPrincipal principal, PersonalMemoryScope scope,
                                                     List<PersonalMemoryGroupEntity> groups, String kind) {
        PersonalMemoryGroupEntity selected = existingTarget(groups, kind);
        if (selected != null) return selected;
        // Restore the missing default without rewriting the meaning of any existing item.
        if (groups.size() >= MAX_GROUPS_PER_LAYER) throw badRequest("请选择一个现有分组");
        String base = defaultName(kind);
        Set<String> names = groups.stream().map(PersonalMemoryGroupEntity::getName)
                .collect(java.util.stream.Collectors.toSet());
        String name = base;
        for (int i = 2; names.contains(name); i++) name = base + i;
        String origin = groups.stream().anyMatch(g -> PINNED.equals(g.getGroupOrigin())) ? PINNED : DEFAULT;
        PersonalMemoryGroupEntity restored = newGroup(principal, scope, groups.get(0).getProjectName(),
                name, kind, nextOrder(groups), origin);
        if (groupMapper.insert(restored) != 1) throw PersonalMemoryWriteGuard.staleRequest();
        groups.add(restored);
        return restored;
    }

    @Transactional(readOnly = true)
    public Map<Long, PersonalMemoryGroupEntity> groupsById(PersonalMemoryPrincipal principal) {
        Map<Long, PersonalMemoryGroupEntity> result = new HashMap<>();
        ownedGroups(principal).forEach(group -> result.put(group.getId(), group));
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public int deleteAll(PersonalMemoryPrincipal principal) {
        lock(principal);
        return groupMapper.delete(Wrappers.<PersonalMemoryGroupEntity>lambdaQuery()
                .eq(PersonalMemoryGroupEntity::getTenantId, principal.tenantId())
                .eq(PersonalMemoryGroupEntity::getOwnerId, principal.runtimeUserId())
                .eq(PersonalMemoryGroupEntity::getOwnerDomain, principal.ownerDomain()));
    }

    /** Account-wide erasure must not claim completion while scoped groups exist. */
    @Transactional(readOnly = true)
    public boolean hasScopedOwnerGroups(String tenantId, String userId) {
        return groupMapper.selectCount(Wrappers.<PersonalMemoryGroupEntity>lambdaQuery()
                .eq(PersonalMemoryGroupEntity::getTenantId, tenantId)
                .eq(PersonalMemoryGroupEntity::getOwnerId, userId)
                .ne(PersonalMemoryGroupEntity::getOwnerDomain, PersonalMemoryPrincipal.PLATFORM_DOMAIN)) > 0;
    }

    /** A group is a suggestion at creation time only. */
    public static String typeFor(String kind, String requestedType) {
        if (StringUtils.hasText(requestedType)) return PersonalMemoryService.validatedType(requestedType);
        return KIND_PREFERENCE.equals(kind) ? KIND_PREFERENCE : KIND_NOTE;
    }

    static String kindFor(String type) {
        return type != null && PREFERENCE_TYPES.contains(type.trim().toUpperCase(Locale.ROOT))
                ? KIND_PREFERENCE : KIND_NOTE;
    }

    private List<PersonalMemoryGroupEntity> ensureLayer(PersonalMemoryPrincipal principal, PersonalMemoryScope scope,
                                                        String projectName) {
        return ensureLayer(principal, scope, projectName, DEFAULT);
    }

    private List<PersonalMemoryGroupEntity> ensureLayer(PersonalMemoryPrincipal principal, PersonalMemoryScope scope,
                                                        String projectName, String origin) {
        List<PersonalMemoryGroupEntity> groups = layerGroups(principal, scope);
        if (groups.isEmpty()) {
            String name = scope.personal() ? null : firstText(projectName, scope.projectCode());
            for (PersonalMemoryGroupEntity group : List.of(
                    newGroup(principal, scope, name, "偏好", KIND_PREFERENCE, 10, origin),
                    newGroup(principal, scope, name, "笔记", KIND_NOTE, 20, origin))) {
                try {
                    groupMapper.insert(group);
                } catch (DuplicateKeyException concurrentlyCreated) {
                    // Another request opened the layer at the same time; its groups are equivalent.
                }
            }
            groups = layerGroups(principal, scope);
        }
        return groups;
    }

    private PersonalMemoryGroupEntity requireOwned(PersonalMemoryPrincipal principal, Long id, boolean forUpdate) {
        PersonalMemoryGroupEntity group = id == null ? null
                : forUpdate ? groupMapper.selectByIdForUpdate(id) : groupMapper.selectById(id);
        if (group == null || !principal.tenantId().equals(group.getTenantId())
                || !principal.runtimeUserId().equals(group.getOwnerId())
                || !principal.ownerDomain().equals(group.getOwnerDomain())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "分组不存在");
        }
        return group;
    }

    private List<PersonalMemoryGroupEntity> layerGroups(PersonalMemoryPrincipal principal, PersonalMemoryScope scope) {
        return groupMapper.selectList(Wrappers.<PersonalMemoryGroupEntity>lambdaQuery()
                .eq(PersonalMemoryGroupEntity::getTenantId, principal.tenantId())
                .eq(PersonalMemoryGroupEntity::getOwnerId, principal.runtimeUserId())
                .eq(PersonalMemoryGroupEntity::getOwnerDomain, principal.ownerDomain())
                .eq(PersonalMemoryGroupEntity::getScopeKey, scope.key())
                .orderByAsc(PersonalMemoryGroupEntity::getSortOrder)
                .orderByAsc(PersonalMemoryGroupEntity::getId));
    }

    private List<PersonalMemoryGroupEntity> ownedGroups(PersonalMemoryPrincipal principal) {
        return groupMapper.selectList(Wrappers.<PersonalMemoryGroupEntity>lambdaQuery()
                .eq(PersonalMemoryGroupEntity::getTenantId, principal.tenantId())
                .eq(PersonalMemoryGroupEntity::getOwnerId, principal.runtimeUserId())
                .eq(PersonalMemoryGroupEntity::getOwnerDomain, principal.ownerDomain())
                .orderByAsc(PersonalMemoryGroupEntity::getScopeKey)
                .orderByAsc(PersonalMemoryGroupEntity::getSortOrder)
                .orderByAsc(PersonalMemoryGroupEntity::getId));
    }

    private static com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<PersonalMemoryEntity> owned(
            PersonalMemoryPrincipal principal) {
        return Wrappers.<PersonalMemoryEntity>lambdaQuery()
                .eq(PersonalMemoryEntity::getTenantId, principal.tenantId())
                .eq(PersonalMemoryEntity::getOwnerId, principal.runtimeUserId())
                .eq(PersonalMemoryEntity::getOwnerDomain, principal.ownerDomain());
    }

    private Map<String, String> projectNames() {
        Map<String, String> names = new LinkedHashMap<>();
        PersonalMemoryProjectCatalog catalog = projectCatalog.getIfAvailable();
        if (catalog != null) {
            for (ProjectOption option : catalog.projects()) {
                if (StringUtils.hasText(option.projectCode())) {
                    names.putIfAbsent(option.projectCode().trim(),
                            firstText(option.name(), option.projectCode().trim()));
                }
            }
        }
        return names;
    }

    private static PersonalMemoryGroupEntity newGroup(PersonalMemoryPrincipal principal, PersonalMemoryScope scope,
                                                      String projectName, String name, String kind, int sort, String origin) {
        LocalDateTime now = LocalDateTime.now();
        PersonalMemoryGroupEntity group = new PersonalMemoryGroupEntity();
        group.setRevisionKey(UUID.randomUUID().toString());
        group.setTenantId(principal.tenantId());
        group.setOwnerId(principal.runtimeUserId());
        group.setOwnerDomain(principal.ownerDomain());
        group.setScopeKey(scope.key());
        group.setProjectCode(scope.projectCode());
        group.setProjectName(scope.personal() ? null : projectName);
        group.setName(name);
        group.setKind(kind);
        group.setGroupOrigin(origin);
        group.setSortOrder(sort);
        group.setCreatedAt(now);
        group.setUpdatedAt(now);
        return group;
    }

    static GroupView view(PersonalMemoryGroupEntity group, long count) {
        return new GroupView(group.getId(), group.getName(), group.getKind(), count, revision(group),
                group.getGroupOrigin());
    }

    static String revision(PersonalMemoryGroupEntity group) {
        if (!StringUtils.hasText(group.getRevisionKey())) throw PersonalMemoryWriteGuard.staleRequest();
        return group.getRevisionKey();
    }

    private static void checkRevision(String expected, PersonalMemoryGroupEntity group) {
        if (!StringUtils.hasText(expected) || !expected.equals(revision(group))) throw PersonalMemoryWriteGuard.staleRequest();
    }

    /** JDBC drivers can return aliases in camel, lower or upper case. */
    private List<Map<String, Object>> counts(PersonalMemoryPrincipal owner) {
        return groupMapper.countByGroup(owner.tenantId(), owner.runtimeUserId(), owner.ownerDomain(), LocalDateTime.now()).stream()
                .<Map<String, Object>>map(row -> {
                    Map<String, Object> values = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                    values.putAll(row);
                    return values;
                }).toList();
    }

    private static String validName(String value) {
        String name = StringUtils.hasText(value) ? value.trim() : null;
        if (name == null) throw badRequest("请填写分组名");
        if (name.length() > MAX_NAME_CHARS) throw badRequest("分组名最多 " + MAX_NAME_CHARS + " 个字");
        return PersonalMemoryContentPolicy.validate(name);
    }

    private static String validKind(String value) {
        if (!StringUtils.hasText(value)) return KIND_NOTE;
        String kind = value.trim().toUpperCase(Locale.ROOT);
        if (!KIND_PREFERENCE.equals(kind) && !KIND_NOTE.equals(kind)) {
            throw badRequest("kind must be PREFERENCE or NOTE");
        }
        return kind;
    }

    private static String firstText(String... values) {
        for (String value : values) if (StringUtils.hasText(value)) return value.trim();
        return null;
    }

    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    /** {@code projectCode} empty means the personal layer. {@code kind} defaults to NOTE. */
    public record CreateGroupCommand(String projectCode, String name, String kind) {
    }

    public record UpdateGroupCommand(String name, String kind, String expectedRevision) {
    }

    public record AddProjectCommand(String projectCode) {
    }

    public record GroupView(Long id, String name, String kind, long count, String revision, String origin) {
    }

    /** {@code layer} is PERSONAL or PROJECT; {@code scope} is the filter value for the memory list. */
    public record LayerView(String layer, String scope, String projectCode, String name, long count,
                            List<GroupView> groups) {
    }

    public record TreeView(List<LayerView> layers, List<ProjectOption> addableProjects, long total) {
    }
}
