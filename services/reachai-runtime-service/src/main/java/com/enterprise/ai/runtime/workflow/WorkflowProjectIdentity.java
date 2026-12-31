package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.util.StringUtils;

final class WorkflowProjectIdentity {
    private WorkflowProjectIdentity() { }

    static String projectCredential(HttpServletRequest request, String expectedProjectCode) {
        return resolve(request, expectedProjectCode, false);
    }

    static String projectOrPlatform(HttpServletRequest request, String expectedProjectCode) {
        return resolve(request, expectedProjectCode, true);
    }

    private static String resolve(HttpServletRequest request, String expectedProjectCode, boolean allowPlatform) {
        Object raw = request.getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR);
        if (!(raw instanceof VerifiedInternalServiceAuth auth)
                || !InternalServiceAuthHeaders.CALLER_CONTROL.equals(auth.caller())
                || (!InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL.equals(auth.identitySource())
                        && !(allowPlatform && InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION.equals(auth.identitySource())))
                || !StringUtils.hasText(auth.identityTenantId())) {
            return null;
        }
        String verifiedProject = auth.identityTenantId().trim();
        if (StringUtils.hasText(expectedProjectCode) && !verifiedProject.equals(expectedProjectCode.trim())) {
            return null;
        }
        return verifiedProject;
    }
}
