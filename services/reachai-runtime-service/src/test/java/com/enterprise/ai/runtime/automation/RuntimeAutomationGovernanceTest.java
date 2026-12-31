package com.enterprise.ai.runtime.automation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.enterprise.ai.runtime.automation.RuntimeAutomationViews.*;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.*;
import java.util.*;

public class RuntimeAutomationGovernanceTest {
    @Test
    void cancelIgnoresOnlyAnAbsentSchedulerTask() {
        var scheduler = mock(com.github.kagkarlsson.scheduler.Scheduler.class);
        var engine = new RuntimeDbSchedulerAutomationEngine(scheduler, null, null);
        org.mockito.Mockito.doThrow(new com.github.kagkarlsson.scheduler.exceptions.TaskInstanceNotFoundException("cron", "missing"))
                .when(scheduler).cancel(org.mockito.ArgumentMatchers.any(com.github.kagkarlsson.scheduler.task.TaskInstanceId.class));
        engine.cancel("missing");
        org.mockito.Mockito.doThrow(new IllegalStateException("scheduler offline"))
                .when(scheduler).cancel(org.mockito.ArgumentMatchers.any(com.github.kagkarlsson.scheduler.task.TaskInstanceId.class));
        assertThrows(IllegalStateException.class, () -> engine.cancel("retry"));
    }

    static UpsertCommand cmd(String type, boolean activate, Long rev, String cron) {
        return new UpsertCommand(
                "模拟日报",
                null,
                "default",
                1L,
                "demo",
                rev,
                activate,
                new TargetCommand("WORKFLOW", "wf-01", 10L),
                new ScheduleCommand(type, cron, null, "Asia/Shanghai", null, null, null),
                new ExecutionPolicyCommand(null, null, null, null, null, null, true),
                Map.of("channel", "shop"),
                "WEBHOOK".equals(type)
                        ? new WebhookConfigCommand(
                                "BEARER", Map.of("orderId", "body.order.id"), false)
                        : null, false, null);
    }

    public static LocalDateTime utcNow(int precision) {
        return LocalDateTime.now(Clock.systemUTC());
    }

    @Test
    void pagesPastFiveHundredWithinTheSelectedProjectAndTenant() throws Exception {
        try (var db =
                new RuntimeQueryTestDatabase(
                        List.of(
                                "runtime_automation",
                                "runtime_automation_version",
                                "runtime_automation_engine_command",
                                "runtime_automation_occurrence"),
                        RuntimeAutomationMapper.class)) {
            var jdbc = db.jdbc();
            jdbc.execute(
                    "CREATE ALIAS IF NOT EXISTS UTC_TIMESTAMP FOR \""
                            + RuntimeAutomationGovernanceTest.class.getName()
                            + ".utcNow\"");
            var rows = new ArrayList<Object[]>();
            for (int n = 1; n <= 503; n++) {
                rows.add(new Object[] {"plan-" + n, n == 503 ? "other" : "default", n == 502 ? "other" : "demo"});
            }
            jdbc.batchUpdate("""
                    INSERT INTO runtime_automation
                      (automation_key, tenant_id, project_code, name, status, created_by, updated_by, updated_at)
                    VALUES (?, ?, ?, '日报', 'DRAFT', 'u', 'u', '2026-12-18 00:00:00')
                    """, rows);
            var filter =
                    new RuntimeAutomationMapper.Filter(
                            "default", "demo", null, "日报", null, null, null, false);
            var mapper = db.mapper(RuntimeAutomationMapper.class);
            assertEquals(501, mapper.countPage(filter));
            assertEquals("plan-501", mapper.page(filter, 20, 0).get(0).getAutomationKey());
            var last = mapper.page(filter, 20, 500);
            assertEquals(1, last.size());
            assertEquals("plan-1", last.get(0).getAutomationKey());
        }
    }

