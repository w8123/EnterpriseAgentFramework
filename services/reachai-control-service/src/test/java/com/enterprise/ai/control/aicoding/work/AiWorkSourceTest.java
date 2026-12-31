package com.enterprise.ai.control.aicoding.work;

import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingCheckpointEntity;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiWorkSourceTest {
    private final AiWorkSourceMapper mapper = mock(AiWorkSourceMapper.class);
    private final LocalDateTime now = LocalDateTime.of(2026, 12, 27, 10, 0);

    private PlatformAuthenticatedSession actor(boolean write) {
        var read = new PlatformPermissionGrant(PlatformPermissions.PLATFORM_READ, "PROJECT", "mine");
        var edit = new PlatformPermissionGrant(PlatformPermissions.PLATFORM_WRITE, "PROJECT", "mine");
        return new PlatformAuthenticatedSession(new PlatformPrincipal(4L, "alice", "Alice"), "session",
                now.plusHours(1), List.of(), List.of(), write ? List.of(read, edit) : List.of(read));
    }

    @Test void trustedBatchKeepsOwnerUntilExplicitTakeoverAndIgnoresClientHints() {
        var attribution = new AiWorkAttribution(mapper);
        var row = new ProjectOnboardingCheckpointEntity();
        row.setProjectId(7L);
        row.setProjectCode("mine");
        row.setStage("RETROFITTING");
        row.setRevision(9);
        var root = new ObjectMapper().createObjectNode().put("personalBatchOwner", 56).put("incrementalRound", 2);
        attribution.start(row, root, 4, now);
        var ref = root.path("personalBatchId").asText();
        assertTrue(ref.startsWith("batch_"));
        assertEquals(4, root.path("personalBatchOwner").asLong());
        verify(mapper).create("onboarding", ref, 7, "mine", 4, null, "RETROFITTING", 10, 2, now);
        row.setConnectionId(55L);
        row.setRevision(11);
        var modules = root.putArray("modules");
        modules.addObject().put("status", "DONE").put("selected", true);
        modules.addObject().put("status", "QUEUED").put("selected", true);
        attribution.progress(row, root, now);
        verify(mapper).phase(ref, 7, "HALFWAY", 11, now, 1, 2);
        assertEquals(4, root.path("personalBatchOwner").asLong());
        assertThrows(ResponseStatusException.class, () -> attribution.adopt(row, root, 6, now));
        assertEquals(4, root.path("personalBatchOwner").asLong());
        when(mapper.takeOver(ref, 7, 6, now)).thenReturn(1);
        attribution.adopt(row, root, 6, now);
        assertEquals(6, root.path("personalBatchOwner").asLong());
        assertEquals(ref, root.path("personalBatchId").asText());
    }

    @Test void checkpointStepsAreScopedMilestonesAndOpenIsNotTheSameAsReady() {
        when(mapper.batches(4)).thenReturn(List.of(
                new AiWorkSourceMapper.Batch("old", "mine", "OPENED", 7, 0, now, now, 1, 2),
                new AiWorkSourceMapper.Batch("new", "mine", "READY_TO_OPEN", 22, 1, now, now, 1, 2),
                new AiWorkSourceMapper.Batch("other", "forbidden", "READY_TO_OPEN", 4, 0, now, now, 1, 2)));
        var source = new OnboardingWorkSource(mapper);
        var visible = source.load(actor(true));
        assertEquals(2, visible.size());
        assertEquals("done", visible.get(0).state());
        assertTrue(visible.get(0).report());
        assertEquals("todo", visible.get(1).state());
        assertFalse(visible.get(1).report());
        assertEquals("follow", source.load(actor(false)).get(1).state());
        var a = new AiWorkSourceMapper.Batch("new", "mine", "HALFWAY", 8, 1, now, now, 1, 2);
        var b = new AiWorkSourceMapper.Batch("new", "mine", "HALFWAY", 8, 1, now, now.plusMinutes(1), 1, 2);
        assertEquals(OnboardingWorkSource.project(actor(true), a, now.plusMinutes(2)),
                OnboardingWorkSource.project(actor(true), b, now.plusMinutes(2)));
        var progress = OnboardingWorkSource.project(actor(true), a, now).progress();
        assertEquals(1, progress.completed());
        assertEquals(2, progress.total());
        assertEquals("连接中断", OnboardingWorkSource.project(actor(true), a, now.plusMinutes(6)).status());
    }

    @Test void systemProgressQuestionsAndAcceptanceRemainIndependentOfResourceBatches() {
        when(mapper.tasks(4)).thenReturn(List.of(
                new AiWorkSourceMapper.Task("t1", "mine", "PROJECT_ONBOARDING", "RUNNING", null, null, null, now),
                new AiWorkSourceMapper.Task("t2", "mine", "PROJECT_ONBOARDING", "WAITING_USER", null, null, "secret-question", now),
                new AiWorkSourceMapper.Task("t3", "mine", "PAGE_MAP_SCAN", "WAITING_USER", "WAITING_APPROVAL", "raw-interaction", null, now),
                new AiWorkSourceMapper.Task("t4", "mine", "PAGE_MAP_SCAN", "RESULT_SUBMITTED", "SUCCEEDED", null, null, now),
                new AiWorkSourceMapper.Task("t5", "mine", "PAGE_MAP_SCAN", "ACCEPTANCE_READY", null, null, null, now),
                new AiWorkSourceMapper.Task("t6", "other", "PAGE_MAP_SCAN", "ACCEPTANCE_READY", null, null, null, now)));
        var source = new CodingWorkSource(mapper);
        var visible = source.load(actor(true));
        assertEquals(List.of("执行中", "待回答", "待授权", "结果已提交", "待验收"), visible.stream().map(x -> x.status()).toList());
        assertFalse(visible.toString().contains("secret-question"));
        assertFalse(visible.toString().contains("raw-interaction"));
        assertEquals("follow", visible.get(3).state());
        assertTrue(visible.get(3).report());
        assertEquals(3, visible.stream().filter(x -> "todo".equals(x.state())).count());
        assertTrue(source.load(actor(false)).stream().noneMatch(x -> "todo".equals(x.state())));
    }

    @Test void onlyVerifiedManagedStarterCanReceiveTheAuthorizationRequest() {
        var attribution = new AiWorkAttribution(mapper);
        assertThrows(ResponseStatusException.class, () -> attribution.managed("task", 7, "4", "9", now));
        verifyNoInteractions(mapper);
        attribution.managed("task", 7, "9", "9", now);
        verify(mapper).managedOwner("task", 7, 9, now);
    }

    @Test void implementationReportDoesNotClaimEmployeePublication() {
        when(mapper.retrofits(4)).thenReturn(List.of(new AiWorkSourceMapper.Retrofit("record", "mine", "IMPLEMENTED", 4, now),
                new AiWorkSourceMapper.Retrofit("other", "different", "IMPLEMENTED", 3, now)));
        var rows = new RetrofitWorkSource(mapper).load(actor(false));
        assertEquals(1, rows.size());
        assertEquals("已汇报", rows.get(0).status());
        assertEquals("4", rows.get(0).revision());
        assertTrue(rows.get(0).report());
    }
}
