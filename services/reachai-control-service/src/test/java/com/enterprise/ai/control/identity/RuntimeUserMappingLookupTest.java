package com.enterprise.ai.control.identity;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

class RuntimeUserMappingLookupTest {
    private final RuntimeUserMappingMapper mapper = mock(RuntimeUserMappingMapper.class);
    private final RuntimeUserMappingLookup lookup = new RuntimeUserMappingLookup(mapper);
    private JdbcTemplate jdbc;

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:personnel_lookup_" + java.util.UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE control_platform_user (id BIGINT PRIMARY KEY, status VARCHAR(32))");
        jdbc.execute("CREATE TABLE control_business_user (id BIGINT PRIMARY KEY, tenant_id VARCHAR(64), status VARCHAR(32))");
        jdbc.execute("CREATE TABLE control_personnel_identity (business_user_id BIGINT PRIMARY KEY, user_id BIGINT)");
        jdbc.execute("""
                CREATE TABLE control_external_user_binding (
                  id BIGINT PRIMARY KEY,
                  tenant_id VARCHAR(64),
                  business_user_id BIGINT,
                  app_id VARCHAR(96),
                  external_user_id VARCHAR(128),
                  status VARCHAR(32)
                )
                """);
        jdbc.update("INSERT INTO control_platform_user(id, status) VALUES (7, 'ACTIVE')");
        jdbc.update("INSERT INTO control_business_user(id, tenant_id, status) VALUES (101, 'default', 'ACTIVE')");
        jdbc.update("INSERT INTO control_personnel_identity(business_user_id, user_id) VALUES (101, 7)");
        jdbc.update("INSERT INTO control_external_user_binding(id, tenant_id, business_user_id, app_id, external_user_id, status) "
                + "VALUES (1, 'default', 101, 'yudao-erp', 'erp-admin', 'ACTIVE')");

        lookup.setJdbcTemplate(jdbc);
    }

    @Test
    void onlyCurrentPersonnelBindingsCanAuthorizeEmployeeOperations() {
        RuntimeUserMappingEntity old = new RuntimeUserMappingEntity();
        old.setRuntimeUserId("legacy-owner");
        old.setPlatformUserId(7L);
        old.setTenantId("default");
        when(mapper.selectList(any())).thenReturn(List.of(old));

        assertEquals(List.of("erp-admin"), lookup.activeExternalUserIds("default", 7L, "yudao-erp"));
        assertEquals(7L, lookup.activePlatformUserId("default", "yudao-erp:erp-admin"));
        assertEquals(List.of(), lookup.activeExternalUserIds("default", 7L, "other"));
        assertEquals(List.of(), lookup.activeExternalUserIds("other", 7L, "yudao-erp"));
        jdbc.update("INSERT INTO control_platform_user VALUES (8, 'ACTIVE')");
        jdbc.update("UPDATE control_personnel_identity SET user_id = 8");
        assertEquals(List.of(), lookup.activeExternalUserIds("default", 7L, "yudao-erp"));
        assertEquals(List.of("erp-admin"), lookup.activeExternalUserIds("default", 8L, "yudao-erp"));
        assertEquals(8L, lookup.activePlatformUserId("default", "yudao-erp:erp-admin"));
        jdbc.update("UPDATE control_platform_user SET status = 'INACTIVE' WHERE id = 8");
        assertNull(lookup.activePlatformUserId("default", "yudao-erp:erp-admin"));
        assertEquals(List.of(), lookup.activeExternalUserIds("default", 8L, "yudao-erp"));
        verifyNoInteractions(mapper);
        assertEquals(List.of(), lookup.activeRuntimeUserIds("", 7L));
        assertEquals(List.of(), lookup.activeRuntimeUserIds("default", null));
        assertEquals(List.of("legacy-owner"), lookup.activeRuntimeUserIds("default", 7L));
        assertEquals(7L, lookup.activePlatformUserId("default", "legacy-owner"));
    }

    @Test
    void directoryFailureCannotReviveHistoricalMappings() {
        jdbc.execute("DROP TABLE control_personnel_identity");
        assertThrows(org.springframework.dao.DataAccessException.class,
                () -> lookup.activeExternalUserIds("default", 7L, "yudao-erp"));
        assertThrows(org.springframework.dao.DataAccessException.class,
                () -> lookup.activePlatformUserId("default", "yudao-erp:erp-admin"));
        verifyNoInteractions(mapper);
    }
}
