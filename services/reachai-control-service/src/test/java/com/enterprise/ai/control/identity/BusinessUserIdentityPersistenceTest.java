package com.enterprise.ai.control.identity;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class BusinessUserIdentityPersistenceTest {
    private SqlSession session;
    private JdbcTemplate jdbc;
    private BusinessUserDirectoryController controller;

    @BeforeEach void setup() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:business_identity_" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(source);
        jdbc.execute("""
                CREATE TABLE control_business_user (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(96),
                 global_user_id VARCHAR(128), display_name VARCHAR(128), email VARCHAR(128), mobile VARCHAR(64),
                 wecom_user_id VARCHAR(128), feishu_user_id VARCHAR(128),
                 status VARCHAR(24), source VARCHAR(32), last_seen_at TIMESTAMP, created_at TIMESTAMP, updated_at TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE control_external_user_binding (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(96),
                 business_user_id BIGINT, app_id VARCHAR(96), external_user_id VARCHAR(128), external_user_name VARCHAR(128),
                 dept_id VARCHAR(128), dept_name VARCHAR(128), status VARCHAR(24), last_seen_at TIMESTAMP,
                 created_at TIMESTAMP, updated_at TIMESTAMP, UNIQUE (tenant_id, app_id, external_user_id))
                """);
        jdbc.execute("""
                CREATE TABLE control_external_user_role_binding (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(96),
                 business_user_id BIGINT, app_id VARCHAR(96), external_user_id VARCHAR(128), role_code VARCHAR(96),
                 role_name VARCHAR(128), source VARCHAR(32), status VARCHAR(24), created_at TIMESTAMP, updated_at TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE control_embed_session (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(96) NOT NULL,
                 external_user_id VARCHAR(128), global_user_id VARCHAR(128), status VARCHAR(24))
                """);
        var config = new MybatisConfiguration(); config.setMapUnderscoreToCamelCase(true);
        config.addMapper(BusinessUserMapper.class); config.addMapper(ExternalUserBindingMapper.class);
        config.addMapper(ExternalUserRoleBindingMapper.class);
        config.addMapper(com.enterprise.ai.control.platform.PlatformEmbedSessionMapper.class);
        var factory = new MybatisSqlSessionFactoryBean(); factory.setDataSource(source); factory.setConfiguration(config);
        session = factory.getObject().openSession(true);
        controller = new BusinessUserDirectoryController(session.getMapper(BusinessUserMapper.class),
                session.getMapper(ExternalUserBindingMapper.class), session.getMapper(ExternalUserRoleBindingMapper.class),
                mock(PlatformRequestAuthorization.class), mock(PlatformAuthAuditService.class), mock(PlatformUserMapper.class));
        jdbc.update("INSERT INTO control_business_user(id,tenant_id,global_user_id,status) VALUES (7,'default','user-7','ACTIVE'),(8,'default','user-8','ACTIVE')");
        jdbc.update("INSERT INTO control_external_user_binding(id,tenant_id,business_user_id,app_id,external_user_id,status) VALUES (11,'default',8,'old-app','old-user','ACTIVE')");
        jdbc.update("INSERT INTO control_external_user_role_binding(tenant_id,business_user_id,app_id,external_user_id,role_code,status) VALUES ('default',8,'old-app','old-user','ADMIN','ACTIVE')");
    }
    @AfterEach void close() { if (session != null) session.close(); }

    @Test void legacyErasureDetectsDisabledBusinessBindingsAndOldEmbedSessions() {
        var guard = new com.enterprise.ai.control.compliance.BusinessIdentityErasureGuard(
                new ExternalUserBindingErasureLookup(session.getMapper(ExternalUserBindingMapper.class)),
                new com.enterprise.ai.control.platform.PlatformEmbedSessionErasureLookup(
                        session.getMapper(com.enterprise.ai.control.platform.PlatformEmbedSessionMapper.class)));
        jdbc.update("UPDATE control_external_user_binding SET status='DISABLED' WHERE id=11");
        jdbc.update("INSERT INTO control_embed_session(tenant_id,external_user_id,global_user_id,status) VALUES ('default','embed-user','global-user','EXPIRED'),('tenant-b','other-tenant','other-global','EXPIRED')");
        assertTrue(guard.hasPotentialBusinessIdentity("default", "old-user"));
        assertTrue(guard.hasPotentialBusinessIdentity("default", "embed-user"));
        assertTrue(guard.hasPotentialBusinessIdentity("default", "global-user"));
        assertTrue(guard.hasPotentialBusinessIdentity("tenant-b", "other-tenant"));
        assertFalse(guard.hasPotentialBusinessIdentity("default", "other-tenant"));
        assertFalse(guard.hasPotentialBusinessIdentity("default", "other-global"));
        assertFalse(guard.hasPotentialBusinessIdentity("tenant-b", "embed-user"));
        assertFalse(guard.hasPotentialBusinessIdentity("default", "other-user"));
    }

    @Test void matchingExternalIdsInDifferentSystemsStaySeparate() {
        var sync = new BusinessUserSyncService(session.getMapper(BusinessUserMapper.class),
                session.getMapper(ExternalUserBindingMapper.class), session.getMapper(ExternalUserRoleBindingMapper.class),
                mock(PersonnelDirectory.class));
        var first = sync.sync(new BusinessUserSyncService.AttestedBusinessUser(
                "default", "erp-a", "42", "A", List.of()));
        var second = sync.sync(new BusinessUserSyncService.AttestedBusinessUser(
                "default", "erp-b", "42", "B", List.of()));
        assertNotEquals(first.businessUserId(), second.businessUserId());
        assertNotEquals(first.globalUserId(), second.globalUserId());
        assertEquals(first.businessUserId(), sync.sync(new BusinessUserSyncService.AttestedBusinessUser(
                "default", "erp-a", "42", "A", List.of())).businessUserId());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM control_external_user_binding WHERE external_user_id='42'", Integer.class));
    }

    @Test void syncingRolesDoesNotDeleteCaseDistinctIdentitiesUnderCaseInsensitiveCollation() {
        jdbc.execute("ALTER TABLE control_external_user_role_binding ALTER COLUMN app_id VARCHAR_IGNORECASE(96)");
        jdbc.execute("ALTER TABLE control_external_user_role_binding ALTER COLUMN external_user_id VARCHAR_IGNORECASE(128)");
        jdbc.execute("ALTER TABLE control_external_user_role_binding ALTER COLUMN source VARCHAR_IGNORECASE(32)");
        jdbc.update("INSERT INTO control_external_user_role_binding(id,tenant_id,business_user_id,app_id,external_user_id,role_code,source,status) VALUES "
                + "(100,'default',8,'old-app','old-user','OLD','BUSINESS_SYSTEM_SYNC','ACTIVE'),"
                + "(101,'default',8,'old-app','OLD-USER','OTHER','BUSINESS_SYSTEM_SYNC','ACTIVE'),"
                + "(102,'default',8,'OLD-APP','old-user','OTHER_APP','BUSINESS_SYSTEM_SYNC','ACTIVE'),"
                + "(103,'default',8,'old-app','old-user','MANUAL','business_system_sync','ACTIVE')");
        var sync = new BusinessUserSyncService(session.getMapper(BusinessUserMapper.class),
                session.getMapper(ExternalUserBindingMapper.class), session.getMapper(ExternalUserRoleBindingMapper.class),
                mock(PersonnelDirectory.class));
        sync.sync(new BusinessUserSyncService.AttestedBusinessUser(
                "default", "old-app", "old-user", "name", List.of("NEW")));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM control_external_user_role_binding WHERE id=100", Integer.class));
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM control_external_user_role_binding WHERE id IN (101,102,103)", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM control_external_user_role_binding WHERE role_code='NEW'", Integer.class));
    }

    @Test void rejectsReparentingAndReplacesRolesWhenTheOwnerChangesItsOwnIdentityKey() {
        var request = mock(HttpServletRequest.class);
        var command = new BusinessUserDirectoryController.ExternalIdentityCommand(11L, "new-app", "new-user", "name", null, null, "ACTIVE", List.of("READER"));
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> controller.saveBusinessUserIdentity(request, 7L, command)).getStatusCode().value());
        assertEquals(8L, jdbc.queryForObject("SELECT business_user_id FROM control_external_user_binding WHERE id=11", Long.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM control_external_user_role_binding WHERE role_code='ADMIN'", Integer.class));
        controller.saveBusinessUserIdentity(request, 8L, command);
        assertEquals("new-app", jdbc.queryForObject("SELECT app_id FROM control_external_user_binding WHERE id=11", String.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM control_external_user_role_binding WHERE role_code='ADMIN'", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM control_external_user_role_binding WHERE tenant_id='default' AND business_user_id=8 AND app_id='new-app' AND external_user_id='new-user' AND role_code='READER'", Integer.class));
    }

    @Test void creatingIdentityDoesNotOverwriteCaseDistinctExistingAccount() {
        jdbc.execute("ALTER TABLE control_external_user_binding ALTER COLUMN app_id VARCHAR_IGNORECASE(96)");
        jdbc.execute("ALTER TABLE control_external_user_binding ALTER COLUMN external_user_id VARCHAR_IGNORECASE(128)");
        var command = new BusinessUserDirectoryController.ExternalIdentityCommand(
                null, "old-app", "OLD-USER", "new name", null, null, "ACTIVE", List.of("READER"));
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> controller.saveBusinessUserIdentity(mock(HttpServletRequest.class), 8L, command))
                .getStatusCode().value());
        assertEquals("old-user", jdbc.queryForObject(
                "SELECT external_user_id FROM control_external_user_binding WHERE id=11", String.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM control_external_user_role_binding WHERE role_code='ADMIN'", Integer.class));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM control_external_user_role_binding WHERE role_code='READER'", Integer.class));
    }

    @Test void repeatedIdentitySyncKeepsUnchangedRoleAndAppliesLaterChanges() {
        var sync = new BusinessUserSyncService(session.getMapper(BusinessUserMapper.class),
                session.getMapper(ExternalUserBindingMapper.class), session.getMapper(ExternalUserRoleBindingMapper.class),
                mock(PersonnelDirectory.class));
        var first = new BusinessUserSyncService.AttestedBusinessUser(
                "default", "old-app", "old-user", "Test", List.of("reader"));
        sync.sync(first);
        Long roleId = jdbc.queryForObject("SELECT id FROM control_external_user_role_binding WHERE role_code='reader'", Long.class);

        sync.sync(first);
        assertEquals(roleId, jdbc.queryForObject("SELECT id FROM control_external_user_role_binding WHERE role_code='reader'", Long.class));

        sync.sync(new BusinessUserSyncService.AttestedBusinessUser(
                "default", "old-app", "old-user", "Test", List.of("writer")));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM control_external_user_role_binding WHERE role_code='reader'", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM control_external_user_role_binding WHERE role_code='writer' AND status='ACTIVE'", Integer.class));
    }

    @Test void editingIdentityDoesNotDeleteRolesOfCaseDistinctAccounts() {
        jdbc.execute("ALTER TABLE control_external_user_role_binding ALTER COLUMN app_id VARCHAR_IGNORECASE(96)");
        jdbc.execute("ALTER TABLE control_external_user_role_binding ALTER COLUMN external_user_id VARCHAR_IGNORECASE(128)");
        jdbc.update("INSERT INTO control_external_user_role_binding(id,tenant_id,business_user_id,app_id,external_user_id,role_code,source,status) VALUES "
                + "(101,'default',8,'old-app','OLD-USER','OTHER_OLD','MANUAL','ACTIVE'),"
                + "(102,'default',8,'new-app','NEW-USER','OTHER_NEW','MANUAL','ACTIVE')");
        var command = new BusinessUserDirectoryController.ExternalIdentityCommand(
                11L, "new-app", "new-user", "name", null, null, "ACTIVE", List.of("READER"));
        var saved = controller.saveBusinessUserIdentity(mock(HttpServletRequest.class), 8L, command);
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM control_external_user_role_binding WHERE id IN (101,102)", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM control_external_user_role_binding WHERE role_code='ADMIN'", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM control_external_user_role_binding WHERE role_code='READER'", Integer.class));
        assertEquals(List.of("READER"), saved.getBody().roles().stream()
                .map(BusinessUserDirectoryController.ExternalRoleView::roleCode).toList());
    }
}
