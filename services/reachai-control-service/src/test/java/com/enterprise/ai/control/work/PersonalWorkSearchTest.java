package com.enterprise.ai.control.work;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PersonalWorkSearchTest {
    private static PersonalWorkItem row(String kind, String state, boolean report, long updated) {
        return new PersonalWorkItem(kind, kind + updated, "erp", "合同", "描述", state,
                "状态", report, "v1", updated, null, null);
    }

    @Test void searchIntersectsTabAndSourceAndCountsBeforeCursor() {
        var actor = new PlatformAuthenticatedSession(new PlatformPrincipal(1L, "user", "person"), "session",
                LocalDateTime.now(), List.of(), List.of(), List.of());
        var source = mock(PersonalWorkSource.class);
        when(source.load(actor)).thenReturn(List.of(
                row("platform", "todo", false, 110),
                row("workflow", "todo", false, 111),
                row("review", "todo", false, 112),
                row("mcp", "follow", false, 111),
                row("memory", "todo", false, 111)));
        var service = new PersonalWorkService(List.of(source), mock(PersonalWorkJournal.class));
        var first = service.list(actor, approvals(null));
        assertEquals(2, first.total());
        assertEquals("workflow", first.items().get(0).work().kind());
        assertNotNull(first.nextCursor());
        var second = service.list(actor, approvals(first.nextCursor()));
        assertEquals(2, second.total());
        assertEquals("platform", second.items().get(0).work().kind());
        assertNull(second.nextCursor());
    }

    private static PersonalWorkService.Query approvals(String cursor) {
        return new PersonalWorkService.Query("todo", null, null, "合同", null, null, null, cursor, 1,
                "approvals", 110L, 112L, null, null);
    }

    @Test void openClosedAndUnreadAreIndependentAndUnknownTimeIsNotADate() {
        var open = new PersonalWorkService.Item("1", row("delegation", "follow", true, 10), false);
        var done = new PersonalWorkService.Item("2", row("delegation", "done", false, 20), true);
        var unread = PersonalWorkSearch.compile("unreadReports", null, null, null, null);
        assertTrue(unread.matches(open));
        assertFalse(unread.matches(new PersonalWorkService.Item(open.id(), open.work(), true)));
        assertFalse(unread.matches(done));
        assertTrue(PersonalWorkSearch.compile("open", 10L, 20L, null, null).matches(open));
        assertFalse(PersonalWorkSearch.compile("open", null, null, null, null).matches(done));
        var results = PersonalWorkSearch.compile("results", null, null, null, null);
        assertTrue(results.matches(open));
        assertTrue(results.matches(done));
        var unknown = new PersonalWorkService.Item("3", row("review", "todo", false, 0), true);
        assertTrue(PersonalWorkSearch.compile(null, null, null, null, null).matches(unknown));
        assertFalse(PersonalWorkSearch.compile(null, null, 100L, null, null).matches(unknown));
    }

    @Test void invalidFiltersFailClosed() {
        assertThrows(ResponseStatusException.class, () -> PersonalWorkSearch.compile("allUsers", null, null, null, null));
        assertThrows(ResponseStatusException.class, () -> PersonalWorkSearch.compile(null, 20L, 20L, null, null));
        assertThrows(ResponseStatusException.class, () -> PersonalWorkSearch.compile(null, -1L, null, null, null));
        assertThrows(ResponseStatusException.class, () -> PersonalWorkSearch.compile(null, null, Long.MAX_VALUE, null, null));
        assertThrows(ResponseStatusException.class, () -> PersonalWorkSearch.compile("open", 1L, null, 2L, null));
        assertThrows(ResponseStatusException.class, () -> PersonalWorkSearch.compile("open", null, null, 2L, 2L));
    }

    @Test void delegatedDateIsIndependentFromUpdatesAndNeverInferredFromOtherTimestamps() {
        var yesterday = PersonalWorkSearch.compile("open", null, null, 100L, 200L);
        var updatedToday = new PersonalWorkService.Item("1", new PersonalWorkItem("delegation", "task",
                "erp", "任务", "说明", "follow", "执行中", false, "v1", 210L,
                "chat", null, null, false, 100L), true);
        var missing = new PersonalWorkService.Item("2", row("delegation", "follow", false, 110L), true);
        assertTrue(yesterday.matches(updatedToday));
        assertFalse(yesterday.matches(missing));
        assertFalse(yesterday.matches(new PersonalWorkService.Item("3", row("review", "todo", false, 110L), true)));
        assertFalse(PersonalWorkSearch.compile("open", null, null, 0L, 100L).matches(updatedToday));
        var updated = PersonalWorkSearch.compile("open", 100L, 200L, null, null);
        assertTrue(updated.matches(missing));
        assertFalse(updated.matches(updatedToday));
    }
}
