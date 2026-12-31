package com.enterprise.ai.control.memory;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.identity.RuntimeUserMappingLookup;
import com.enterprise.ai.control.memory.PersonalMemoryGroupService.UpdateGroupCommand;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.memory.PersonalMemoryService.RememberCommand;
import com.enterprise.ai.control.work.MemoryWorkSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Real mapper predicates and uniqueness constraints for colliding business user IDs. */
@SuppressWarnings("unchecked")
class PersonalMemoryOwnerDomainPersistenceTest {
    private SqlSession session;
    private PersonalMemoryWriteGuard guard;
    private JdbcTemplate jdbc;
    private PersonalMemoryService service;
    private PersonalMemoryGroupService groups;
    private PersonalMemoryMapper memoryMapper;

    @Test
    void onlyLatestPublishedUpsertsCanSupplyAProjectionVersion() {
        jdbc.execute("""
                CREATE TABLE control_personal_memory_outbox (
                    id BIGINT PRIMARY KEY, aggregate_type VARCHAR(32), aggregate_id VARCHAR(64),
                    event_type VARCHAR(48), status VARCHAR(32), payload_json CLOB)
                """);
        var mapper = session.getMapper(PersonalMemoryOutboxMapper.class);
        for (int n = 1; n <= 3; n++) {
            jdbc.update("INSERT INTO control_personal_memory_outbox VALUES (?, 'PERSONAL_MEMORY', ?, "
                    + "'PERSONAL_MEMORY_UPSERT', 'PUBLISHED', '{}')", n, String.valueOf(n));
        }
        jdbc.update("INSERT INTO control_personal_memory_outbox VALUES (4, 'PERSONAL_MEMORY', '1', "
                + "'PERSONAL_MEMORY_DELETE', 'PUBLISHED', '{}')");
        jdbc.update("INSERT INTO control_personal_memory_outbox VALUES (5, 'PERSONAL_MEMORY', '2', "
                + "'PERSONAL_MEMORY_UPSERT', 'PENDING', '{}')");
        var latest = mapper.latestReceipts(List.of("1", "2", "3"));
        assertEquals(1, latest.size());
        assertEquals("3", latest.get(0).getAggregateId());
        assertEquals(3L, latest.get(0).getId());
        assertEquals("{}", latest.get(0).getPayloadJson());
    }

