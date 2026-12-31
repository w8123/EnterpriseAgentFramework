package com.enterprise.ai.control.work;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.work.PersonalReportPreferences.Settings;
import com.enterprise.ai.control.work.PersonalWorkBriefModelService.Suggestion;
import com.enterprise.ai.control.work.PersonalWorkBriefing.Generate;
import com.enterprise.ai.control.work.PersonalWorkBriefing.Range;
import com.enterprise.ai.control.work.PersonalWorkService.Item;
import com.enterprise.ai.control.work.PersonalWorkService.Snapshot;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import static com.enterprise.ai.control.work.PersonalWorkBriefing.digest;
import static com.enterprise.ai.control.work.PersonalWorkBriefing.signals;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PersonalWorkBriefingTest {
    private static final ZonedDateTime NOW = ZonedDateTime.of(2026, 3, 9, 12, 0, 0, 0, ZoneId.of("America/New_York"));
    private static final Range YESTERDAY = Range.of("yesterday", NOW);
    private static final Settings ALL = new Settings("milestones", true, false, List.of(), 0);
    private static final Generate REQUEST = new Generate("today", true, "model-1");
    private static final Suggestion GENERATED = new Suggestion(true, "先处理待办", List.of("todo"), null);
    private final PlatformAuthenticatedSession actor = new PlatformAuthenticatedSession(
            new PlatformPrincipal(41L, "user", "测试员工"), "session", LocalDateTime.MAX, List.of(), List.of(), List.of());
    private final PersonalWorkService work = mock(PersonalWorkService.class);
    private final PersonalReportPreferences preferences = mock(PersonalReportPreferences.class);
    private final PersonalWorkBriefModelService models = mock(PersonalWorkBriefModelService.class);
    private final PersonalWorkBriefing service = new PersonalWorkBriefing(work, preferences, models);

    private static Snapshot snapshot(Item... items) {
        return new Snapshot(List.of(items), List.of());
    }

    private static Item report(String id, String project, String state, long at, boolean read, boolean exception) {
        return new Item(id, new PersonalWorkItem("task", id, project, "工作 " + id, "个人内容 " + id,
                state, exception ? "需要关注" : "有进展", true, "v1", at, null, null).withException(exception), read);
    }

    private static Item todo(String id, String project) {
        return new Item(id, new PersonalWorkItem("task", id, project, "待办 " + id, "", "todo", "待确认",
                false, "v1", 1, null, null), true);
    }

    @Test
    void rangesFollowLocalMidnightAcrossDstAndMondayAndIncludeOnlyElapsedTime() {
        assertEquals("2026-03-08", YESTERDAY.from());
        assertEquals(YESTERDAY.from(), YESTERDAY.through());
        assertEquals(Duration.ofHours(23).toMillis(), YESTERDAY.until() - YESTERDAY.since());
        Range fall = Range.of("yesterday", NOW.withMonth(11).withDayOfMonth(2));
        assertEquals(Duration.ofHours(25).toMillis(), fall.until() - fall.since());
        Range today = Range.of("today", NOW);
        assertEquals("America/New_York", today.zone());
        assertEquals(YESTERDAY.until(), today.since());
        assertEquals(today.since(), Range.of("week", NOW).since());
        assertEquals(today.since(), Range.of("week", NOW.plusDays(6)).since());
        assertEquals("2026-03-15", Range.of("week", NOW.plusDays(6)).through());
        assertTrue(today.includes(report("now", "a", "done", NOW.toInstant().toEpochMilli(), false, false)));
        assertFalse(today.includes(report("future", "a", "done", NOW.toInstant().toEpochMilli() + 1, false, false)));
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> Range.of("month", NOW)).getStatusCode());
        assertThrows(ResponseStatusException.class, () -> Range.of(null, NOW));
    }

    @Test
    void dailyDigestCountsOnlyYesterdaysUnreadReportsAndDoesNotDoubleCountImmediateExceptions() {
        var urgent = report("urgent", "erp", "follow", YESTERDAY.since(), false, true);
        var view = snapshot(report("today", "erp", "done", YESTERDAY.until(), false, false),
                report("late", "erp", "follow", YESTERDAY.until() - 1, false, false),
                report("read", "erp", "done", YESTERDAY.since(), true, true),
                report("other", "crm", "done", YESTERDAY.since(), false, true),
                report("unscoped", null, "done", YESTERDAY.since(), false, true), urgent,
                report("old", "erp", "done", YESTERDAY.since() - 1, false, false), todo("pending", "erp"));
        var daily = signals(view, new Settings("daily", true, false, List.of("erp"), 1), NOW);
        assertEquals(YESTERDAY.from(), daily.day());
        assertEquals(1, daily.dailyCount());
        assertEquals(1, daily.count());
        assertEquals(List.of(new PersonalWorkBriefing.Notice("urgent", PersonalWorkService.revisionOf(urgent),
                YESTERDAY.since(), true)), daily.latest());
        var deferred = signals(view, new Settings("daily", false, false, List.of("erp"), 1), NOW);
        assertFalse(deferred.watchExceptions());
        assertEquals(2, deferred.dailyCount());
        assertEquals(0, deferred.count());
        assertTrue(deferred.latest().isEmpty());
    }

    @Test
    void quietAndCompletionFiltersRespectExceptionOptInAndProjectScope() {
        var view = snapshot(report("progress", "erp", "follow", 10, false, false),
                report("finished", "erp", "done", 9, false, false),
                report("other", "crm", "done", 8, false, true),
                report("issue", "erp", "follow", 7, false, true));
        var completed = signals(view, new Settings("completed", true, false, List.of("erp"), 1), NOW);
        assertEquals(List.of("issue", "finished"), completed.latest().stream().map(n -> n.id()).toList());
        var onlyFinished = signals(view, new Settings("completed", false, false, List.of("erp"), 2), NOW);
        assertEquals(List.of("finished"), onlyFinished.latest().stream().map(n -> n.id()).toList());
        for (String mode : List.of("milestones", "completed", "daily")) {
            var urgent = signals(view, new Settings(mode, true, true, List.of("erp"), 3), NOW);
            assertEquals(List.of("issue"), urgent.latest().stream().map(n -> n.id()).toList());
            assertEquals(0, urgent.dailyCount());
            var muted = signals(view, new Settings(mode, false, true, List.of(), 4), NOW);
            assertEquals(0, muted.count());
            assertEquals(0, muted.dailyCount());
        }
    }

    @Test
    void notificationPreviewIsBoundedWithoutReducingCountsOrDroppingUrgentItems() {
        List<Item> items = new ArrayList<>();
        for (int n = 0; n < 14; n++) items.add(report("normal-" + n, "crm", "follow", 20 - n, false, false));
        items.add(report("urgent", "erp", "done", 1, false, true));
        var result = signals(new Snapshot(items, List.of()), ALL, NOW);
        assertEquals(15, result.count());
        assertEquals(12, result.latest().size());
        assertEquals("urgent", result.latest().get(0).id());
        assertEquals("normal-0", result.latest().get(1).id());
        for (int n = 0; n < 15; n++) items.add(report("old-" + n, "crm", "done", 1, false, true));
        var mixed = signals(new Snapshot(items, List.of()), ALL, NOW);
        assertEquals(30, mixed.count());
        assertEquals(12, mixed.latest().size());
        assertEquals("normal-0", mixed.latest().get(6).id());
    }

    @Test
    void digestSeparatesCurrentBacklogFromInPeriodChangesAndFiltersEveryPreview() {
        var old = todo("still-pending", "erp");
        var current = report("done", "erp", "done", YESTERDAY.since(), true, true);
        var previous = report("previous", "erp", "done", YESTERDAY.since() - 1, false, false);
        var hidden = report("excluded", "crm", "done", YESTERDAY.since(), false, true);
        var view = new Snapshot(List.of(current, previous, hidden, old), List.of("offline"));
        var result = digest(view, YESTERDAY, new Settings("daily", false, true, List.of("erp"), 5));
        assertTrue(result.focused());
        assertEquals(1, result.projectCount());
        assertEquals(1, result.changed());
        assertEquals(1, result.finished());
        assertEquals(1, result.exceptions());
        assertEquals(List.of(current), result.attention());
        assertEquals(List.of(current), result.preview().get("changed"));
        assertEquals(List.of(current), result.preview().get("done"));
        assertEquals(List.of(previous), result.preview().get("report"));
        assertEquals(List.of(old), result.preview().get("todo"));
        assertEquals(2, result.counts().get("done"));
        assertEquals(1, result.counts().get("unread"));
        assertEquals(List.of("offline"), result.unavailable());
        assertTrue(result.preview().values().stream().noneMatch(list -> list.contains(hidden)));
        assertFalse(digest(view, YESTERDAY, ALL).focused());
        assertEquals(2, digest(view, YESTERDAY, null).finished());
    }

    @Test
    void optionsComeOnlyFromAuthorizedWorkAndSettingsFailureKeepsWorkWithoutEnablingAlerts() {
        var view = snapshot(todo("a", "erp"), todo("b", "crm"), todo("c", "crm"),
                report("d", null, "done", 1, false, true));
        when(work.current(actor)).thenReturn(view);
        when(preferences.get(41L)).thenReturn(new Settings("daily", false, true, List.of("revoked"), 2))
                .thenThrow(new IllegalStateException("unavailable"));
        assertEquals(List.of("crm", "erp"), service.options(actor).availableProjects());
        var overview = service.overview(actor);
        assertNull(overview.signals());
        assertEquals(3, overview.work().counts().get("todo"));
        assertEquals(1, overview.work().counts().get("unread"));
        assertEquals(3, service.brief(actor, "today", false).counts().get("todo"));
        verify(preferences, times(2)).get(41L);
        verifyNoInteractions(models);
    }

    @Test
    void invalidRequestsEmptyWorkAndPartialSourcesNeverStartInference() {
        assertThrows(ResponseStatusException.class, () -> service.generate(actor, null));
        for (String id : List.of(" ", "x".repeat(129))) {
            assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                    () -> service.generate(actor, new Generate("today", true, id))).getStatusCode());
        }
        assertThrows(ResponseStatusException.class, () -> service.generate(actor, new Generate("all", true, "model-1")));
        verifyNoInteractions(work, preferences);
        when(preferences.get(41L)).thenReturn(ALL);
        when(work.current(actor)).thenReturn(snapshot(), new Snapshot(List.of(todo("a", "erp")), List.of("crm")));
        assertFalse(service.generate(actor, REQUEST).suggestion().generated());
        var partial = service.generate(actor, REQUEST);
        assertFalse(partial.suggestion().generated());
        assertEquals(List.of("crm"), partial.digest().unavailable());
        verifyNoInteractions(models);
    }

    @Test
    void revokedWorkCannotReturnFromBeforeInferenceEvenWhenCountsStayTheSame() {
        var fresh = todo("new", "crm");
        when(preferences.get(41L)).thenReturn(ALL);
        when(work.current(actor)).thenReturn(snapshot(todo("revoked", "erp")), snapshot(fresh));
        when(models.suggest(actor, "model-1", 1, 0, 0, 0)).thenReturn(GENERATED);
        var result = service.generate(actor, REQUEST);
        assertEquals(List.of(fresh), result.digest().preview().get("todo"));
        verify(work, times(2)).current(actor);
        verify(models).suggest(actor, "model-1", 1, 0, 0, 0);
    }

    @Test
    void revocationOrAnOutageDuringInferenceDiscardsTheSuggestionAndUsesOnlyTheNewSnapshot() {
        var before = snapshot(todo("restricted", "erp"));
        when(preferences.get(41L)).thenReturn(ALL);
        when(work.current(actor)).thenReturn(before, snapshot(), before,
                new Snapshot(List.of(todo("still-visible", "crm")), List.of("erp")));
        when(models.suggest(actor, "model-1", 1, 0, 0, 0)).thenReturn(GENERATED);
        var lost = service.generate(actor, REQUEST);
        assertFalse(lost.suggestion().generated());
        assertNull(lost.suggestion().advice());
        assertEquals(0, lost.digest().counts().get("todo"));
        assertTrue(lost.digest().preview().get("todo").isEmpty());
        var partial = service.generate(actor, REQUEST);
        assertFalse(partial.suggestion().generated());
        assertEquals(List.of("erp"), partial.digest().unavailable());
    }

    @Test
    void modelReceivesOnlyCountsAndAFocusedGenerationRechecksPreferences() {
        var backlog = snapshot(todo("a", "erp"), report("b", "erp", "follow", 1, false, false),
                todo("c", "crm"), report("d", "erp", "done", 1, true, false));
        var erp = new Settings("daily", false, true, List.of("erp"), 1);
        var crm = new Settings("completed", false, false, List.of("crm"), 2);
        when(preferences.get(41L)).thenReturn(erp, erp, erp, crm);
        when(work.current(actor)).thenReturn(backlog);
        when(models.suggest(actor, "model-1", 1, 1, 1, 0)).thenReturn(GENERATED);
        assertEquals(GENERATED, service.generate(actor, REQUEST).suggestion());
        var changed = service.generate(actor, REQUEST);
        assertFalse(changed.suggestion().generated());
        assertEquals(0, changed.digest().counts().get("unread"));
        assertEquals(List.of(todo("c", "crm")), changed.digest().preview().get("todo"));
        verify(models, times(2)).suggest(actor, "model-1", 1, 1, 1, 0);
        verifyNoMoreInteractions(models);
    }
}
