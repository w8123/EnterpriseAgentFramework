package com.enterprise.ai.control.aicoding.onboarding;

import com.enterprise.ai.common.exception.GlobalExceptionHandler;
import com.enterprise.ai.control.aicoding.api.AiCodingTaskExceptionHandler;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ProjectOnboardingCheckpointControllerTest {
    private final ProjectOnboardingCheckpointService service = mock(ProjectOnboardingCheckpointService.class);
    private final PlatformAuthenticatedSession session = new PlatformAuthenticatedSession(
            new PlatformPrincipal(1L, "operator", "维护人员"), "session", LocalDateTime.now().plusHours(1),
            null, null, null);

    @Test
    void keepsDefaultFullAndRoutesOnlyExplicitWorkbenchReadsToTheProjection() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new ProjectOnboardingCheckpointController(service)).build();
        String path = "/api/registry/projects/shop/onboarding-checkpoint";
        String attribute = PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE;
        mvc.perform(get(path).requestAttr(attribute, session)).andExpect(status().isOk());
        mvc.perform(get(path).param("view", "workbench").param("knownRevision", "4").requestAttr(attribute, session))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(get(path).param("view", "unknown").requestAttr(attribute, session))
                .andExpect(status().isBadRequest());
        mvc.perform(get(path).param("view", "workbench")).andExpect(status().isUnauthorized());
        verify(service).getForConsole(session, "shop");
        verify(service).getForWorkbench(session, "shop", 4);
        verifyNoMoreInteractions(service);
    }

    @Test
    void consoleUsesHttpErrorsAndPreservesOnlyBusinessDiagnostics() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new ProjectOnboardingCheckpointController(service))
                .setControllerAdvice(new GlobalExceptionHandler(), new AiCodingTaskExceptionHandler()).build();
        when(service.confirmAndOpen(eq(session), eq("shop"), any()))
                .thenThrow(new IllegalStateException("请先处理待确认的敏感操作"))
                .thenThrow(new IllegalArgumentException("页面提交策略无效"))
                .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "项目权限不足"))
                .thenThrow(new RuntimeException("ignored-internal-diagnostic"));
        var open = post("/api/registry/projects/shop/onboarding-checkpoint/open")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session)
                .contentType("application/json").content("{}");
        mvc.perform(open).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AI_CODING_TASK_CONFLICT"))
                .andExpect(jsonPath("$.message").value("请先处理待确认的敏感操作"));
        mvc.perform(open).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("页面提交策略无效"));
        mvc.perform(open).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("项目权限不足"));
        mvc.perform(open).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message").value("AI Coding 服务暂时不可用，请稍后重试。"));
    }
}
