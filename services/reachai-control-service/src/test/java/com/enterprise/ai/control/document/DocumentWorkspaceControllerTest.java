package com.enterprise.ai.control.document;

import com.enterprise.ai.control.identity.*;
import com.enterprise.ai.control.platform.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DocumentWorkspaceControllerTest {
    private final DocumentGateway gateway=mock(DocumentGateway.class);
    private final PlatformRequestAuthorization auth=mock(PlatformRequestAuthorization.class);
    private final PlatformEmbedTokenService tokens=mock(PlatformEmbedTokenService.class);
    private final PlatformEmbedSessionService sessions=mock(PlatformEmbedSessionService.class);
    private final DocumentWorkspaceController controller=new DocumentWorkspaceController(gateway,auth,tokens,sessions);
    private MockHttpServletRequest request(){
        var req=new MockHttpServletRequest();
        req.setContent("{\"action\":\"LIST\",\"tenantId\":\"forged\",\"userId\":\"other\",\"projectCode\":\"other\"}".getBytes(StandardCharsets.UTF_8));
        return req;
    }

    @Test void usesVerifiedPlatformUser() throws Exception {
        var req=request();
        var principal=new PlatformPrincipal(91L,"operator","employee");
        when(auth.requireAuthenticated(req)).thenReturn(new PlatformAuthenticatedSession(principal,"session",null,null,null,null));
        controller.personal(req);
        verify(gateway).execute(eq("PLATFORM"),eq("default"),eq("91"),eq("_personal"),any());
    }

    @Test void mustBindLiveEmbedSessionAndItsProject() throws Exception {
        assertThrows(ResponseStatusException.class,()->controller.embedded(request(),"s",null));
        var claims=new PlatformEmbedTokenClaims();
        when(tokens.verify("test")).thenReturn(claims);
        assertThrows(ResponseStatusException.class,()->controller.embedded(request(),"s","Bearer test"));
        verifyNoInteractions(gateway);
        var session=new PlatformEmbedSessionEntity();
        session.setTenantId("org"); session.setExternalUserId("employee");session.setProjectCode("project");
        when(sessions.requireActiveSession("s",claims)).thenReturn(session);
        controller.embedded(request(),"s","Bearer test");
        verify(gateway).execute(eq("EMBED_SESSION"),eq("org"),eq("employee"),eq("project"),any());
    }
}