    @Test
    void draftPublicationWebhookRetryAndRotationStayIsolated() throws Exception {
        var tenant = new RuntimeAutomationService.Actor("default", "platform-user:7");
        var editor = new RuntimeAutomationService.Actor("default", "platform-user:16");
        try (var db =
                new RuntimeQueryTestDatabase(
                        List.of(
                                "runtime_automation",
                                "runtime_automation_version",
                                "runtime_automation_engine_command",
                                "runtime_automation_occurrence",
                                "runtime_automation_attempt",
                                "runtime_automation_event",
                                "runtime_scheduler_task"),
                        RuntimeAutomationMapper.class,
                        RuntimeAutomationVersionMapper.class,
                        RuntimeAutomationEngineCommandMapper.class,
                        RuntimeAutomationOccurrenceMapper.class,
                        RuntimeAutomationAttemptMapper.class,
                        RuntimeAutomationEventMapper.class)) {
            var jdbc = db.jdbc();
            jdbc.execute(
                    "CREATE ALIAS IF NOT EXISTS UTC_TIMESTAMP FOR \""
                            + RuntimeAutomationGovernanceTest.class.getName()
                            + ".utcNow\"");
            var am = db.mapper(RuntimeAutomationMapper.class);
            var vm = db.mapper(RuntimeAutomationVersionMapper.class);
            var om = db.mapper(RuntimeAutomationOccurrenceMapper.class);
            var cm = db.mapper(RuntimeAutomationEngineCommandMapper.class);
            var ev = db.mapper(RuntimeAutomationEventMapper.class);
            var tm = db.mapper(RuntimeAutomationAttemptMapper.class);
            var validator = mock(RuntimeAutomationTargetValidator.class);
            when(validator.validate(any(), any(), any()))
                    .thenReturn(
                            new RuntimeAutomationTargetValidator.TargetSnapshot(
                                    "WORKFLOW",
                                    "wf-01",
                                    10L,
                                    1L,
                                    "demo",
                                    Map.of("name", "报表流程"),
                                    "fp"));
            var json =
                    new RuntimeAutomationJsonSupport(new ObjectMapper().findAndRegisterModules());
            var clock = new RuntimeAutomationScheduleCalculator();
            var port = mock(ObjectProvider.class);
            var service =
                    new RuntimeAutomationService(
                            am, vm, om, tm, ev, cm, clock, validator, json, port);
            assertThrows(RuntimeAutomationException.class, () -> service.create(cmd("CRON", false, null, "0 0 9 * * *"),
                    new RuntimeAutomationService.Actor(null, "platform-user:7")));
            var noMode = new UpsertCommand("no mode", null, "default", 1L, "demo", null, false,
                    new TargetCommand("WORKFLOW", "wf-01", 10L),
                    new ScheduleCommand("CRON", "0 0 9 * * *", null, "Asia/Shanghai", null, null, null),
                    null, Map.of(), null, false, null);
            assertThrows(RuntimeAutomationException.class, () -> service.create(noMode, tenant));
            assertThrows(
                    RuntimeAutomationException.class,
                    () -> service.create(cmd("CRON", true, null, "0 0 9 * * *"), tenant));
            var draft = service.create(cmd("CRON", false, null, "0 0 9 * * *"), tenant);
            assertEquals("DRAFT", draft.automation().status());
            when(port.getIfAvailable()).thenReturn(mock(RuntimeAutomationEnginePort.class));
            ReflectionTestUtils.setField(service, "enabled", true);
            assertThrows(
                    RuntimeAutomationException.class,
                    () -> service.create(cmd("CRON", true, null, "0 0 9 31 2 *"), tenant));
            var initialControl = mock(RuntimeControlCatalogClient.class);
            when(initialControl.resolveAutomationRunAs(any())).thenReturn(
                    new RuntimeControlCatalogClient.AutomationRunAsResolution("RESOLVED", "default", "staff", List.of()));
            ReflectionTestUtils.setField(service, "runAs", new RuntimeAutomationRunAs(initialControl));
            var original = service.create(cmd("CRON", true, null, "0 0 9 * * MON-FRI"), tenant);
            var id = original.automation().automationKey();
            var runCommand = new RunCommand(1L, "request-123");
            var manual = service.runNow(id, runCommand, tenant);
            assertEquals(manual.id(), service.runNow(id, runCommand, tenant).id());
            var saved = service.update(id, cmd("CRON", false, 1L, "0 0 11 * * MON-FRI"), editor);
            assertEquals("ACTIVE", saved.automation().status());
            assertEquals(original.automation().nextFireAt(), saved.automation().nextFireAt());
            assertEquals(original.currentVersion().id(), saved.currentVersion().id());
            assertEquals("PENDING", om.selectById(manual.id()).getStatus());
            assertEquals("0 0 11 * * MON-FRI", saved.draftVersion().cronExpression());
            assertThrows(
                    RuntimeAutomationException.class,
                    () -> service.runNow(id, new RunCommand(1L, "expired-001"), tenant));
            assertEquals(
                    2, service.page("demo", null, null, null, null, false, 1, 1, tenant).total());
            var changes = cmd("CRON", true, 2L, "0 0 11 * * MON-FRI");
            var replace =
                    new UpsertCommand(
                            changes.name(),
                            null,
                            "default",
                            1L,
                            "demo",
                            2L,
                            true,
                            changes.target(),
                            changes.schedule(),
                            changes.executionPolicy(),
                            changes.input(),
                            null,
                            false,
                            saved.draftVersion().id());
            assertThrows(
                    RuntimeAutomationException.class, () -> service.update(id, replace, editor));
            var published = service.update(id, replace, tenant);
            assertNull(published.draftVersion());
            assertEquals("0 0 11 * * MON-FRI", published.currentVersion().cronExpression());
            var takeover =
                    new UpsertCommand(
                            changes.name(),
                            null,
                            "default",
                            1L,
                            "demo",
                            3L,
                            true,
                            changes.target(),
                            changes.schedule(),
                            changes.executionPolicy(),
                            changes.input(),
                            null,
                            true,
                            null);
            var transferred = service.update(id, takeover, editor);
            assertEquals(editor.userId(), transferred.automation().authorizedBy());
            jdbc.update(
                    "update runtime_automation_occurrence set status='FAILED',replay_safe=1 where"
                            + " id=?",
                    manual.id());
            assertThrows(
                    RuntimeAutomationException.class, () -> service.retry(id, manual.id(), tenant));
            jdbc.update(
                    "update runtime_automation_occurrence set status='CANCELLED',replay_safe=0"
                            + " where id=?",
                    manual.id());
            var cron = service.create(cmd("CRON", true, null, "0 0 9 * * MON-FRI"), tenant);
            var config = new RuntimeAutomationDbSchedulerConfiguration();
            var materializer = new RuntimeAutomationMaterializer(am, vm, om, ev, clock);
            var cronTask = config.runtimeAutomationCronTask(materializer);
            var onceTask = config.runtimeAutomationOneTimeTask(materializer);
            var scheduler =
                    config.runtimeAutomationDbScheduler(
                            jdbc.getDataSource(), cronTask, onceTask, 1, 1000);
            var engine = config.runtimeAutomationEnginePort(scheduler, cronTask, onceTask);
            var worker = new RuntimeAutomationEngineCommandWorker(cm, am, vm, engine);
            worker.processCommands();
            var key = cron.automation().automationKey();
            assertEquals(
                    1,
                    jdbc.queryForList(
                                    "select task_name from runtime_scheduler_task where"
                                            + " task_instance=?",
                                    key)
                            .size());
            var hook = service.update(key, cmd("WEBHOOK", true, 1L, null), tenant);
            worker.processCommands();
            assertTrue(
                    jdbc.queryForList(
                                    "select task_name from runtime_scheduler_task where"
                                            + " task_instance=?",
                                    key)
                            .isEmpty());
            var oc =
                    service.triggerWebhook(
                            key,
                            new WebhookTriggerRequest(
                                    "{\"order\":{\"id\":\"ORD-88\"}}",
                                    Map.of("Authorization", "Bearer " + hook.issuedWebhookSecret()),
                                    "evt01"));
            var first = om.selectById(oc.id());
            jdbc.update(
                    "update runtime_automation_occurrence set status='FAILED' where id=?", oc.id());
            assertThrows(
                    RuntimeAutomationException.class, () -> service.retry(key, oc.id(), tenant));
            jdbc.update(
                    "update runtime_automation_occurrence set replay_safe=1 where id=?", oc.id());
            assertTrue(
                    service.historyPage(key, "FAILED", 1, 10, tenant)
                            .items()
                            .get(0)
                            .retryAllowed());
            var retry = service.retry(key, oc.id(), tenant);
            var second = om.selectById(retry.id());
            assertEquals(first.getInputSnapshotJson(), second.getInputSnapshotJson());
            assertEquals(first.getScheduledAt(), second.getScheduledAt());
            assertThrows(
                    RuntimeAutomationException.class, () -> service.retry(key, oc.id(), tenant));
            jdbc.update(
                    "update runtime_automation_occurrence set status='REVIEW' where id=?",
                    second.getId());
            assertEquals(
                    1, service.page("demo", null, null, null, null, true, 1, 10, tenant).total());
            assertEquals("REVIEWED", service.review(key, second.getId(), "已核对回执", editor).status());
            assertThrows(
                    RuntimeAutomationException.class,
                    () -> service.review(key, second.getId(), "再次确认", tenant));
            assertEquals(
                    0, service.page("demo", null, null, null, null, true, 1, 10, tenant).total());
            var rotated = service.rotateWebhookSecret(key, hook.automation().revision(), editor);
            var cc = mock(RuntimeControlCatalogClient.class);
            var actorId = new java.util.concurrent.atomic.AtomicReference<String>();
            when(cc.resolveAutomationRunAs(any()))
                    .thenAnswer(
                            inv -> {
                                RuntimeControlCatalogClient.AutomationRunAsRequest r =
                                        inv.getArgument(0);
                                actorId.set(r.actorId());
                                return new RuntimeControlCatalogClient.AutomationRunAsResolution(
                                        "RESOLVED", "default", "user-" + r.actorId(), List.of());
                            });
            var resolve = new RuntimeAutomationRunAs(cc);
            var parent = am.selectById(first.getAutomationId());
            resolve.decide(parent, vm.selectById(hook.currentVersion().id()));
            String before = actorId.get();
            resolve.decide(parent, vm.selectById(rotated.currentVersion().id()));
            assertEquals(before, actorId.get());
            assertEquals(editor.userId(), rotated.currentVersion().createdBy());
            service.archive(key, rotated.automation().revision(), tenant);
            assertThrows(
                    RuntimeAutomationException.class, () -> service.retry(key, oc.id(), tenant));

            when(validator.validate(any(), any(), any()))
                    .thenReturn(new RuntimeAutomationTargetValidator.TargetSnapshot(
                            "WORKFLOW", "wf-01", 10L, 1L, "demo", Map.of("fileOutput", true), "fp"));
            ReflectionTestUtils.setField(service, "runAs", resolve);
            var report = service.create(cmd("CRON", true, null, "0 0 9 * * *"), tenant);
            assertTrue(report.currentVersion().requireEmployee());
            String plan = report.automation().automationKey();
            var paused = service.pause(plan, report.automation().revision(), editor);
            var revision = paused.automation().revision();
            doReturn(null).when(cc).resolveAutomationRunAs(any());
            assertEquals("AUTOMATION_EMPLOYEE_REQUIRED", assertThrows(RuntimeAutomationException.class,
                    () -> service.resume(plan, revision, editor)).code());
            assertEquals("PAUSED", service.get(plan, editor).automation().status());
            doReturn(new RuntimeControlCatalogClient.AutomationRunAsResolution("RESOLVED", "default", "changed", List.of()))
                    .when(cc).resolveAutomationRunAs(any());
            assertThrows(RuntimeAutomationException.class, () -> service.resume(plan, revision, editor));
            var mapping = new RuntimeControlCatalogClient.AutomationRunAsResolution(
                    "RESOLVED", "default", "user-" + tenant.userId(), List.of());
            when(cc.resolveAutomationRunAs(any())).thenAnswer(inv -> {
                RuntimeControlCatalogClient.AutomationRunAsRequest request = inv.getArgument(0);
                assertEquals(tenant.userId(), request.actorId());
                return mapping;
            });
            assertEquals("ACTIVE", service.resume(plan, revision, editor).automation().status());
            var activeRevision = service.get(plan, editor).automation().revision();
            var onDemand = service.runNow(plan, new RunCommand(activeRevision, "first-demand"), editor);
            jdbc.update("update runtime_automation_occurrence set status='FAILED',replay_safe=1 where id=?",
                    onDemand.id());
            doReturn(null).when(cc).resolveAutomationRunAs(any());
            assertEquals("AUTOMATION_EMPLOYEE_REQUIRED", assertThrows(RuntimeAutomationException.class,
                    () -> service.runNow(plan, new RunCommand(activeRevision, "second-demand"), editor)).code());
            assertEquals("AUTOMATION_EMPLOYEE_REQUIRED", assertThrows(RuntimeAutomationException.class,
                    () -> service.retry(plan, onDemand.id(), editor)).code());
        }
    }
}
