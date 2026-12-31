package com.enterprise.ai.runtime.debug;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeDebugSessionInternalControllerTest {
    private static final com.enterprise.ai.runtime.debug.RuntimeDebugSessionOwner OWNER =
            new com.enterprise.ai.runtime.debug.RuntimeDebugSessionOwner("default", "42");

    private jakarta.servlet.http.HttpServletRequest authenticated() {
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setAttribute(com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth.REQUEST_ATTR,
                new com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth(
                    com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders.CALLER_CONTROL, "PLATFORM_SESSION", "default", "42"));
        return request;
    }

    @Test
    void exposesOnlyInternalDebugSessionRoutes() throws Exception {
        Method create = RuntimeDebugSessionInternalController.class
                .getDeclaredMethod("create", RuntimeExecutableDebugSessionService.CreateRequest.class, jakarta.servlet.http.HttpServletRequest.class);
        Method get = RuntimeDebugSessionInternalController.class.getDeclaredMethod("get", String.class, jakarta.servlet.http.HttpServletRequest.class);
        Method submit = RuntimeDebugSessionInternalController.class
                .getDeclaredMethod("submit", String.class, RuntimeExecutableDebugSessionService.SubmitRequest.class, jakarta.servlet.http.HttpServletRequest.class);
        Method cancel = RuntimeDebugSessionInternalController.class.getDeclaredMethod("cancel", String.class, jakarta.servlet.http.HttpServletRequest.class);
        Method streamCreate = RuntimeDebugSessionInternalController.class
                .getDeclaredMethod("streamCreate", RuntimeExecutableDebugSessionService.CreateRequest.class, jakarta.servlet.http.HttpServletRequest.class);
        Method streamSubmit = RuntimeDebugSessionInternalController.class
                .getDeclaredMethod("streamSubmit", String.class, RuntimeExecutableDebugSessionService.SubmitRequest.class, jakarta.servlet.http.HttpServletRequest.class);

        assertArrayEquals(new String[] {"/internal/runtime/debug-sessions"}, create.getAnnotation(PostMapping.class).path());
        assertArrayEquals(new String[] {"/internal/runtime/debug-sessions/stream"},
                streamCreate.getAnnotation(PostMapping.class).path());
        assertArrayEquals(new String[] {"/internal/runtime/debug-sessions/{sessionId}"}, get.getAnnotation(GetMapping.class).path());
        assertArrayEquals(new String[] {"/internal/runtime/debug-sessions/{sessionId}/submit"},
                submit.getAnnotation(PostMapping.class).path());
        assertArrayEquals(new String[] {"/internal/runtime/debug-sessions/{sessionId}/submit/stream"},
                streamSubmit.getAnnotation(PostMapping.class).path());
        assertArrayEquals(new String[] {"/internal/runtime/debug-sessions/{sessionId}/cancel"},
                cancel.getAnnotation(PostMapping.class).path());
    }

    @Test
    void delegatesDebugSessionRoutesToRuntimeService() {
        RuntimeExecutableDebugSessionService service = mock(RuntimeExecutableDebugSessionService.class);
        RuntimeDebugSessionInternalController controller = new RuntimeDebugSessionInternalController(service);
        RuntimeExecutableDebugSessionService.CreateRequest createRequest =
                new RuntimeExecutableDebugSessionService.CreateRequest("WORKFLOW_WORKING_COPY", Map.of(), "hello", Map.of(), Map.of(), "create-1");
        RuntimeExecutableDebugSessionService.SubmitRequest submitRequest =
                new RuntimeExecutableDebugSessionService.SubmitRequest("submit", Map.of("approved", true), null, "ask-1", "respond-1");
        RuntimeExecutableDebugSessionService.SessionView expected =
                new RuntimeExecutableDebugSessionService.SessionView(
                        "session-1", "run-1", "trace-1", "WORKFLOW_WORKING_COPY", true, "SUCCESS", "answer",
                        "ok", List.of(), List.of(), Map.of(), null, null, null, null, null, null);
        when(service.create(OWNER, createRequest)).thenReturn(expected);
        when(service.get(OWNER, "session-1")).thenReturn(expected);
        when(service.submit(OWNER, "session-1", submitRequest)).thenReturn(expected);
        when(service.cancel(OWNER, "session-1")).thenReturn(expected);

        ResponseEntity<RuntimeExecutableDebugSessionService.SessionView> createResponse = controller.create(createRequest, authenticated());
        ResponseEntity<RuntimeExecutableDebugSessionService.SessionView> getResponse = controller.get("session-1", authenticated());
        ResponseEntity<RuntimeExecutableDebugSessionService.SessionView> submitResponse =
                controller.submit("session-1", submitRequest, authenticated());
        ResponseEntity<RuntimeExecutableDebugSessionService.SessionView> cancelResponse = controller.cancel("session-1", authenticated());

        assertEquals(HttpStatus.OK, createResponse.getStatusCode());
        assertEquals(expected, createResponse.getBody());
        assertEquals(expected, getResponse.getBody());
        assertEquals(expected, submitResponse.getBody());
        assertEquals(expected, cancelResponse.getBody());
        verify(service).create(OWNER, createRequest);
        verify(service).get(OWNER, "session-1");
        verify(service).submit(OWNER, "session-1", submitRequest);
        verify(service).cancel(OWNER, "session-1");
    }

    @Test
    void delegatesDebugSessionStreamRoutesToRuntimeService() {
        RuntimeExecutableDebugSessionService service = mock(RuntimeExecutableDebugSessionService.class);
        RuntimeDebugSessionInternalController controller = new RuntimeDebugSessionInternalController(service);
        RuntimeExecutableDebugSessionService.CreateRequest createRequest =
                new RuntimeExecutableDebugSessionService.CreateRequest("WORKFLOW_WORKING_COPY", Map.of(), "hello", Map.of(), Map.of(), "create-1");
        RuntimeExecutableDebugSessionService.SubmitRequest submitRequest =
                new RuntimeExecutableDebugSessionService.SubmitRequest("submit", Map.of("approved", true), null, "ask-1", "respond-1");
        org.springframework.web.servlet.mvc.method.annotation.SseEmitter createEmitter =
                new org.springframework.web.servlet.mvc.method.annotation.SseEmitter();
        org.springframework.web.servlet.mvc.method.annotation.SseEmitter submitEmitter =
                new org.springframework.web.servlet.mvc.method.annotation.SseEmitter();
        when(service.streamCreate(OWNER, createRequest)).thenReturn(createEmitter);
        when(service.streamSubmit(OWNER, "session-1", submitRequest)).thenReturn(submitEmitter);

        assertEquals(createEmitter, controller.streamCreate(createRequest, authenticated()));
        assertEquals(submitEmitter, controller.streamSubmit("session-1", submitRequest, authenticated()));
        verify(service).streamCreate(OWNER, createRequest);
        verify(service).streamSubmit(OWNER, "session-1", submitRequest);
    }
}
