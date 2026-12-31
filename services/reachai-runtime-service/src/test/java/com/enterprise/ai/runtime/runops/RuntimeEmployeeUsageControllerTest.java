package com.enterprise.ai.runtime.runops;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class RuntimeEmployeeUsageControllerTest {
    private final RuntimeRunMapper runs = mock(RuntimeRunMapper.class);
    private final RuntimeEmployeeUsageController controller = new RuntimeEmployeeUsageController(runs);
    private final MockHttpServletRequest request = new MockHttpServletRequest();

    @Test
    void bothReadsRequireVerifiedControlIdentity() {
        long end = System.currentTimeMillis();
        assertEquals(HttpStatus.UNAUTHORIZED, controller.employeeDays(request, "erp", 7, end).getStatusCode());
        request.setAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR, new VerifiedInternalServiceAuth("other", "", "default", ""));
        assertEquals(HttpStatus.UNAUTHORIZED, controller.employeeRuns(request, "erp", 7, end,
                false, null, null, null, null, 20, 0).getStatusCode());
        verifyNoInteractions(runs);
    }

    @Test
    void passesTheSameProjectAndWindowToBothReadsAndBoundsThePage() {
        request.setAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR,
                new VerifiedInternalServiceAuth(InternalServiceAuthHeaders.CALLER_CONTROL, "", "default", ""));
        long end = System.currentTimeMillis() - 3600000;
        var window = com.enterprise.ai.runtime.trace.usage.UsageWindow.of(90, end);
        controller.employeeDays(request, "erp", 90, end);
        controller.employeeRuns(request, "erp", 90, end, true, "t", "erp", "u", "g", 5000, -3);
        verify(runs).selectEmbedGroups(window.since(), window.until(), "erp", true);
        verify(runs).usageRuns(window.since(), window.until(), "erp", true, "t", "erp", "u", "g", 101, 0);
    }
}
