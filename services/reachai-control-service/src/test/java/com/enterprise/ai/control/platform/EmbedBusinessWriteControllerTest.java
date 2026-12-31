package com.enterprise.ai.control.platform;

import com.enterprise.ai.control.runtime.BusinessApplicationDirectory;
import com.enterprise.ai.control.runtime.BusinessWriteService;
import com.enterprise.ai.control.runtime.BusinessWriteService.Entry;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EmbedBusinessWriteControllerTest {
    final PlatformEmbedTokenService tokens = mock(PlatformEmbedTokenService.class);
    final PlatformEmbedSessionService sessions = mock(PlatformEmbedSessionService.class);
    final HostedAgentEntry hosted = mock(HostedAgentEntry.class);
    final BusinessApplicationDirectory apps = mock(BusinessApplicationDirectory.class);
    final BusinessWriteService writes = mock(BusinessWriteService.class);
    final EmbedBusinessWriteController api = new EmbedBusinessWriteController(tokens,sessions,hosted,apps,writes);
    final PlatformEmbedTokenClaims claims = new PlatformEmbedTokenClaims();

    EmbedBusinessWriteControllerTest() {
        claims.setAgentId("agent");
        claims.setBusinessSessionId("login");
        claims.setTenantId("default");
        claims.setExternalUserId("employee");
        claims.setProjectCode("erp");
        when(tokens.verify("valid")).thenReturn(claims);
        when(tokens.verifyHosted("hosted.valid")).thenReturn(claims);
    }

    @Test void noBusinessLoginOrInvalidSessionCannotPrepare() {
        claims.setBusinessSessionId(null);
        assertThrows(ResponseStatusException.class, () -> api.options("Bearer valid","s1"));
        claims.setBusinessSessionId("login");
        when(sessions.requireActiveSession("s2",claims)).thenThrow(new PlatformEmbedTokenException("mismatch"));
        assertThrows(ResponseStatusException.class, () -> api.options("Bearer valid","s2"));
        assertThrows(ResponseStatusException.class, () -> api.options(null,"s2"));
        verifyNoInteractions(writes, apps, hosted);
    }

    @Test void projectIdentityAndPublishedVersionComeFromTheVerifiedSession() {
        var entry = new Entry(3L,"canonical","12","PROJECT_EMBED","erp","s");
        when(apps.projectEntry("erp","agent","s","default","employee",List.of())).thenReturn(entry);
        when(writes.catalog(entry)).thenReturn(new BusinessWriteService.Catalog("12",List.of()));
        var options = api.options("Bearer valid","s");
        assertEquals("canonical",options.getBody().get("agentId"));
        assertEquals("12",options.getBody().get("version"));
        assertEquals("no-store",options.getHeaders().getCacheControl());
        verify(sessions).requireActiveSession("s",claims);
        verifyNoInteractions(hosted);
    }

    @Test void oldHostedGrantsAndPortalAreReadOnly() {
        claims.setHostUserId(3L);
        var read = new EmbedApplicationGrants.Grant("g",1,"erp","agent",12,"EMBED","origin",
                List.of(3L),List.of("wms"),"ACTIVE",4,5L,List.of());
        var write = new EmbedApplicationGrants.Grant("g",1,"erp","agent",12,"EMBED","origin",
                List.of(3L),List.of("wms"),"ACTIVE",4,5L,List.of("procurement"));
        var portal = new EmbedApplicationGrants.Grant("g",1,"erp","agent",12,"PORTAL","origin",
                List.of(3L),List.of("wms"),"ACTIVE",4,5L,List.of("procurement"));
        when(hosted.requireClaims(claims)).thenReturn(read, portal, write);
        assertThrows(ResponseStatusException.class, () -> api.options("Bearer hosted.valid","s"));
        assertThrows(ResponseStatusException.class, () -> api.options("Bearer hosted.valid","s"));
        assertEquals(new Entry(3,"agent","12","HOSTED_APP","erp","s"),api.entry("Bearer hosted.valid","s"));
        verifyNoInteractions(writes,apps);
    }
}
