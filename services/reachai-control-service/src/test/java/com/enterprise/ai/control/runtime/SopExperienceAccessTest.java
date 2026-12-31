package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;

import static com.enterprise.ai.control.identity.PlatformPermissions.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SopExperienceAccessTest {
    private final RuntimeProxyClient proxy = mock(RuntimeProxyClient.class);
    private final RuntimeManagementAccess access = mock(RuntimeManagementAccess.class);
    private final ControlRuntimePublicController controller = new RuntimeControllerFixture(proxy).build();
    private final PlatformAuthenticatedSession session = new PlatformAuthenticatedSession(
            new PlatformPrincipal(72L,"operator","operator"),"session",null,null,null,null);

    @Test void scopesListAndRemovesClientEvidenceAndActor() {
        controller.setRuntimeManagementAccess(access);
        when(access.requireProject(AGENT_READ,null,"orders")).thenReturn(session);
        when(access.requireProject(AGENT_WRITE,null,"orders")).thenReturn(session);
        when(proxy.listSopExperience(any())).thenReturn(ResponseEntity.ok(Map.of("items",
                List.of(Map.of("projectCode","other")))));
        assertThrows(ResponseStatusException.class, () -> controller.listSopExperience("orders"));
        verify(proxy).listSopExperience(Map.of("projects",List.of("orders")));
        controller.proposeSopExperience(Map.of("projectCode","orders","actor","spoof","count",22,"advice","spoof"));
        verify(proxy).proposeSopExperience(argThat(v -> "72".equals(v.get("actor"))
                && !v.containsKey("count") && !v.containsKey("advice")));
        when(access.requireProject(AGENT_PUBLISH,null,"orders"))
                .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        var review = Map.<String,Object>of("projectCode","orders","decision","APPROVE","version",1);
        assertThrows(ResponseStatusException.class, () -> controller.reviewSopExperience("id",review));
        verify(proxy, never()).reviewSopExperience(any());
    }
}