    @BeforeEach void setup() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:pm_domain_" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(source);
        jdbc.execute("""
                CREATE TABLE control_personal_memory_group (
                  id BIGINT AUTO_INCREMENT PRIMARY KEY, revision_key VARCHAR(36), tenant_id VARCHAR(96) NOT NULL,
                  owner_id VARCHAR(128) NOT NULL, owner_domain VARCHAR(128) NOT NULL,
                  scope_key VARCHAR(128) NOT NULL, project_code VARCHAR(96), project_name VARCHAR(128),
                  name VARCHAR(64), kind VARCHAR(16), group_origin VARCHAR(16) NOT NULL, sort_order INT, created_at TIMESTAMP, updated_at TIMESTAMP,
                  UNIQUE (tenant_id, owner_domain, owner_id, scope_key, name))
                """);
        jdbc.execute("""
                CREATE TABLE control_personal_memory (
                  id BIGINT AUTO_INCREMENT PRIMARY KEY, revision_key VARCHAR(36), memory_key VARCHAR(128) UNIQUE,
                  tenant_id VARCHAR(96) NOT NULL, owner_id VARCHAR(128) NOT NULL,
                  owner_domain VARCHAR(128) NOT NULL, scope_key VARCHAR(128), project_code VARCHAR(96),
                  group_id BIGINT, memory_type VARCHAR(16), title VARCHAR(256), content CLOB,
                  content_sha256 CHAR(64), semantic_key VARCHAR(80), tags_json VARCHAR(2000), source_type VARCHAR(24),
                  source_agent_id VARCHAR(128), source_session_id VARCHAR(128), expires_at TIMESTAMP,
                  created_at TIMESTAMP, updated_at TIMESTAMP,
                  UNIQUE (tenant_id, owner_domain, owner_id, scope_key, content_sha256),
                  UNIQUE (tenant_id, owner_domain, owner_id, scope_key, semantic_key))
                """);
        jdbc.execute("""
                CREATE TABLE control_memory_write_guard(
                    guard_key VARCHAR(80) PRIMARY KEY, generation BIGINT NOT NULL DEFAULT 0,
                    request_digest CHAR(64), memory_id BIGINT, expires_at TIMESTAMP, created_at TIMESTAMP NOT NULL)
                """);
        jdbc.execute("""
                CREATE TABLE control_memory_proposal(
                    proposal_key VARCHAR(64) PRIMARY KEY, payload_json CLOB, tenant_id VARCHAR(96), owner_domain VARCHAR(128),
                    owner_id VARCHAR(128), state VARCHAR(16), generation BIGINT, connection_id BIGINT, expires_at TIMESTAMP, created_at TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE control_memory_settings(
                    tenant_id VARCHAR(96), owner_domain VARCHAR(128), owner_id VARCHAR(128), read_enabled BOOLEAN,
                    write_enabled BOOLEAN, sharing_enabled BOOLEAN,updated_at TIMESTAMP,PRIMARY KEY(tenant_id,owner_domain,owner_id))
                """);
        guard = new PersonalMemoryWriteGuard(jdbc);
        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.addMapper(PersonalMemoryMapper.class); config.addMapper(PersonalMemoryGroupMapper.class);
        config.addMapper(PersonalMemoryOutboxMapper.class);
        var factory = new MybatisSqlSessionFactoryBean(); factory.setDataSource(source); factory.setConfiguration(config);
        session = factory.getObject().openSession(true);
        memoryMapper = session.getMapper(PersonalMemoryMapper.class);
        var groupMapper = session.getMapper(PersonalMemoryGroupMapper.class);
        ObjectProvider<PersonalMemoryProjectCatalog> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(() -> List.of());
        groups = new PersonalMemoryGroupService(groupMapper, memoryMapper, provider);
        service = new PersonalMemoryService(memoryMapper, groups, new ObjectMapper(), guard, null, null, null, 1_000);
        groups.useGuard(guard);
        groups.useVisibility(testVisibility());
    }
    private static PersonalMemoryProjectVisibility testVisibility() {
        var visibility = mock(PersonalMemoryProjectVisibility.class);
        when(visibility.permitted(org.mockito.ArgumentMatchers.any())).thenReturn(code -> true);
        return visibility;
    }

    @AfterEach void close() { if (session != null) session.close(); }

    private final PersonalMemoryPrincipal owner = PersonalMemoryPrincipal.business("tenant", "User-1", "origin");

    private RememberCommand note(String text, String project, String request) {
        return new RememberCommand("NOTE", null, null, text, null, null, request, null,
                null, null, null, project, null, null);
    }

    @Test void managementOnlyListsAuthorizedProjectsAndRetainsOwnerDeletionAfterRevocation() {
        var users = mock(com.enterprise.ai.control.identity.BusinessUserSyncService.class);
        when(users.activeBusinessUserId("tenant", "origin", "User-1")).thenReturn(java.util.Optional.of(4L));
        when(users.activeAppIds("tenant", 4L)).thenReturn(java.util.Set.of("allowed"));
        ObjectProvider<PersonalMemoryProjectCatalog> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(() -> List.of(
                new PersonalMemoryProjectCatalog.ProjectOption("allowed", "已授权"),
                new PersonalMemoryProjectCatalog.ProjectOption("forbidden", "未授权")));
        var limited = new PersonalMemoryGroupService(session.getMapper(PersonalMemoryGroupMapper.class),memoryMapper,provider);
        limited.useGuard(guard);
        limited.useVisibility(new PersonalMemoryProjectVisibility(users, null));
        var management = new PersonalMemoryService(memoryMapper, limited, new ObjectMapper(), guard, null, null, null, 1_000);
        assertEquals(List.of("allowed"), limited.tree(owner).addableProjects().stream()
                .map(PersonalMemoryProjectCatalog.ProjectOption::projectCode).toList());
        assertThrows(ResponseStatusException.class, () -> limited.addProject(owner, "forbidden"));
        assertThrows(ResponseStatusException.class, () -> limited.createGroup(owner,
                new PersonalMemoryGroupService.CreateGroupCommand("forbidden", "工作", "NOTE")));
        var item = management.remember(owner, note("已授权时记录","allowed", null)).memory();
        when(users.activeAppIds("tenant", 4L)).thenReturn(java.util.Set.of());
        assertThrows(ResponseStatusException.class, () -> management.update(owner,item.id(),
                new PersonalMemoryService.UpdateCommand(null,null,"修改",null,null,null,item.revision())));
        management.forget(owner,item.id(),item.revision());
    }

    @Test void authorizedProjectAggregateFiltersBeforeSearchCountAndPaging() {
        var a = service.remember(owner, note("盘点任务甲", "alpha", null)).memory();
        var b = service.remember(owner, note("盘点任务乙", "beta", null)).memory();
        service.remember(owner, note("个人盘点任务", null, null));
        service.remember(owner, note("撤销授权的盘点任务", "revoked", null));
        service.remember(PersonalMemoryPrincipal.business("tenant", "User-1", "elsewhere"),
                note("其他身份的盘点任务", "alpha", null));
        service.remember(PersonalMemoryPrincipal.business("other", "User-1", "origin"),
                note("其他租户的盘点任务", "beta", null));
        var broken = service.remember(owner, note("分组不符的盘点任务", "alpha", null)).memory();
        jdbc.update("UPDATE control_personal_memory SET group_id=? WHERE id=?", b.groupId(), broken.id());
        var orphan = service.remember(owner, note("未分组的盘点任务", "alpha", null)).memory();
        jdbc.update("UPDATE control_personal_memory SET group_id=NULL WHERE id=?", orphan.id());
        var visibility = mock(PersonalMemoryProjectVisibility.class);
        when(visibility.permitted(owner)).thenReturn(code -> "alpha".equals(code) || "beta".equals(code));
        groups.useVisibility(visibility);

        var first = service.list(owner, "project", null, null, "盘点", 1, 0);
        var second = service.list(owner, "project", null, null, "盘点", 1, 1);
        assertEquals(2, first.total());
        assertEquals(List.of(b.id(), a.id()), List.of(first.items().get(0).id(), second.items().get(0).id()));
        assertEquals(1, service.list(owner, "project", b.groupId(), null, null, 5, 0).total());
        assertEquals(0, service.list(owner, "project", null, null, "任务丙", 5, 0).total());
        var tree = groups.tree(owner);
        assertEquals(List.of("personal", "project:alpha", "project:beta"),
                tree.layers().stream().map(PersonalMemoryGroupService.LayerView::scope).toList());
        assertEquals(2, tree.layers().stream().filter(l -> "PROJECT".equals(l.layer()))
                .mapToLong(PersonalMemoryGroupService.LayerView::count).sum());
        when(visibility.permitted(owner)).thenReturn(code -> false);
        assertEquals(0, service.list(owner, "project", null, null, null, 5, 0).total());
        assertEquals(6, service.list(owner, null, null, null, null, 10, 0).total());
        assertNull(jdbc.queryForObject("SELECT group_id FROM control_personal_memory WHERE id=?", Long.class, orphan.id()));
    }

    @Test void emptyAutomaticProjectsReturnToPickerWhileExplicitProjectsAndUserGroupsStay() {
        ObjectProvider<PersonalMemoryProjectCatalog> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(() -> List.of(
                new PersonalMemoryProjectCatalog.ProjectOption("alpha", "项目甲")));
        var directory = new PersonalMemoryGroupService(session.getMapper(PersonalMemoryGroupMapper.class), memoryMapper, provider);
        directory.useGuard(guard);
        directory.useVisibility(testVisibility());
        var saved = service.remember(owner, note("项目甲的仓库", "alpha", null)).memory();
        var layer = directory.tree(owner).layers().get(1);
        assertEquals(List.of("DEFAULT", "DEFAULT"), layer.groups().stream()
                .map(PersonalMemoryGroupService.GroupView::origin).toList());
        assertEquals(List.of(0L, 1L), layer.groups().stream().map(PersonalMemoryGroupService.GroupView::count).toList());
        service.forget(owner, saved.id(), saved.revision());
        var empty = directory.tree(owner);
        assertEquals(1, empty.layers().size());
        assertEquals("alpha", empty.addableProjects().get(0).projectCode());

        directory.addProject(owner, "alpha");
        var pinned = directory.tree(owner);
        assertEquals(2, pinned.layers().size());
        assertTrue(pinned.addableProjects().isEmpty());
        assertTrue(pinned.layers().get(1).groups().stream().allMatch(group -> "PINNED".equals(group.origin())));
        var chosen = directory.createGroup(owner, new PersonalMemoryGroupService.CreateGroupCommand("alpha", "笔记", "NOTE"));
        assertEquals(saved.groupId(), chosen.id());
        assertEquals("USER", chosen.origin());
        var automatic = service.remember(owner, note("没有指定分组", "alpha", null)).memory();
        assertEquals("笔记2", automatic.groupName());
        assertNotEquals(chosen.id(), automatic.groupId());
        assertEquals(409, assertThrows(ResponseStatusException.class, () -> directory.createGroup(owner,
                new PersonalMemoryGroupService.CreateGroupCommand("alpha", "笔记2", "NOTE"))).getStatusCode().value());
    }

    @Test void restoredDefaultIsIndependentOfUsageAndCustomGroupsAndBoundToTheRetryKey() {
        var personal = groups.tree(owner).layers().get(0);
        var oldNote = personal.groups().get(1);
        groups.updateGroup(owner, oldNote.id(), new PersonalMemoryGroupService.UpdateGroupCommand(
                "仓库资料", null, oldNote.revision()));
        assertEquals(2, groups.tree(owner).layers().get(0).groups().size());
        var command = new RememberCommand("RULE", null, null, "核对批次", null, null, "independent-kind",
                "MANUAL", null, null, null, null, null, "NOTE");
        var saved = service.remember(owner, command).memory();
        assertEquals("笔记", saved.groupName());
        assertNotEquals(oldNote.id(), saved.groupId());
        assertEquals("RULE", saved.type());
        assertTrue(service.remember(owner, command).idempotentReplay());
        assertThrows(ResponseStatusException.class, () -> service.remember(owner,
                new RememberCommand("RULE", null, null, "核对批次", null, null, "independent-kind",
                        "MANUAL", null, null, null, null, null, "PREFERENCE")));
        assertThrows(ResponseStatusException.class, () -> service.remember(owner,
                new RememberCommand("RULE", null, null, "两个目标", null, null, null,
                        "MANUAL", null, null, null, null, oldNote.id(), "NOTE")));
        var explicit = service.remember(owner, new RememberCommand("NOTE", null, null, "仓库位置",
                null, null, null, "MANUAL", null, null, null, null, oldNote.id(), null)).memory();
        assertEquals("仓库资料", explicit.groupName());
    }

    @Test void userNamedNoteIsNeverSelectedAsSystemDestination() {
        var noteGroup = groups.addProject(owner, "alpha").groups().get(1);
        var unchanged = groups.updateGroup(owner, noteGroup.id(),
                new UpdateGroupCommand("笔记", "NOTE", noteGroup.revision()));
        assertEquals(noteGroup, unchanged);
        assertEquals("PINNED", unchanged.origin());
        var renamed = groups.updateGroup(owner, noteGroup.id(),
                new UpdateGroupCommand("工作记录", "NOTE", noteGroup.revision()));
        var user = groups.updateGroup(owner, noteGroup.id(),
                new UpdateGroupCommand("笔记", "NOTE", renamed.revision()));
        assertEquals("USER", user.origin());
        var saved = service.remember(owner, note("使用独立系统分组", "alpha", null)).memory();
        assertNotEquals(noteGroup.id(), saved.groupId());
        assertEquals("笔记2", saved.groupName());
        var layer = groups.tree(owner).layers().get(1);
        assertEquals(1, layer.groups().stream().filter(g -> "PINNED".equals(g.origin()) && "NOTE".equals(g.kind())).count());
        assertEquals(user, layer.groups().stream().filter(g -> user.id().equals(g.id())).findFirst().orElseThrow());
    }

    @Test void structuredValuesParticipateInPreviewExportQuotaAndErasure() {
        var defaults = mock(PersonalInputDefaultStore.class);
        var item = new PersonalInputDefaultStore.Item(1L,"beta","test","source","query","period","周期",
                "MONTH","binding",2L,true,null);
        when(defaults.list(owner)).thenReturn(List.of(item));
        when(defaults.countActive(owner)).thenReturn(1);
        when(defaults.deleteAll(owner)).thenReturn(1);
        when(defaults.hasScopedOwnerData("tenant","User-1")).thenReturn(true);
        var limited = new PersonalMemoryService(memoryMapper, groups, new ObjectMapper(), guard, null, null, null, 1);
        limited.useDefaults(defaults);
        var preview = limited.erasePreview(owner);
        assertEquals(1,preview.total());
        assertEquals(1,preview.defaults());
        assertTrue(limited.hasScopedOwnerData("tenant","User-1"));
        assertEquals(List.of(item),limited.export(owner).defaults());
        assertEquals(429, assertThrows(ResponseStatusException.class,
                () -> limited.remember(owner,note("受限",null,null))).getStatusCode().value());
        var current = limited.erasePreview(owner);
        assertEquals(1,limited.eraseAll(owner,new PersonalMemoryService.EraseAllCommand(
                PersonalMemoryService.ERASE_ALL_CONFIRMATION,current.revision())).memoriesErased());
        org.mockito.Mockito.verify(defaults).deleteAll(owner);
    }

    @Test void movingToPersonalAndClearingNullableColumnsSurvivesDatabaseReadBack() {
        var original = service.remember(owner, new RememberCommand("NOTE", null, "旧标题", "工作笔记",
                List.of("交接"), "2099-01-01T10:00:00+08:00", null, null, null, null, null, "source", null, null)).memory();
        Long target = groups.targetGroupId(owner, PersonalMemoryScope.PERSONAL, null, "PREFERENCE");
        var moved = service.update(owner, original.id(), new PersonalMemoryService.UpdateCommand(
                null, "", null, List.of(), "", target, original.revision()));
        assertEquals(moved, service.get(owner, original.id()));
        assertEquals("personal", moved.scope());
        assertEquals("NOTE", moved.type());
        assertNotEquals(original.revision(), moved.revision());
        assertNull(moved.projectCode());
        assertNull(moved.title());
        assertNull(moved.expiresAt());
        assertTrue(moved.tags().isEmpty());
        assertEquals(1, service.listPersonalForSharing(owner, null, 10, 0).total());
        assertEquals(1, jdbc.queryForObject("""
                SELECT COUNT(*) FROM control_personal_memory WHERE id=? AND project_code IS NULL
                AND title IS NULL AND tags_json IS NULL AND expires_at IS NULL
                """, Integer.class, original.id()));
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> service.forget(owner, original.id(), original.revision())).getStatusCode().value());
        service.forgetInProjects(owner, original.id(), java.util.Set.of(), moved.revision());
    }

    @Test void removingOneMemoryInvalidatesItsProposalsAndClearingInvalidatesAll() {
        var saved = service.remember(owner, note("工作讨论", null, null)).memory();
        for (long id : List.of(saved.id(), saved.id() + 1)) {
            jdbc.update("INSERT INTO control_memory_proposal(proposal_key,payload_json,tenant_id,owner_domain,owner_id,state) VALUES(?,?,?,?,?,?)", "pending-" + id,
                    "{\"memoryId\":" + id + "}", owner.tenantId(), owner.ownerDomain(), owner.runtimeUserId(), "PENDING");
        }
        service.forget(owner, saved.id(), saved.revision());
        assertEquals("pending-" + (saved.id() + 1), jdbc.queryForObject(
                "SELECT proposal_key FROM control_memory_proposal", String.class));
        var before = service.erasePreview(owner);
        service.eraseAll(owner, new PersonalMemoryService.EraseAllCommand(
                PersonalMemoryService.ERASE_ALL_CONFIRMATION, before.revision()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM control_memory_proposal", Integer.class));
    }

    @Test void staleRequestsCannotOverwriteEditsOrResurrectDeletedMemories() {
        var create = note("讨论纪要", null, "request-v1");
        var first = service.remember(owner, create).memory();
        assertTrue(service.remember(owner, create).idempotentReplay());
        assertEquals(409, assertThrows(ResponseStatusException.class, () -> service.remember(owner,
                note("不同内容", null, "request-v1"))).getStatusCode().value());
        var edit = new PersonalMemoryService.UpdateCommand(null, null, "讨论摘要", null, null, null, first.revision());
        var edited = service.update(owner, first.id(), edit);
        assertThrows(ResponseStatusException.class, () -> service.update(owner, first.id(), edit));
        assertThrows(ResponseStatusException.class, () -> service.remember(owner, create));
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> service.forget(owner, first.id(), null)).getStatusCode().value());
        service.forget(owner, first.id(), edited.revision());
        assertThrows(ResponseStatusException.class, () -> service.remember(owner, create));
        assertTrue(service.remember(owner, note("讨论纪要", null, "new-action")).created());
    }

    @Test void previewBindsOwnerRowsRevisionsAndGeneration() {
        var first = note("先保存", null, "action-1");
        service.remember(owner, first);
        var initial = service.erasePreview(owner);
        assertEquals(1, initial.total());
        var second = service.remember(owner, note("另一窗口新增", null, "action-2")).memory();
        var erase = new PersonalMemoryService.EraseAllCommand(PersonalMemoryService.ERASE_ALL_CONFIRMATION,
                initial.revision());
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> service.eraseAll(owner, erase)).getStatusCode().value());
        assertEquals(2, service.erasePreview(owner).total());
        service.update(owner, second.id(), new PersonalMemoryService.UpdateCommand(null,null,"已修改",null,null,null,second.revision()));
        var current = service.erasePreview(owner);
        assertEquals(2, service.eraseAll(owner, new PersonalMemoryService.EraseAllCommand(
                PersonalMemoryService.ERASE_ALL_CONFIRMATION, current.revision())).memoriesErased());
        assertEquals(1, guard.generation(owner));
        assertThrows(ResponseStatusException.class, () -> service.remember(owner, first));
        assertEquals(0, service.erasePreview(owner).total());
    }

    @Test void sensitiveMetadataAndCredentialSentencesAreRejectedWithoutEcho() {
        String sample = "我的密码是演示占位符ABC";
        for (var command : List.of(
                note(sample, null, null),
                new RememberCommand("NOTE",null,sample,"内容",null,null,null,null,null,null,null,null,null, null),
                new RememberCommand("NOTE",null,null,"内容",List.of(sample),null,null,null,null,null,null,null,null, null))) {
            var error = assertThrows(ResponseStatusException.class, () -> service.remember(owner, command));
            assertEquals(400, error.getStatusCode().value());
            assertFalse(error.getMessage().contains(sample));
        }
        assertEquals(0, service.list(owner,null,null,null,null,10,0).total());
    }

    @Test void savingAnUnchangedDefaultPreservesOriginRevisionAndAutomaticDestination() {
        var before = groups.tree(owner).layers().get(0).groups();
        var notes = before.stream().filter(group -> "NOTE".equals(group.kind())).findFirst().orElseThrow();
        var saved = groups.updateGroup(owner, notes.id(), new PersonalMemoryGroupService.UpdateGroupCommand(
                " " + notes.name() + " ", notes.kind(), notes.revision()));
        assertEquals(notes, saved);
        assertEquals(notes.id(), groups.targetGroupId(owner, PersonalMemoryScope.PERSONAL, null, "NOTE"));
        assertEquals(before, groups.tree(owner).layers().get(0).groups());
        assertThrows(org.springframework.web.server.ResponseStatusException.class, () ->
                groups.updateGroup(owner, notes.id(), new PersonalMemoryGroupService.UpdateGroupCommand(
                        notes.name(), notes.kind(), "wrong-revision")));
    }

    @Test void keyedProjectSettingShadowsPersonalAndRenamingGroupNeverRewritesHistory() {
        var own = service.remember(owner,new RememberCommand("PREFERENCE","response-language",null,
                "中文",null,null,null,null,null,null,null,null,null, null)).memory();
        var project = service.remember(owner,new RememberCommand("PREFERENCE","response-language",null,
                "英语",null,null,null,null,null,null,null,"source",null, null)).memory();
        groups.updateGroup(owner, own.groupId(), new PersonalMemoryGroupService.UpdateGroupCommand("通用","NOTE",
                PersonalMemoryGroupService.revision(groups.groupsById(owner).get(own.groupId()))));
        assertEquals("PREFERENCE", service.get(owner, own.id()).type());
        assertEquals(own.revision(), service.get(owner, own.id()).revision());
        var query = new PersonalMemoryService.QueryCommand("中文",null,10,null,null,null,null,"source");
        assertEquals(List.of(project.id()), service.query(owner, query).hits().stream()
                .map(PersonalMemoryService.QueryHit::id).toList());
        var another = service.remember(owner,new RememberCommand("PREFERENCE","response-language",null,
                "西班牙语",null,null,null,null,null,null,null,"source",null, null));
        assertTrue(another.requiresConfirmation());
        assertEquals(project.id(), another.memory().id());
        assertEquals("英语",service.get(owner,project.id()).content());
        var confirmed = service.update(owner,project.id(),new PersonalMemoryService.UpdateCommand(
                null,null,"使用英文回答",null,null,null,another.memory().revision()));
        assertEquals(project.id(),confirmed.id());
        assertEquals("使用英文回答", service.query(owner, query).hits().get(0).content());
    }

    @Test void scopedUpdatesRejectWrongSourceOrDestinationAndQuarantineBrokenRows() {
        var first = service.remember(owner, note("工作笔记", "alpha", null)).memory();
        var target = groups.targetGroupId(owner, PersonalMemoryScope.of("beta"), null, "NOTE");
        var edit = new PersonalMemoryService.UpdateCommand(null, null, "修改", null, null, target, first.revision());
        for (String project : List.of("alpha", "beta")) {
            assertThrows(ResponseStatusException.class,
                    () -> service.updateInProjects(owner, first.id(), edit, java.util.Set.of(project)));
        }
        jdbc.update("UPDATE control_personal_memory SET scope_key='personal',project_code=NULL WHERE id=?", first.id());
        assertEquals(0, service.listPersonalForSharing(owner,null,10,0).total());
        assertTrue(service.query(owner, new PersonalMemoryService.QueryCommand("工作笔记",null,10,null,
                null,null,null,null)).hits().isEmpty());
        assertThrows(ResponseStatusException.class, () -> service.forgetInProjects(owner, first.id(), java.util.Set.of(), first.revision()));
        service.forget(owner, first.id(), first.revision());
    }

    @Test void projectOnlyFiltersBeforeTopKAndMissingNoteGroupNeverPromotesToPreference() {
        var personal = groups.tree(owner).layers().get(0);
        var notes = personal.groups().stream().filter(item -> "NOTE".equals(item.kind())).findFirst().orElseThrow();
        groups.deleteGroup(owner, notes.id(), notes.revision());
        assertEquals("NOTE", service.remember(owner,note("临时任务",null,null)).memory().type());
        var target = service.remember(owner, note("评审计划", "beta", null)).memory();
        for (int i=0; i<10; i++) service.remember(owner, new RememberCommand("RULE", null, null,
                "评审规则" + i, null, null, null, null, null, null, null, null, null, null));
        var query = new PersonalMemoryService.QueryCommand("评审", null, 10, null, null, null, null, "beta");
        assertEquals(List.of(target.id()), service.queryProjectOnly(owner, query).hits().stream()
                .map(PersonalMemoryService.QueryHit::id).toList());
        assertEquals(target.revision(), service.queryProjectOnly(owner,query).hits().get(0).revision());
        assertThrows(ResponseStatusException.class, () -> service.queryProjectOnly(owner,
                new PersonalMemoryService.QueryCommand("评审", null, 10, null, null, null, null, null)));
    }

    @Test void expiryDoesNotBlockAnEmptyGroupOrReclassifyDuplicates() {
        var expired = service.remember(owner,new RememberCommand("NOTE",null,null,"已过期",null,
                "2001-01-01T00:00:00",null,null,null,null,null,null,null, null)).memory();
        assertEquals(0,groups.tree(owner).total());
        groups.deleteGroup(owner, expired.groupId(),
                PersonalMemoryGroupService.revision(groups.groupsById(owner).get(expired.groupId())));
        assertEquals(1,service.expireDue(10));
        var first = service.remember(owner,note("只需查找",null,null)).memory();
        var duplicate = service.remember(owner,new RememberCommand("PREFERENCE",null,null,first.content(),
                null,null,null,null,null,null,null,null,null, null));
        assertFalse(duplicate.created());
        assertTrue(duplicate.idempotentReplay());
        assertFalse(duplicate.requiresConfirmation());
        assertEquals(first.id(),duplicate.memory().id());
        assertEquals(first.groupId(),duplicate.memory().groupId());
        assertEquals("NOTE",duplicate.memory().type());
    }

    @Test void offsetExpiryAndResavingBeforeSweepUseOneActivePredicate() {
        var atOffset = service.remember(owner, new RememberCommand("NOTE",null,null,"甲",null,
                "2099-01-01T10:00:00+08:00",null,null,null,null,null,null,null, null)).memory();
        var atUtc = service.remember(owner, new RememberCommand("NOTE",null,null,"乙",null,
                "2099-01-01T02:00:00Z",null,null,null,null,null,null,null, null)).memory();
        assertEquals(atUtc.expiresAt(), atOffset.expiresAt());
        var expired = service.remember(owner, new RememberCommand("NOTE",null,null,"临期",null,
                "2001-01-01T00:00:00",null,null,null,null,null,null,null, null)).memory();
        assertEquals(2, service.list(owner,null,null,null,null,100,0).total());
        assertEquals(2, groups.tree(owner).total());
        var replacement = service.remember(owner, note("临期",null,null));
        assertTrue(replacement.created());
        assertNotEquals(expired.id(), replacement.memory().id());
        assertEquals(0, service.expireDue(10));
        assertEquals(3, service.list(owner,null,null,null,null,100,0).total());
    }

    @Test void userIdsDifferingOnlyByCaseAreDistinctWithinOneBusinessSystem() {
        var upper = PersonalMemoryPrincipal.business("tenant", "UserA", "erp-a");
        var lower = PersonalMemoryPrincipal.business("tenant", "usera", "erp-a");
        var command = new RememberCommand("NOTE", null, null, "相同的内容", null, null, "same-request",
                null, null, null, null, null, null, null);
        long first = service.remember(upper, command).memory().id();
        long second = service.remember(lower, command).memory().id();
        assertNotEquals(first, second);
        assertEquals(1, service.list(upper, null, null, null, null, 50, 0).total());
        assertEquals(1, service.list(lower, null, null, null, null, 50, 0).total());
        assertEquals(404, assertThrows(ResponseStatusException.class, () -> service.get(lower, first)).getStatusCode().value());
    }

    @Test void sameTenantAndUserStaySeparateForReadDedupGroupsAndErase() {
        var a = PersonalMemoryPrincipal.business("tenant", "42", "erp-a");
        var b = PersonalMemoryPrincipal.business("tenant", "42", "erp-b");
        var platform = new PersonalMemoryPrincipal("tenant", "42", null, null, null);
        var command = new RememberCommand("NOTE", null, null, "相同的内容", null, null, "same-request",
                null, null, null, null, null, null, null);
        long first = service.remember(a, command).memory().id();
        long second = service.remember(b, command).memory().id();
        long old = service.remember(platform, command).memory().id();
        assertNotEquals(first, second); assertNotEquals(first, old); assertNotEquals(second, old);
        assertEquals("BUSINESS:erp-a", service.export(a).ownerDomain());
        assertEquals("reachai-personal-memory-v5", service.export(a).schema());
        assertTrue(service.hasScopedOwnerData("tenant", "42"));
        assertFalse(service.hasScopedOwnerData("tenant", "unknown"));
        assertEquals(1, service.list(a, null, null, null, null, 50, 0).total());
        assertEquals(1, service.list(b, null, null, null, null, 50, 0).total());
        assertEquals(404, assertThrows(ResponseStatusException.class, () -> service.get(b, first)).getStatusCode().value());
        assertEquals(404, assertThrows(ResponseStatusException.class, () -> service.forget(platform, first, "foreign-revision")).getStatusCode().value());
        assertNotEquals(groups.tree(a).layers().get(0).groups().get(0).id(), groups.tree(b).layers().get(0).groups().get(0).id());
        service.eraseAll(a, new PersonalMemoryService.EraseAllCommand(PersonalMemoryService.ERASE_ALL_CONFIRMATION,
                service.erasePreview(a).revision()));
        assertEquals(0, service.list(a, null, null, null, null, 50, 0).total());
        assertEquals(1, service.list(b, null, null, null, null, 50, 0).total());
        assertEquals(1, service.list(platform, null, null, null, null, 50, 0).total());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM control_personal_memory", Integer.class));
    }

    @Test void recallDoesNotMixSameUserAcrossBusinessSystemsOrPlatformDomain() {
        var a = PersonalMemoryPrincipal.business("tenant", "42", "erp-a");
        var b = PersonalMemoryPrincipal.business("tenant", "42", "erp-b");
        var platform = new PersonalMemoryPrincipal("tenant", "42", null, null, null);
        service.remember(a, new RememberCommand("PREFERENCE", null, null, "系统甲偏好", null, null, null,
                null, null, null, null, null, null, null));
        service.remember(b, new RememberCommand("PREFERENCE", null, null, "系统乙偏好", null, null, null,
                null, null, null, null, null, null, null));
        service.remember(platform, new RememberCommand("PREFERENCE", null, null, "平台偏好", null, null, null,
                null, null, null, null, null, null, null));
        var recall = new PersonalMemoryRecallService(service,
                new PersonalMemorySharedQueryService(service, mock(PersonalMemoryIdentityLinkLookup.class)), 8, 6000);
        String first = recall.recall(a, java.util.Map.of("message", "偏好", "projectCode", "erp-a")).toString();
        String second = recall.recall(b, java.util.Map.of("message", "偏好", "projectCode", "erp-b")).toString();
        assertTrue(first.contains("系统甲偏好"));
        assertFalse(first.contains("系统乙偏好"));
        assertFalse(first.contains("平台偏好"));
        assertTrue(second.contains("系统乙偏好"));
        assertFalse(second.contains("系统甲偏好"));
        assertFalse(second.contains("平台偏好"));
    }

    @Test void knowledgeCandidatesAreRecheckedAgainstOwnerAndDeletedRows() {
        var a = PersonalMemoryPrincipal.business("tenant", "42", "erp-a");
        var b = PersonalMemoryPrincipal.business("tenant", "42", "erp-b");
        var platform = new PersonalMemoryPrincipal("tenant", "42", null, null, null);
        var command = new RememberCommand("NOTE", null, null, "候选内容", null, null, null,
                null, null, null, null, null, null, null);
        long own = service.remember(a, command).memory().id();
        long other = service.remember(b, command).memory().id();
        long old = service.remember(platform, command).memory().id();
        long deleted = service.remember(a, new RememberCommand("NOTE", null, null, "已删除内容", null,
                null, null, null, null, null, null, null, null, null)).memory().id();
        service.forget(a, deleted, service.get(a, deleted).revision());

        var knowledge = mock(PersonalMemoryKnowledgeQueryClient.class);
        when(knowledge.queryScoped(eq(a), any(), any(), eq(24)))
                .thenReturn(new PersonalMemoryKnowledgeQueryClient.QueryAttempt(
                        PersonalMemoryKnowledgeQueryMode.ACTIVE, true, true,
                        List.of(other, old, deleted, own), 0, "SUCCESS"));
        var withKnowledge = new PersonalMemoryService(memoryMapper, groups, new ObjectMapper(),
                guard, null, knowledge, null, 1000);
        var result = withKnowledge.query(a, new PersonalMemoryService.QueryCommand(
                "候选", null, 8, 6000, null, null, null, "erp-a"));
        assertEquals(List.of(own), result.hits().stream().map(PersonalMemoryService.QueryHit::id).toList());
    }

    @Test void employeeConnectionCannotForgetAnUnconnectedProjectMemory() {
        var owner = PersonalMemoryPrincipal.business("tenant", "42", "erp-a");
        long otherProject = service.remember(owner, new RememberCommand("NOTE", null, null, "其他项目记忆",
                null, null, null, null, null, null, null, "erp-b", null, null)).memory().id();
        long connected = service.remember(owner, new RememberCommand("NOTE", null, null, "已连接项目记忆",
                null, null, null, null, null, null, null, "erp-a", null, null)).memory().id();
        long personal = service.remember(owner, new RememberCommand("NOTE", null, null, "个人记忆",
                null, null, null, null, null, null, null, null, null, null)).memory().id();
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> service.forgetInProjects(owner, otherProject, java.util.Set.of("erp-a"),
                service.get(owner, otherProject).revision())).getStatusCode().value());
        assertNotNull(service.get(owner, otherProject));
        service.forgetInProjects(owner, connected, java.util.Set.of("erp-a"),
                service.get(owner, connected).revision());
        service.forgetInProjects(owner, personal, java.util.Set.of("erp-a"),
                service.get(owner, personal).revision());
        assertEquals(404, assertThrows(ResponseStatusException.class, () -> service.get(owner, connected)).getStatusCode().value());
        assertEquals(404, assertThrows(ResponseStatusException.class, () -> service.get(owner, personal)).getStatusCode().value());
    }

    @Test void sharedRecallTracksLiveBindingWithoutReadingOtherProjectOrPlatformData() {
        jdbc.execute("CREATE TABLE control_business_user (id BIGINT PRIMARY KEY, tenant_id VARCHAR(96), status VARCHAR(24))");
        jdbc.execute("CREATE TABLE control_external_user_binding (id BIGINT PRIMARY KEY, tenant_id VARCHAR(96), business_user_id BIGINT, app_id VARCHAR(96), external_user_id VARCHAR(128), status VARCHAR(24))");
        jdbc.execute("CREATE TABLE control_personal_memory_identity_link (id BIGINT PRIMARY KEY, tenant_id VARCHAR(96), left_binding_id BIGINT, right_binding_id BIGINT, left_business_user_id BIGINT, right_business_user_id BIGINT, left_app_id VARCHAR(96), left_external_user_id VARCHAR(128), right_app_id VARCHAR(96), right_external_user_id VARCHAR(128), state VARCHAR(16), active_marker TINYINT)");
        jdbc.update("INSERT INTO control_business_user VALUES (1,'tenant','ACTIVE'),(2,'tenant','ACTIVE')");
        jdbc.update("INSERT INTO control_external_user_binding VALUES (11,'tenant',1,'erp-a','42','ACTIVE'),(12,'tenant',2,'erp-b','99','ACTIVE')");
        jdbc.update("INSERT INTO control_personal_memory_identity_link VALUES (7,'tenant',11,12,1,2,'erp-a','42','erp-b','99','REVOKED',NULL)");
        var a = PersonalMemoryPrincipal.business("tenant", "42", "erp-a");
        var b = PersonalMemoryPrincipal.business("tenant", "99", "erp-b");
        var platform = new PersonalMemoryPrincipal("tenant", "42", null, null, null);
        service.remember(a, new RememberCommand("PREFERENCE", null, null, "甲的偏好", null, null, null,
                null, null, null, null, null, null, null));
        service.remember(b, new RememberCommand("PREFERENCE", null, null, "乙的个人偏好", null, null, null,
                null, null, null, null, null, null, null));
        service.remember(b, new RememberCommand("PREFERENCE", null, null, "乙的项目偏好", null, null, null,
                null, null, null, null, "erp-b", null, null));
        service.remember(platform, new RememberCommand("PREFERENCE", null, null, "平台偏好", null, null, null,
                null, null, null, null, null, null, null));
        PersonalMemoryIdentityLinkLookupTest.installDirectory(jdbc);
        var shared = new PersonalMemorySharedQueryService(service, new PersonalMemoryIdentityLinkLookup(
                jdbc, new PersonalMemorySettingsService(jdbc, guard), "default"));
        var recall = new PersonalMemoryRecallService(service, shared, 8, 6000);
        var command = new PersonalMemoryService.QueryCommand("偏好", null, 8, 6000, null, null, null, "erp-a");
        assertEquals(1, shared.query(a, command).hits().size());
        assertFalse(recall.recall(a, java.util.Map.of("message", "偏好", "projectCode", "erp-a")).toString().contains("乙的个人偏好"));
        jdbc.update("UPDATE control_personal_memory_identity_link SET state='ACTIVE', active_marker=1 WHERE id=7");
        String linked = shared.query(a, command).hits().toString();
        assertTrue(linked.contains("甲的偏好"));
        assertTrue(linked.contains("乙的个人偏好"));
        assertFalse(linked.contains("乙的项目偏好"));
        assertFalse(linked.contains("平台偏好"));
        String payload = recall.recall(a, java.util.Map.of("message", "偏好", "projectCode", "erp-a")).toString();
        assertTrue(payload.contains("乙的个人偏好"));
        assertFalse(payload.contains("乙的项目偏好"));
        jdbc.update("UPDATE control_personal_memory_identity_link SET state='REVOKED', active_marker=NULL WHERE id=7");
        assertEquals(1, shared.query(a, command).hits().size());
        assertFalse(recall.recall(a, java.util.Map.of("message", "偏好", "projectCode", "erp-a")).toString().contains("乙的个人偏好"));
    }

    private final PersonalMemoryProposalService.ConnectionAccess access =
            mock(PersonalMemoryProposalService.ConnectionAccess.class);

    private PersonalMemoryProposalService proposals() {
        var settings = new PersonalMemorySettingsService(jdbc,guard);
        service.useSettings(settings);
        return new PersonalMemoryProposalService(jdbc,new ObjectMapper(),guard,settings,service,groups,access);
    }
    private PersonalMemoryProposalService.Change add(String text) {
        return new PersonalMemoryProposalService.Change("SAVE",null,null,"NOTE",null,text,null,null,null,null,"session","test");
    }
    private String decide(PersonalMemoryProposalService queue, String id, boolean confirm) {
        var tx = new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
        return tx.execute(status -> queue.decide(owner,id,confirm).state());
    }

    @Test void workFeedUsesRecordedCreationTimeAndOnlyTheCurrentOwnersLiveProposals() {
        var queue = proposals();
        var resolver = new PersonalMemoryIdentityResolver(mock(RuntimeUserMappingLookup.class), "default");
        var actor = new PlatformAuthenticatedSession(new PlatformPrincipal(42L, "alex", "Alex"),
                "session", null, List.of(), List.of(), List.of());
        var platform = resolver.resolveAttestedPlatformPrincipal(actor.user(), actor.sessionId(), null);
        var id = queue.propose(platform, null, "turn", add("仅在记忆管理中展示"), java.util.Set.of()).id();
        queue.propose(PersonalMemoryPrincipal.business("default", "42", "erp"),
                null, "turn", add("其他身份域"), java.util.Set.of());
        jdbc.update("UPDATE control_memory_proposal SET created_at='2020-03-02 12:34:56' WHERE proposal_key=?", id);
        var source = new MemoryWorkSource(resolver, queue);
        var feed = source.load(actor);
        assertEquals(1, feed.size());
        assertEquals(id, feed.get(0).ref());
        assertEquals(java.time.Instant.parse("2020-03-02T12:34:56Z").toEpochMilli(), feed.get(0).updatedAt());
        assertFalse(feed.toString().contains("仅在记忆管理中展示"));
        jdbc.update("UPDATE control_memory_proposal SET expires_at='2020-03-02 13:00:00' WHERE proposal_key=?", id);
        assertTrue(source.load(actor).isEmpty());
    }

    @Test void proposalAllowsThirtyMinutesFromCreationAndRetriesKeepTheOriginalDeadline() {
        var queue = proposals();
        var request = add("回到对话后再确认");
        var receipt = queue.propose(owner,null,"turn",request,java.util.Set.of());
        var created = queue.pendingWork(owner).get(0).createdAt();
        assertEquals(created.plusMinutes(30),queue.list(owner).get(0).expiresAt());

        // Simulate leaving for 20 minutes and reopening the same pending proposal.
        var earlier = created.minusMinutes(20);
        jdbc.update("UPDATE control_memory_proposal SET created_at=?, expires_at=? WHERE proposal_key=?",
                earlier, earlier.plusMinutes(30), receipt.id());
        assertEquals(receipt,queue.propose(owner,null,"turn",request,java.util.Set.of()));
        assertEquals(earlier.plusMinutes(30),queue.list(owner).get(0).expiresAt());
        assertEquals("SAVED",decide(queue,receipt.id(),true));
    }

    @Test void onlyAnOwnerClickCanApplyTheProposalOnceWithLiveConnection() {
        var queue = proposals();
        when(access.valid(5L,owner,null)).thenReturn(true);
        var req = add("核对来源后回答");
        var id = queue.propose(owner,5L,"turn",req,java.util.Set.of()).id();
        assertEquals(id,queue.propose(owner,5L,"turn",req,java.util.Set.of()).id());
        assertEquals(1,queue.list(owner).size());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM control_personal_memory",Integer.class));
        var stranger = PersonalMemoryPrincipal.business("tenant","User-1","another");
        assertTrue(queue.list(stranger).isEmpty());
        assertThrows(ResponseStatusException.class,() -> queue.decide(stranger,id,true));
        assertThrows(ResponseStatusException.class,() -> queue.status(owner,6L,id));
        when(access.valid(5L,owner,null)).thenReturn(false);
        assertThrows(ResponseStatusException.class,() -> decide(queue,id,true));
        assertEquals("PENDING",queue.status(owner,5L,id).state());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM control_personal_memory",Integer.class));
        assertEquals("CANCELLED",decide(queue,id,false));
        assertThrows(ResponseStatusException.class,() -> decide(queue,id,true));
        when(access.valid(5L,owner,null)).thenReturn(true);
        var next = queue.propose(owner,5L,"next",req,java.util.Set.of()).id();
        assertEquals("SAVED",decide(queue,next,true));
        assertEquals("SAVED",decide(queue,next,true));
        assertEquals("SAVED",queue.status(owner,5L,next).state());
        assertEquals("核对来源后回答",jdbc.queryForObject("SELECT content FROM control_personal_memory",String.class));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM control_memory_proposal WHERE payload_json IS NOT NULL",Integer.class));
    }

    @Test void staleEditsExpiredAndPausedProposalsCannotCommit() {
        var queue = proposals();
        var record = service.remember(owner,note("第一次",null,"v1")).memory();
        var edit = new PersonalMemoryProposalService.Change("UPDATE",record.id(),record.revision(),null,null,
                "第二次",null,null,null,null,"session","assistant");
        var id = queue.propose(owner,null,"turn",edit,java.util.Set.of()).id();
        service.update(owner,record.id(),new PersonalMemoryService.UpdateCommand(null,null,"手工编辑",null,null,null,record.revision()));
        assertThrows(ResponseStatusException.class,() -> decide(queue,id,true));
        assertEquals("手工编辑",jdbc.queryForObject("SELECT content FROM control_personal_memory",String.class));
        var expired = queue.propose(owner,null,"expired",add("过期"),java.util.Set.of()).id();
        jdbc.update("UPDATE control_memory_proposal SET expires_at='2020-01-01 00:00:00' WHERE proposal_key=?",expired);
        assertThrows(ResponseStatusException.class,() -> decide(queue,expired,true));
        queue.purgeExpired();
        var pending = queue.propose(owner,null,"last",add("待取消"),java.util.Set.of()).id();
        var settings = new PersonalMemorySettingsService(jdbc,guard);
        settings.disableWriting(owner);
        assertThrows(ResponseStatusException.class,() -> queue.propose(owner,null,"last",add("关闭后"),java.util.Set.of()));
        settings.save(owner, PersonalMemorySettingsService.Settings.INHERIT);
        assertThrows(ResponseStatusException.class,() -> decide(queue,pending,true));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM control_memory_proposal",Integer.class));
    }

    @Test void changesToTheSamePreferenceRequireItsCurrentVersionAndKeepTheGroup() {
        var queue = proposals();
        var first = service.remember(owner,new RememberCommand("PREFERENCE",null,null,"用中文回答",null,null,"first",
                "MANUAL",null,null,null,null,null, null)).memory();
        var next = new PersonalMemoryProposalService.Change("SAVE",null,null,"PREFERENCE",null,"用英语回答",null,null,null,null,"s","a");
        var pending = queue.propose(owner,null,"turn",next,java.util.Set.of());
        assertEquals("用中文回答",queue.list(owner).get(0).change().previous());
        assertEquals("UPDATE",queue.list(owner).get(0).change().operation());
        assertEquals("UPDATED",decide(queue,pending.id(),true));
        var updated = service.get(owner,first.id());
        assertEquals("用英语回答",updated.content());
        assertEquals(first.groupId(),updated.groupId());
        assertNotEquals(first.revision(),updated.revision());
        assertEquals(1,service.list(owner,null,null,null,null,10,0).total());
        service.update(owner,first.id(),new PersonalMemoryService.UpdateCommand("NOTE",null,null,null,null,null,updated.revision()));
        assertNull(memoryMapper.selectById(first.id()).getSemanticKey());
    }
}
