package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkflowProjectIdentityTest {
    @Test
    void projectOnlyAndPlatformEnabledRoutesKeepDistinctPolicies() {
        var request = new MockHttpServletRequest();
        request.setAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR, new VerifiedInternalServiceAuth(
                CALLER_CONTROL, IDENTITY_SOURCE_PLATFORM_SESSION, "sales", "member"));
        assertNull(WorkflowProjectIdentity.projectCredential(request, "sales"));
        assertEquals("sales", WorkflowProjectIdentity.projectOrPlatform(request, "sales"));
        assertNull(WorkflowProjectIdentity.projectOrPlatform(request, "another"));
        request.setAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR, new VerifiedInternalServiceAuth(
                CALLER_CONTROL, IDENTITY_SOURCE_PROJECT_CREDENTIAL, "sales", "service"));
        assertEquals("sales", WorkflowProjectIdentity.projectCredential(request, " sales "));
        assertEquals("sales", WorkflowProjectIdentity.projectOrPlatform(request, null));
        assertNull(WorkflowProjectIdentity.projectCredential(request, "another"));
    }

    @Test
    void bothPoliciesRequireVerifiedControlIdentityAndProject() {
        var request = new MockHttpServletRequest();
        request.addHeader(IDENTITY_TENANT_ID, "sales");
        assertNull(WorkflowProjectIdentity.projectCredential(request, "sales"));
        assertNull(WorkflowProjectIdentity.projectOrPlatform(request, "sales"));
        for (var auth : new VerifiedInternalServiceAuth[] {
                new VerifiedInternalServiceAuth(CALLER_RUNTIME, IDENTITY_SOURCE_PROJECT_CREDENTIAL, "sales", "service"),
                new VerifiedInternalServiceAuth(CALLER_CONTROL, IDENTITY_SOURCE_PROJECT_CREDENTIAL, " ", "service"),
                new VerifiedInternalServiceAuth(CALLER_CONTROL, "UNSUPPORTED", "sales", "service")}) {
            request.setAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR, auth);
            assertNull(WorkflowProjectIdentity.projectCredential(request, null));
            assertNull(WorkflowProjectIdentity.projectOrPlatform(request, null));
        }
    }
}
