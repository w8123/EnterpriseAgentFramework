package com.enterprise.ai.control.mcp.api.management;

import com.enterprise.ai.control.identity.PlatformAccountRoleController;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformDelegatedRequestScope;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.mcp.application.port.McpPlatformAccountPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AccountMcpPlatformAdapterTest {
    @Test void grantReplacementUsesOnlyTheApprovedRevisionAndNeverReloadsUsers() {
        var controller = mock(PlatformAccountRoleController.class);
        var adapter = new AccountMcpPlatformAdapter(controller, new PlatformDelegatedRequestScope(), new ObjectMapper());
        var actor = new PlatformAuthenticatedSession(new PlatformPrincipal(42L, "operator", "Operator"),
                "session", null, List.of(), List.of(), List.of());
        var client = new MockHttpServletRequest();
        String header = McpPlatformAccountPort.DIRECTORY_REVISION;
        client.addHeader(header, "999");
        var previous = RequestContextHolder.getRequestAttributes();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(client));
        try {
            doAnswer(call -> {
                HttpServletRequest request = call.getArgument(0);
                assertEquals("13", request.getHeader(header));
                assertEquals(List.of("13"), Collections.list(request.getHeaders("x-reachai-directory-revision")));
                return ResponseEntity.ok(List.of());
            }).when(controller).saveUserGrants(any(), eq(7L),
                    eq(List.of(new PlatformAccountRoleController.RoleGrantCommand(2L, "PROJECT", "orders"))));
            List<Map<String, Object>> grants = List.of(Map.of("roleId", 2, "scopeType", "PROJECT", "scopeValue", "orders"));
            assertThrows(IllegalArgumentException.class, () -> adapter.replaceGrants(actor, 7L, null, grants));
            assertEquals(200, adapter.replaceGrants(actor, 7L, "13", grants).getStatusCode().value());
            assertEquals("999", client.getHeader(header));
            verify(controller).saveUserGrants(any(), eq(7L), anyList());
            verifyNoMoreInteractions(controller);
        } finally {
            RequestContextHolder.setRequestAttributes(previous);
        }
    }
}
