package com.enterprise.ai.control.mcp.api.management;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.mcp.application.employee.McpEmployeeAccessService;
import com.enterprise.ai.control.mcp.application.port.McpPublicationRepository;
import com.enterprise.ai.control.mcp.domain.employee.McpEmployeeAccess;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Optional;
import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class McpEmployeeProjectAccessTest {
    private static final String URL = "/api/mcp/employee-access/by-project";
    private final McpEmployeeAccessService service = mock(McpEmployeeAccessService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new McpEmployeeAccessController(
            service, new McpHubManagementAccess(), null, mock(McpPublicationRepository.class))).build();

    private PlatformAuthenticatedSession projectReader() {
        return new PlatformAuthenticatedSession(null, "session", null, List.of(),
                List.of(McpHubManagementAccess.READ),
                List.of(new PlatformPermissionGrant(McpHubManagementAccess.READ, "PROJECT", "shop")));
    }

    @Test
    void rejectsAnonymousAndUnrelatedProjectsBeforeLookup() throws Exception {
        mvc.perform(get(URL).param("projectCode", "shop")).andExpect(status().isUnauthorized());
        mvc.perform(get(URL).param("projectCode", "factory")
                        .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, projectReader()))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    void looksUpOnlyTheSelectedProjectAndDoesNotInventLiveTools() throws Exception {
        when(service.findByProjectCode("shop")).thenReturn(Optional.of(
                new McpEmployeeAccess(2L, 3L, 4L, "shop", "商城", true, true)));
        mvc.perform(get(URL).param("projectCode", " shop ")
                        .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, projectReader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.projectCode").value("shop"))
                .andExpect(jsonPath("$.projectId").value(4))
                .andExpect(jsonPath("$.publicationId").value(3))
                .andExpect(jsonPath("$.toolCount").value(0));
        verify(service).findByProjectCode("shop");
    }
}
