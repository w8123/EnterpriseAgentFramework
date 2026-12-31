package com.enterprise.ai.control.runtime;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.enterprise.ai.common.testing.DatabaseFixture;
import com.enterprise.ai.common.workflow.WorkflowDeletionReceipts;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.client.runtime.WorkflowDeletionReceiptClient;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.database.DatabaseAutoConfiguration;
import com.enterprise.ai.database.DatabaseVendor;
import com.enterprise.ai.database.SchemaManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkflowApiKeyConcurrencyTest {
    @Test
    void concurrentIssuanceRespectsQuotaAndWorkflowDeletion() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:keys_" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var baseline = new SchemaManager(DatabaseVendor.MYSQL);
        var jdbc = new JdbcTemplate(source);
        for (String table : List.of("control_workflow_api_access", "control_workflow_api_key")) {
            jdbc.execute(baseline.mysqlTableDdl(table).split(" ENGINE=")[0]);
        }
        checkIssuance(source, false);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "REACHAI_DB_TEST_SCHEMA", matches = DatabaseFixture.SCHEMAS)
    void concurrentIssuanceAndDeletionOnDedicatedDatabase() throws Exception {
        checkIssuance(DatabaseFixture.source(), true);
    }

    private void checkIssuance(DataSource source, boolean engine) throws Exception {
        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        if (engine) config.setDatabaseId(new DatabaseAutoConfiguration().reachAiDatabaseIdProvider().getDatabaseId(source));
        config.addMapper(ControlWorkflowApiAccessMapper.class);
        config.addMapper(ControlWorkflowApiKeyMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setConfiguration(config);
        var session = new SqlSessionTemplate(factory.getObject());
        var keys = session.getMapper(ControlWorkflowApiKeyMapper.class);
        var access = session.getMapper(ControlWorkflowApiAccessMapper.class);
        var authorization = mock(WorkflowExternalApiAuthorization.class);
        var service = new WorkflowExternalApiAccessService(access,
                mock(PlatformAuthAuditService.class), keys, authorization);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var actor = new PlatformAuthenticatedSession(new PlatformPrincipal(99L, "dev", "Dev"),
                "session", LocalDateTime.now().plusHours(1), List.of("DEVELOPER"), List.of("workflow:publish"), List.of());
        String id = "wf_" + UUID.randomUUID();
        var meta = new WorkflowExternalApiAccessService.WorkflowMeta(id, 1L, "demo", "test", "test", true, 1L, "1.0.0");
        when(authorization.require(actor, id, "workflow:publish")).thenReturn(meta);
        deletionAndIssuance(source, actor, access, keys);
        int writers = 8;
        var pool = Executors.newFixedThreadPool(writers);
        var start = new CyclicBarrier(writers);
        Callable<Integer> issue = () -> {
            start.await(10, TimeUnit.SECONDS);
            try {
                tx.execute(status -> service.createKey(actor, id, "parallel", null, null));
                return 1;
            } catch (ResponseStatusException full) {
                assertEquals(HttpStatus.BAD_REQUEST, full.getStatusCode());
                assertTrue(full.getReason().contains("20"));
                return 0;
            }
        };
        try {
            var batch = java.util.Collections.nCopies(writers, issue);
            for (var first : pool.invokeAll(batch, 30, TimeUnit.SECONDS)) assertEquals(1, first.get());
            assertEquals(writers, keys.countActive(id, LocalDateTime.now()));
            assertEquals(99L, access.selectById(id).getCreatedByUserId());
            assertFalse(service.getAccess(meta).enabled());
            tx.executeWithoutResult(status -> {
                for (int i = writers; i < 19; i++) service.createKey(actor, id, "seed" + i, null, null);
            });
            int granted = 0;
            for (var next : pool.invokeAll(batch, 30, TimeUnit.SECONDS)) granted += next.get();
            assertEquals(1, granted);
            assertEquals(20, keys.countActive(id, LocalDateTime.now()));
            var one = service.listKeys(meta).get(0);
            tx.executeWithoutResult(status -> service.revokeKey(actor, id, one.keyId()));
            tx.executeWithoutResult(status -> service.createKey(actor, id, "replacement", null, null));
            assertEquals(20, keys.countActive(id, LocalDateTime.now()));
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(15, TimeUnit.SECONDS);
            tx.executeWithoutResult(status -> service.deleteWorkflow(id, () -> ResponseEntity.noContent().build()));
        }
    }

    private static WorkflowExternalApiAccessService replica(DataSource source, ControlWorkflowApiAccessMapper access,
                                                              ControlWorkflowApiKeyMapper keys,
                                                              WorkflowExternalApiAuthorization authorization) {
        var service = new WorkflowExternalApiAccessService(access, mock(PlatformAuthAuditService.class), keys, authorization);
        var transactions = new TransactionInterceptor();
        transactions.setTransactionManager(new DataSourceTransactionManager(source));
        transactions.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        var proxy = new ProxyFactory(service);
        proxy.addAdvice(transactions);
        return (WorkflowExternalApiAccessService) proxy.getProxy();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    // Separate service proxies and transactions, sharing only the database and the simulated Runtime.
    private void deletionAndIssuance(DataSource source, PlatformAuthenticatedSession actor,
                                     ControlWorkflowApiAccessMapper access, ControlWorkflowApiKeyMapper keys)
            throws Exception {
        var runtime = mock(RuntimeProxyClient.class);
        var permissions = mock(RuntimeManagementAccess.class);
        when(permissions.require("workflow:publish")).thenReturn(actor);
        var authorization = new WorkflowExternalApiAuthorization(permissions, runtime);
        var issuer = replica(source, access, keys, authorization);
        var remover = replica(source, access, keys, authorization);
        var controller = new WorkflowExternalApiManagementController(permissions, issuer);
        var request = new WorkflowExternalApiManagementController.CreateKeyRequest("test", null, null, null);
        var enable = new WorkflowExternalApiManagementController.UpdateEnabledRequest(true);
        var pool = Executors.newFixedThreadPool(3);
        var present = new AtomicBoolean(true);
        var pauseLookup = new AtomicBoolean();
        var issuing = new CountDownLatch(1);
        var finishIssuance = new CountDownLatch(1);
        when(runtime.workflowWorkingCopy(anyString())).thenAnswer(call -> {
            if (pauseLookup.get()) {
                issuing.countDown();
                await(finishIssuance);
            }
            if (!present.get()) return ResponseEntity.notFound().build();
            return ResponseEntity.ok(Map.of("workflowId", (String) call.getArgument(0),
                    "projectId", 1L, "projectCode", "test", "keySlug", "test"));
        });
        String id = "wf_" + UUID.randomUUID();
        try {
            for (boolean existing : new boolean[]{false, true}) {
                present.set(true);
                if (existing) {
                    controller.updateEnabled(id, enable);
                    controller.createKey(id, request);
                }
                // A rejected or interrupted deletion must leave the original gate and keys intact.
                assertEquals(HttpStatus.BAD_REQUEST, remover.deleteWorkflow(id,
                        () -> ResponseEntity.badRequest().build()).getStatusCode());
                assertThrows(IllegalStateException.class, () -> remover.deleteWorkflow(id, () -> {
                    throw new IllegalStateException("delete rejected");
                }));
                var unconfirmed = assertThrows(ResponseStatusException.class, () -> remover.deleteWorkflow(id,
                        () -> ResponseEntity.ok(Map.of("code", 500, "message", "not deleted"))));
                assertEquals(HttpStatus.BAD_GATEWAY, unconfirmed.getStatusCode());
                assertEquals(existing, access.selectById(id) != null);
                assertEquals(existing ? 1 : 0, keys.listByWorkflow(id).size());

                var deleting = new CountDownLatch(1);
                var finishDelete = new CountDownLatch(1);
                var deletion = pool.submit(() -> remover.deleteWorkflow(id, () -> {
                    deleting.countDown();
                    await(finishDelete);
                    present.set(false);
                    return ResponseEntity.noContent().build();
                }));
                try {
                    await(deleting);
                    var started = new CountDownLatch(2);
                    var key = pool.submit(() -> {
                        started.countDown();
                        return assertThrows(ResponseStatusException.class, () -> controller.createKey(id, request));
                    });
                    var toggle = pool.submit(() -> {
                        started.countDown();
                        return assertThrows(ResponseStatusException.class, () -> controller.updateEnabled(id, enable));
                    });
                    await(started);
                    // A different workflow is independent even while this deletion is paused.
                    String other = id + "_other";
                    try {
                        assertEquals(HttpStatus.CREATED, controller.createKey(other, request).getStatusCode());
                    } finally {
                        remover.deleteWorkflow(other, () -> ResponseEntity.noContent().build());
                    }
                    assertThrows(TimeoutException.class, () -> key.get(150, TimeUnit.MILLISECONDS));
                    assertThrows(TimeoutException.class, () -> toggle.get(150, TimeUnit.MILLISECONDS));
                    finishDelete.countDown();
                    assertEquals(HttpStatus.NO_CONTENT, deletion.get(10, TimeUnit.SECONDS).getStatusCode());
                    assertEquals(HttpStatus.NOT_FOUND, key.get(10, TimeUnit.SECONDS).getStatusCode());
                    assertEquals(HttpStatus.NOT_FOUND, toggle.get(10, TimeUnit.SECONDS).getStatusCode());
                    assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                            () -> controller.createKey(id, request)).getStatusCode());
                    assertNull(access.selectById(id));
                    assertTrue(keys.listByWorkflow(id).isEmpty());
                } finally {
                    finishDelete.countDown();
                }
            }

            // Runtime commits the delete, but Control never receives its 204 and rolls back.
            present.set(true);
            controller.updateEnabled(id, enable);
            var lost = controller.createKey(id, request).getBody();
            assertThrows(IllegalStateException.class, () -> remover.deleteWorkflow(id, () -> {
                present.set(false);
                throw new IllegalStateException("response lost");
            }));
            assertEquals(1, keys.listByWorkflow(id).size());
            var client = mock(WorkflowDeletionReceiptClient.class);
            when(client.workflowDeletionReceipts(anyMap()))
                    .thenReturn(ResponseEntity.ok(new WorkflowDeletionReceipts(List.of(id))));
            when(client.acknowledgeWorkflowDeletions(anyMap(), any(byte[].class))).thenAnswer(invocation -> {
                // An independent connection must already see the cleaned state by ACK time.
                assertNull(access.selectById(id));
                assertTrue(keys.listByWorkflow(id).isEmpty());
                return ResponseEntity.noContent().build();
            });
            var reconciler = new WorkflowDeletionReconciler(client, new InternalServiceAuthSigner("unit-test"),
                    remover, mock(ResourceAccessService.class), new ObjectMapper());
            reconciler.reconcile();
            assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class,
                    () -> issuer.authenticate(id, lost.secret())).getStatusCode());
            reconciler.reconcile();
            org.mockito.Mockito.verify(client, org.mockito.Mockito.times(2))
                    .acknowledgeWorkflowDeletions(anyMap(), any(byte[].class));

            // First-ever issuance is already inside authorization when deletion arrives.
            present.set(true);
            pauseLookup.set(true);
            var issue = pool.submit(() -> controller.createKey(id, request));
            await(issuing);
            var started = new CountDownLatch(1);
            var deletion = pool.submit(() -> {
                started.countDown();
                return remover.deleteWorkflow(id, () -> {
                    present.set(false);
                    return ResponseEntity.noContent().build();
                });
            });
            await(started);
            assertThrows(TimeoutException.class, () -> deletion.get(150, TimeUnit.MILLISECONDS));
            finishIssuance.countDown();
            var issued = issue.get(10, TimeUnit.SECONDS).getBody();
            assertNotNull(issued);
            assertEquals(HttpStatus.NO_CONTENT, deletion.get(10, TimeUnit.SECONDS).getStatusCode());
            assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class,
                    () -> issuer.authenticate(id, issued.secret())).getStatusCode());
            assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                    () -> controller.revokeKey(id, issued.key().keyId())).getStatusCode());
            assertNull(access.selectById(id));
            assertTrue(keys.listByWorkflow(id).isEmpty());
        } finally {
            finishIssuance.countDown();
            pool.shutdownNow();
            pool.awaitTermination(15, TimeUnit.SECONDS);
            remover.deleteWorkflow(id, () -> ResponseEntity.noContent().build());
        }
    }
}
