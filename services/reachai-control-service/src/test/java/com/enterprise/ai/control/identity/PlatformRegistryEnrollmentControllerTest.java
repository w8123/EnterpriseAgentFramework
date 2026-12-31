package com.enterprise.ai.control.identity;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.control.identity.CapabilityRegistryEnrollmentGateway.EnrollmentProject;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

class PlatformRegistryEnrollmentControllerTest {

    @Test
    void rejectsEnrollmentBeforeCallingCapabilityWithoutProjectWritePermission() {
        var authorizationService = new PlatformAuthorizationService(null, null, null, null);
        var requestAuthorization = new PlatformRequestAuthorization(authorizationService);
        CapabilityRegistryEnrollmentGateway enrollmentGateway = mock(CapabilityRegistryEnrollmentGateway.class);
        PlatformAuthAuditService auditService = mock(PlatformAuthAuditService.class);
        var request = new MockHttpServletRequest();
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE,
                new PlatformAuthenticatedSession(new PlatformPrincipal(42L, "operator", "操作员"),
                        "session", null, List.of(), List.of(PlatformPermissions.PLATFORM_WRITE),
                        List.of(new PlatformPermissionGrant(PlatformPermissions.PLATFORM_WRITE, "PROJECT", "orders--east"))));
        PlatformRegistryEnrollmentController controller = new PlatformRegistryEnrollmentController(
                requestAuthorization, enrollmentGateway, auditService);

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> controller.issue(
                        request,
                        new EnrollmentProject("orders--east", null, null, null, null, null, null, null, null, 27L)));

        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
        verifyNoInteractions(enrollmentGateway, auditService);
    }

    @Test
    void forwardsCreationMetadataAndPinsTokenRenewalToProject() {
        PlatformRequestAuthorization requestAuthorization = mock(PlatformRequestAuthorization.class);
        PlatformAuthAuditService auditService = mock(PlatformAuthAuditService.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        var actor = new PlatformAuthenticatedSession(new PlatformPrincipal(42L, "operator", "操作员"),
                "session", null, List.of(), List.of(), List.of());
        var http = new RestTemplate();
        var server = MockRestServiceServer.createServer(http);
        var enrollmentGateway = new CapabilityRegistryEnrollmentGateway(
                http, "http://capability:18605", new ObjectMapper(), new InternalServiceAuthSigner("test-secret"));
        PlatformRegistryEnrollmentController controller = new PlatformRegistryEnrollmentController(
                requestAuthorization, enrollmentGateway, auditService);
        when(requestAuthorization.requireResourcePermission(
                request, PlatformPermissions.PLATFORM_WRITE, "PROJECT", null, "orders"))
                .thenReturn(actor);
        String issuanceUrl = "http://capability:18605/internal/capability/registry/enrollments";
        server.expect(requestTo(issuanceUrl))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(InternalServiceAuthHeaders.IDENTITY_USER_ID, "42"))
                .andExpect(content().json("""
                        {"projectCode":"orders","name":"订单","baseUrl":"https://orders.example.com","sdkLanguage":"java","createOnly":true}
                        """))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body("""
                        {"enrollmentToken":"one-time-token","projectCode":"orders","expiresAt":"2026-08-30T10:00:00Z","ttlHours":72}
                        """));
        server.expect(requestTo(issuanceUrl)).andRespond(withStatus(HttpStatus.CONFLICT));
        server.expect(requestTo(issuanceUrl))
                .andExpect(content().json("""
                        {"projectCode":"orders","projectId":27}
                        """))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body("""
                        {"enrollmentToken":"renewed-token","projectCode":"orders","expiresAt":"2026-08-30T11:00:00Z","ttlHours":72}
                        """));

        server.expect(requestTo(issuanceUrl))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body("""
                        {"enrollmentToken":"missing-ttl","projectCode":"orders","expiresAt":"2026-08-30T11:00:00Z"}
                        """));
        var project = new EnrollmentProject(" Orders ", "订单", null, null, null, "https://orders.example.com",
                null, "java", true, null);
        ResponseEntity<PlatformRegistryEnrollmentController.RegistryEnrollmentView> response =
                controller.issue(request, project);
        ResponseStatusException duplicate = assertThrows(ResponseStatusException.class,
                () -> controller.issue(request, project));
        ResponseEntity<PlatformRegistryEnrollmentController.RegistryEnrollmentView> renewed = controller.issue(request,
                new EnrollmentProject("orders", null, null, null, null, null, null, null, null, 27L));

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        assertEquals("orders", response.getBody().projectCode());
        assertEquals(HttpStatus.CONFLICT, duplicate.getStatusCode());
        assertEquals(HttpStatus.CREATED, renewed.getStatusCode());
        assertEquals("renewed-token", renewed.getBody().enrollmentToken());
        var malformed = assertThrows(ResponseStatusException.class, () -> controller.issue(request, project));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, malformed.getStatusCode());
        verify(auditService, times(2)).record(
                eq(actor),
                eq("REGISTRY_ENROLLMENT_ISSUED"),
                eq("REGISTRY_PROJECT"),
                eq("orders"),
                any());
        server.verify();
    }
}
