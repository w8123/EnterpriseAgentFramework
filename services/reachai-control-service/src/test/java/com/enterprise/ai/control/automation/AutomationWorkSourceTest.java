package com.enterprise.ai.control.automation;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AutomationWorkSourceTest {
    @Test void onlyOwnedAndReadableOccurrencesExposeReceiptsAndReviewRequiresOperate() {
        var gateway = mock(RuntimeAutomationGateway.class);
        var source = new AutomationWorkSource(gateway, new AutomationManagementAccess(null), new ObjectMapper());
        var read = new PlatformPermissionGrant(AutomationManagementAccess.READ, "PROJECT", "erp");
        var operate = new PlatformPermissionGrant(AutomationManagementAccess.OPERATE, "PROJECT", "erp");
        var account = new PlatformPrincipal(44L, "a", "a");
        var visible = new AutomationWorkSource.Row("key", "erp", "报表", "21", "REVIEW", 100,
                List.of("UNKNOWN", "DELIVERED", "FAILED"));
        var hidden = new AutomationWorkSource.Row("key2", "crm", "报表", "22", "REVIEW", 110, List.of());
        when(gateway.get(AutomationWorkSource.PATH, Map.of(), "platform-user:44"))
                .thenReturn(ResponseEntity.ok(List.of(visible, hidden)));
        var rows = source.load(new PlatformAuthenticatedSession(account, "id", LocalDateTime.now(),
                List.of(), List.of(), List.of(read)));
        assertEquals(1, rows.size());
        assertEquals("21", rows.get(0).step());
        assertEquals("follow", rows.get(0).state());
        assertTrue(rows.get(0).description().contains("已确认投递 1 份，失败 1 份，尚未确认 1 份"));
        var operator = source.load(new PlatformAuthenticatedSession(account, "id", LocalDateTime.now(),
                List.of(), List.of(), List.of(read, operate)));
        assertEquals("todo", operator.get(0).state());
    }
}
