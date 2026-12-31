package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformDelegatedRequestScope;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.mcp.application.port.McpPlatformExtendedWorkflowOpsPort.Operation;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class RuntimeExtendedWorkflowOpsMcpAdapterTest {
    @Test void delegatesOnlyReadSelectionsAndPreservesConsoleDenials() {
        var runtime = mock(ControlRuntimePublicController.class);
        var sop = mock(ControlSopEvolutionController.class);
        var adapter = new RuntimeExtendedWorkflowOpsMcpAdapter(runtime, sop,
                mock(WorkflowExternalApiManagementController.class), new PlatformDelegatedRequestScope());
        var actor = new PlatformAuthenticatedSession(new PlatformPrincipal(72L, "operator", "operator"),
                "session", null, null, null, null);
        var args = Map.<String,Object>of("agentId", "bot", "workflowId", "wf", "workflowVersionId", 8L,
                "toolName", "find", "nodeId", "branch", "action", "SKIP", "days", 30, "confirmed", true);
        var selection = new ControlSopEvolutionController.Selection("erp", "bot", "wf", 8L,
                "find", "branch", "SKIP", 30, null, null, null);
        when(sop.effects(selection)).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        var previous = RequestContextHolder.getRequestAttributes();
        try {
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
            adapter.callRuntime(actor, Operation.FLOW_EVOLUTION_EXPERIENCE_LIST, "erp", null, Map.of());
            adapter.callRuntime(actor, Operation.FLOW_EVOLUTION_SOP_PREVIEW, "erp", null, args);
            assertThrows(ResponseStatusException.class, () ->
                    adapter.callRuntime(actor, Operation.FLOW_EVOLUTION_SOP_EFFECTS, "erp", null, args));
            verify(runtime).listSopExperience("erp");
            verify(sop).preview(selection);
            verify(sop).effects(selection);
            verifyNoMoreInteractions(runtime, sop);
        } finally {
            RequestContextHolder.setRequestAttributes(previous);
        }
    }
}
