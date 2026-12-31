package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.compat.SdkAgentRegistrationAttempts;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.resources.GrantedProjectModelCatalog;
import com.enterprise.ai.control.resources.ProjectResourceGrants;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

import static com.enterprise.ai.control.identity.PlatformPermissions.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SdkAgentRegistrationStatusControllerTest {
    @Test void checksProjectScopeBeforeReadingAndVerifiesCurrentGrantWithoutReplaying() {
        var access = mock(RuntimeManagementAccess.class);
        var history = mock(SdkAgentRegistrationAttempts.class);
        var grants = mock(ProjectResourceGrants.class);
        var models = mock(GrantedProjectModelCatalog.class);
        var controller = new SdkAgentRegistrationStatusController(access, history, grants, models);
        when(access.requireProject(AGENT_READ, 2L, "other")).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertThrows(ResponseStatusException.class, () -> controller.pending(2L, "other"));
        verifyNoInteractions(history, grants, models);
        var session = mock(PlatformAuthenticatedSession.class);
        when(access.requireProject(AGENT_READ, 1L, "mall")).thenReturn(session);
        when(history.pending(1L, "mall")).thenReturn(List.of(new SdkAgentRegistrationAttempts.Pending(
                "orders", 3, "refund", "SDK_AGENT_MODEL_GRANT_REQUIRED", LocalDateTime.now())));
        when(grants.requireDefinitionModel(1L, "mall", "refund")).thenReturn("private-instance-id");
        var row = controller.pending(1, "mall").getBody().items().get(0);
        verify(access).requireProject(session, PLATFORM_READ, 1L, "mall");
        verify(models).resolveGrantedProjectModel("mall", "private-instance-id");
        assertEquals("AVAILABLE", row.currentModelStatus());
        assertEquals("SDK_AGENT_MODEL_GRANT_REQUIRED", row.diagnostic());
        assertFalse(row.toString().contains("private-instance-id"));
        when(grants.requireDefinitionModel(1L, "mall", "refund"))
                .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertEquals("NOT_GRANTED", controller.pending(1, "mall").getBody().items().get(0).currentModelStatus());
        verifyNoMoreInteractions(models);
    }
}
