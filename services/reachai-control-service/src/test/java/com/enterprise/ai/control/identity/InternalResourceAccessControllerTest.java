package com.enterprise.ai.control.identity;

import com.enterprise.ai.control.internalauth.ControlInternalServiceAuthVerifier;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InternalResourceAccessControllerTest {
    @Test void externalQueriesRequireBothLivePermissions() throws Exception {
        var access = mock(ResourceAccessService.class);
        var json = new ObjectMapper();
        var endpoint = new InternalResourceAccessController(mock(ControlInternalServiceAuthVerifier.class), access, json);
        var request = new MockHttpServletRequest("POST", InternalResourceAccessController.PATH);
        byte[] body = json.writeValueAsBytes(new InternalResourceAccessController.Check("WORKFLOW","wf","KNOWLEDGE","17"));
        when(access.allowsUse("WORKFLOW","wf","KNOWLEDGE","17")).thenReturn(true, true, false);
        when(access.allowsExternalQuery("wf", "17")).thenReturn(false, true);
        assertEquals(new InternalResourceAccessController.Decision(true, false), endpoint.check(request, body));
        assertEquals(new InternalResourceAccessController.Decision(true, true), endpoint.check(request, body));
        assertEquals(new InternalResourceAccessController.Decision(false, false), endpoint.check(request, body));
        verify(access, times(2)).allowsExternalQuery("wf", "17");
    }

    @Test void requiresTheExactRuntimeRequestAndReturnsOnlyTheDecision() throws Exception {
        var auth = mock(ControlInternalServiceAuthVerifier.class);
        var access = mock(ResourceAccessService.class);
        var json = new ObjectMapper();
        var endpoint = new InternalResourceAccessController(auth,access,json);
        var request = new MockHttpServletRequest("POST",InternalResourceAccessController.PATH);
        byte[] body = json.writeValueAsBytes(new InternalResourceAccessController.Check("AGENT","a","MODEL","m"));
        byte[] rejected = new byte[0];
        doThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED)).when(auth).requireRuntime(request,rejected);
        assertEquals(401,assertThrows(ResponseStatusException.class,() -> endpoint.check(request,rejected)).getStatusCode().value());
        verifyNoInteractions(access);
        when(access.allowsUse("AGENT","a","MODEL","m")).thenReturn(true);
        assertEquals("{\"allowed\":true,\"externalQuery\":false}",json.writeValueAsString(endpoint.check(request,body)));
        verify(auth).requireRuntime(request,body);
        assertFalse(endpoint.check(request,json.writeValueAsBytes(
                new InternalResourceAccessController.Check("AGENT","b","MODEL","m"))).allowed());
    }
}
