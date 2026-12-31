package com.enterprise.ai.runtime.automation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.enterprise.ai.runtime.agent.RuntimeAgentPublishedConfigQuery;
import com.enterprise.ai.runtime.automation.RuntimeAutomationViews.*;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.runops.*;
import com.enterprise.ai.runtime.sandbox.OfficeWorkspaceStore;
import com.enterprise.ai.runtime.supervisor.RuntimeAgentExecutionService;
import com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase;
import com.enterprise.ai.runtime.trace.*;
import com.enterprise.ai.runtime.workflow.*;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;

public class RuntimeAutomationDeliveryTest {
    public static LocalDateTime utcNow(int precision) {
        return LocalDateTime.now(Clock.systemUTC());
    }

    @org.junit.jupiter.api.Test
    void lostReceiptAfterPublishingDoesNotDeliverTwice(@org.junit.jupiter.api.io.TempDir Path dir)
            throws Exception {
        var tenant = new RuntimeAutomationService.Actor("default", "platform-user:7");
        try (var db =
                new RuntimeQueryTestDatabase(
                        List.of(
                                "runtime_automation",
                                "runtime_automation_version",
                                "runtime_automation_engine_command",
                                "runtime_automation_occurrence",
                                "runtime_automation_attempt",
                                "runtime_automation_event",
                                "runtime_automation_execution_slot"),
                        RuntimeAutomationMapper.class,
                        RuntimeAutomationVersionMapper.class,
                        RuntimeAutomationEngineCommandMapper.class,
                        RuntimeAutomationOccurrenceMapper.class,
                        RuntimeAutomationAttemptMapper.class,
                        RuntimeAutomationEventMapper.class,
                        RuntimeAutomationExecutionSlotMapper.class)) {
            var jdbc = db.jdbc();
            jdbc.execute(
                    "CREATE ALIAS IF NOT EXISTS UTC_TIMESTAMP FOR \""
                            + RuntimeAutomationDeliveryTest.class.getName()
                            + ".utcNow\"");
            var am = db.mapper(RuntimeAutomationMapper.class);
            var vm = db.mapper(RuntimeAutomationVersionMapper.class);
            var om = db.mapper(RuntimeAutomationOccurrenceMapper.class);
            var sm = db.mapper(RuntimeAutomationExecutionSlotMapper.class);
            var cm = db.mapper(RuntimeAutomationEngineCommandMapper.class);
            var ev = db.mapper(RuntimeAutomationEventMapper.class);
            var tm = db.mapper(RuntimeAutomationAttemptMapper.class);
            var graph =
                    """
{"schemaVersion":2,"entryNodeId":"export","exitNodeIds":["answer"],
 "nodes":[{"id":"export","type":"FILE_OUTPUT","config":{"fileName":"review.txt","sourceExpression":"params.summary","outputAlias":"report"}},
          {"id":"answer","type":"ANSWER","config":{"template":"{{report.name}}"}}],
 "edges":[{"from":"export","to":"answer","condition":"always"}]}
""";
            var flow =
                    RuntimeWorkflowExecutionView.builder()
                            .id("wf-01")
                            .projectCode("demo")
                            .projectId(1L)
                            .name("Fixture")
                            .status("ACTIVE")
                            .executionEngine("GRAPH_SPEC")
                            .build();
            var version =
                    RuntimeWorkflowPublishedVersionView.builder()
                            .publishedAt(java.time.LocalDateTime.of(2026, 9, 6, 8, 0))
                            .id(10L)
                            .workflowId("wf-01")
                            .status("ACTIVE")
                            .graphSpecSnapshotJson(graph)
                            .version("1.0")
                            .snapshotJson(
                                    "{\"id\":\"wf-01\",\"projectId\":1,\"projectCode\":\"demo\",\"defaultModelInstanceId\":null}")
                            .build();
            var targetReader = mock(RuntimeWorkflowExecutionQuery.class);
            when(targetReader.resolveOne("wf-01", 10L))
                    .thenReturn(new RuntimeWorkflowExecutionQuery.Target(flow, version));
            var mapper = new ObjectMapper().findAndRegisterModules();
            var json = new RuntimeAutomationJsonSupport(mapper);
            var agents = mock(RuntimeAgentPublishedConfigQuery.class);
            var validator = new RuntimeAutomationTargetValidator(agents, targetReader, json);
            var engineProvider = mock(ObjectProvider.class);
            var service =
                    new RuntimeAutomationService(
                            am,
                            vm,
                            om,
                            tm,
                            ev,
                            cm,
                            new RuntimeAutomationScheduleCalculator(),
                            validator,
                            json,
                            engineProvider);
            when(engineProvider.getIfAvailable())
                    .thenReturn(mock(RuntimeAutomationEnginePort.class));
            org.springframework.test.util.ReflectionTestUtils.setField(service, "enabled", true);
            var request =
                    new UpsertCommand(
                            "交付模拟",
                            null,
                            "default",
                            1L,
                            "demo",
                            null,
                            true,
                            new TargetCommand("WORKFLOW", "wf-01", 10L),
                            new ScheduleCommand(
                                    "CRON",
                                    "0 0 9 * * MON-FRI",
                                    null,
                                    "Asia/Shanghai",
                                    null,
                                    null,
                                    null),
                            new ExecutionPolicyCommand("QUEUE", 1, 60, 3, 1, 5, true),
                            Map.of("summary", "synthetic sales summary"), null, false, null);
            assertThrows(RuntimeAutomationException.class, () -> service.create(request, tenant));
            var cc = mock(RuntimeControlCatalogClient.class);
            when(cc.resolveAutomationRunAs(any()))
                    .thenReturn(
                            new RuntimeControlCatalogClient.AutomationRunAsResolution(
                                    "RESOLVED", "default", "staff07", List.of()));
            org.springframework.test.util.ReflectionTestUtils.setField(
                    service, "runAs", new RuntimeAutomationRunAs(cc));
            assertEquals(
                    "RESOLVED",
                    service.preview("demo", 1L, request.target(), request.schedule(), true, tenant)
                            .identityStatus());
            var original = service.create(request, tenant);
            var id = original.automation().automationKey();
            var manual = service.runNow(id, new RunCommand(original.automation().revision(), "lost-test"), tenant);
            var store =
                    spy(
                            new OfficeWorkspaceStore(
                                    mapper, Files.createTempDirectory(dir, "report-").toString(), "local", java.util.Optional.empty()));
            var count = new AtomicInteger();
            var scope = new AtomicReference<OfficeWorkspaceStore.Scope>();
            doAnswer(
                            call -> {
                                scope.set(call.getArgument(0));
                                var result = call.callRealMethod();
                                if (count.incrementAndGet() == 1)
                                    throw new IllegalStateException(
                                            "injected lost acknowledgement after publish");
                                return result;
                            })
                    .when(store)
                    .publish(any(), anyList(), anyString(), anyString(), anyList());
            var engine =
                    new RuntimeGraphSpecExecutor(
                            mapper,
                            mock(
                                    com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient
                                            .class),
                            mock(
                                    com.enterprise.ai.runtime.client.capability
                                            .RuntimeCapabilityCatalogClient.class),
                            cc, null, null, null);
            engine.setOfficeWorkspaceStore(store);
            var roots = mock(RuntimeTraceRootService.class);
            when(roots.start(any()))
                    .thenAnswer(
                            call -> {
                                RuntimeTraceRootService.Start start = call.getArgument(0);
                                return new RuntimeTraceRootService.Handle(
                                        1L, start.traceId(), start.spanId(), start.startedAt());
                            });
            when(roots.finish(any(), any())).thenReturn(true);
            var lifecycle = mock(RuntimeRunLifecycleService.class);
            var scheduler =
                    new RuntimeAutomationWorkerConfiguration().runtimeAutomationTimeoutScheduler();
            try {
                var target =
                        new RuntimeAutomationTargetExecutor(
                                agents,
                                mock(RuntimeAgentExecutionService.class),
                                targetReader,
                                engine,
                                lifecycle,
                                roots,
                                mock(RuntimeTraceEvidenceWriter.class),
                                mock(RuntimeAutomationInteractionTerminationService.class),
                                json,
                                scheduler,
                                new RuntimeAutomationRunAs(cc));
                var reports = new RuntimeAutomationReportDelivery(om, am, vm, validator, new RuntimeAutomationRunAs(cc), json, store);
                org.springframework.test.util.ReflectionTestUtils.setField(target, "reports", reports);
                org.springframework.test.util.ReflectionTestUtils.setField(target, "occurrences", om);
                org.springframework.test.util.ReflectionTestUtils.setField(service, "reports", reports);
                var persistence =
                        new RuntimeAutomationExecutionPersistenceService(
                                om,
                                tm,
                                ev,
                                json,
                                sm,
                                lifecycle,
                                mock(RuntimeTraceSpanTerminationService.class),
                                am);
                var exec = mock(ThreadPoolTaskExecutor.class);
                doAnswer(
                                call -> {
                                    ((Runnable) call.getArgument(0)).run();
                                    return null;
                                })
                        .when(exec)
                        .execute(any(Runnable.class));
                var worker =
                        new RuntimeAutomationWorker(
                                om, sm, am, vm, target, persistence, json, exec);
                worker.poll();
                assertEquals("REVIEW", om.selectById(manual.id()).getStatus());
                jdbc.update(
                        "UPDATE runtime_automation_occurrence SET available_at=UTC_TIMESTAMP(6)");
                worker.poll();
                var receipt = service.historyPage(id, "REVIEW", 1, 10, tenant).items().get(0).deliveries().get(0);
                assertEquals("UNKNOWN", receipt.status());
                var work = service.personalWork(tenant);
                var targetWork = work.stream().filter(item -> item.occurrenceId().equals(manual.id().toString()))
                        .findFirst().orElseThrow();
                assertEquals(List.of("UNKNOWN"), targetWork.receipts());
                assertEquals("REVIEW", targetWork.status());
                assertTrue(service.personalWork(new RuntimeAutomationService.Actor("default", "platform-user:8")).isEmpty());
                assertTrue(service.personalWork(new RuntimeAutomationService.Actor("other", "platform-user:7")).isEmpty());
                assertEquals(1L, service.historyPage(id, null, 1, 10, tenant, manual.id()).total());
                assertEquals(0L, service.historyPage(id, null, 1, 10, tenant, -1L).total());
                assertFalse(receipt.retryAllowed());
                assertThrows(RuntimeAutomationException.class, () -> service.retryDelivery(id, manual.id(), receipt.id(), tenant));
                assertEquals(1, count.get());
                assertEquals(1, store.list(scope.get()).size());
                var quota = service.runNow(id, new RunCommand(original.automation().revision(), "quota-test"), tenant);
                doThrow(new OfficeWorkspaceStore.QuotaRejected("full")).doCallRealMethod().when(store)
                        .publish(any(), anyList(), anyString(), anyString(), anyList());
                worker.poll();
                var rejected = service.historyPage(id, "REVIEW", 1, 10, tenant).items().get(0);
                assertEquals(quota.id(), rejected.id());
                var failed = rejected.deliveries().get(0);
                assertTrue(failed.retryAllowed());
                assertEquals("EMPLOYEE_REPORT_BOX", failed.channel());
                assertEquals(tenant.userId(), failed.recipient());
                doReturn(new RuntimeControlCatalogClient.AutomationRunAsResolution(
                        "RESOLVED", "default", "other", List.of())).when(cc).resolveAutomationRunAs(any());
                assertThrows(RuntimeAutomationException.class, () -> service.retryDelivery(id, quota.id(), failed.id(), tenant));
                assertEquals(1, store.list(scope.get()).size());
                doReturn(new RuntimeControlCatalogClient.AutomationRunAsResolution(
                        "RESOLVED", "default", "staff07", List.of())).when(cc).resolveAutomationRunAs(any());
                var delivered = service.retryDelivery(id, quota.id(), failed.id(), tenant);
                assertEquals(1, delivered.attemptCount());
                assertEquals("DELIVERED", delivered.deliveries().get(0).status());
                assertEquals(2, delivered.deliveries().get(0).attempts());
                assertThrows(RuntimeAutomationException.class, () -> service.retryDelivery(id, quota.id(), failed.id(), tenant));
                assertEquals(2, store.list(scope.get()).size());
                assertThrows(
                        RuntimeAutomationException.class,
                        () -> service.retry(id, manual.id(), tenant));
            } finally {
                scheduler.shutdownNow();
            }
        }
    }
}
