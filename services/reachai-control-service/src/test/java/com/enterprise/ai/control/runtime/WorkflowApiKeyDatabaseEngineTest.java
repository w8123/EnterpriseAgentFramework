package com.enterprise.ai.control.runtime;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.enterprise.ai.common.testing.DatabaseFixture;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.database.DatabaseAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

@EnabledIfEnvironmentVariable(named = "REACHAI_DB_TEST_SCHEMA", matches = DatabaseFixture.SCHEMAS)
class WorkflowApiKeyDatabaseEngineTest {
    @Test
    void employeeSwitchAndIndependentNamedKeysShareOneGate() throws Exception {
        var source = DatabaseFixture.source();
        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.setDatabaseId(new DatabaseAutoConfiguration().reachAiDatabaseIdProvider().getDatabaseId(source));
        config.addMapper(ControlWorkflowApiAccessMapper.class);
        config.addMapper(ControlWorkflowApiKeyMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setConfiguration(config);
        try (var session = factory.getObject().openSession(false)) {
            var access = session.getMapper(ControlWorkflowApiAccessMapper.class);
            var keys = session.getMapper(ControlWorkflowApiKeyMapper.class);
            var authorization = mock(WorkflowExternalApiAuthorization.class);
            var service = new WorkflowExternalApiAccessService(access, mock(PlatformAuthAuditService.class), keys, authorization);
            var actor = new PlatformAuthenticatedSession(new PlatformPrincipal(99L, "dev", "Dev"),
                    "session", LocalDateTime.now().plusHours(1), List.of("DEVELOPER"), List.of("workflow:publish"), List.of());
            String id = "wf_" + UUID.randomUUID();
            var meta = new WorkflowExternalApiAccessService.WorkflowMeta(id, 1L, "demo", "测试", "test", true, 1L, "1.0.0");
            org.mockito.Mockito.when(authorization.require(actor, id, "workflow:publish")).thenReturn(meta);
            try {
                service.updateEnabled(actor, id, true);
                assertTrue(service.findEnabledWorkflow(id).isPresent());
                assertTrue(service.listKeys(meta).isEmpty());
                var first = service.createKey(actor, id, "调用方一", null, 15);
                var next = service.createKey(actor, id, "调用方二", LocalDateTime.now().plusHours(1), 30);
                var stored = keys.findByWorkflowAndKeyId(id, first.key().keyId());
                assertEquals(WorkflowExternalApiAccessService.digest(first.secret()), stored.getSecretHash());
                assertEquals(15, service.authenticate(id, first.secret()).rateLimitPerMinute());
                assertNotNull(keys.findByWorkflowAndKeyId(id, first.key().keyId()).getLastUsedAt());
                service.updateEnabled(actor, id, false);
                assertTrue(service.findEnabledWorkflow(id).isEmpty());
                assertEquals(0, keys.touchLastUsed(stored.getKeyId(), stored.getSecretHash(), LocalDateTime.now()));
                service.updateEnabled(actor, id, true);
                service.revokeKey(actor, id, first.key().keyId());
                assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class,
                        () -> service.authenticate(id, first.secret())).getStatusCode());
                assertEquals(next.key().keyId(), service.authenticate(id, next.secret()).keyId());
                service.deleteWorkflow(id, () -> org.springframework.http.ResponseEntity.noContent().build());
                assertTrue(service.listKeys(meta).isEmpty());
                assertTrue(service.findEnabledWorkflow(id).isEmpty());
            } finally {
                session.rollback(true);
            }
        }
    }
}
