package com.enterprise.ai.control.compat;

import com.enterprise.ai.common.exception.GlobalExceptionHandler;
import com.enterprise.ai.control.client.capability.CapabilityProxyClient;
import feign.FeignException;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RegistryCompatibilityControllerTest {

    @Test
    void keepsPublicRegistryRouteShapeOnControlService() throws Exception {
        RequestMapping controllerMapping = RegistryCompatibilityController.class.getAnnotation(RequestMapping.class);
        Method registerProject = RegistryCompatibilityController.class.getDeclaredMethod(
                "registerProject", Map.class, String.class, String.class, String.class, String.class, String.class);
        Method listInstances = RegistryCompatibilityController.class.getDeclaredMethod("listInstances", String.class, boolean.class);

        assertArrayEquals(new String[] {"/api/registry/projects"}, controllerMapping.value());
        assertArrayEquals(new String[] {"/register"}, registerProject.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/{projectCode}/instances"}, listInstances.getAnnotation(GetMapping.class).value());
    }

    @Test
    void delegatesProjectRegistrationToCapabilityService() {
        CapabilityProxyClient capabilityProxyClient = mock(CapabilityProxyClient.class);
        RegistryCompatibilityController controller = new RegistryCompatibilityController(capabilityProxyClient);
        Map<String, Object> request = Map.of("projectCode", "demo");
        ResponseEntity<Map<String, Object>> delegated = ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(Map.of("projectCode", "demo", "status", "QUEUED"));
        when(capabilityProxyClient.registerProject(
                request, null, "demo-key", "123", "nonce", "signature")).thenReturn(delegated);

        ResponseEntity<Map<String, Object>> response = controller.registerProject(
                request, null, "demo-key", "123", "nonce", "signature");

        assertEquals(delegated, response);
        verify(capabilityProxyClient).registerProject(
                request, null, "demo-key", "123", "nonce", "signature");
    }

    @Test
    void mapsRejectedRegistrationToHttp400WithoutExposingDownstreamDetails() throws Exception {
        CapabilityProxyClient capabilityProxyClient = mock(CapabilityProxyClient.class);
        Request downstreamRequest = Request.create(Request.HttpMethod.POST,
                "http://capability/api/registry/projects/register", Map.of(), null, StandardCharsets.UTF_8, null);
        FeignException rejection = FeignException.errorStatus("registerProject",
                Response.builder().request(downstreamRequest).status(400).reason("Bad Request")
                        .body("{\"message\":\"registry enrollment token has been revoked\"}", StandardCharsets.UTF_8)
                        .build());
        when(capabilityProxyClient.registerProject(Map.of("projectCode", "demo"), "enrollment-fixture",
                null, null, null, null)).thenThrow(rejection);
        var mvc = MockMvcBuilders.standaloneSetup(new RegistryCompatibilityController(capabilityProxyClient))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        mvc.perform(post("/api/registry/projects/register")
                        .header("X-ReachAI-Registry-Enrollment-Token", "enrollment-fixture")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"projectCode\":\"demo\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().json("""
                        {"message":"SDK registration rejected. Check the project configuration and registration credentials."}
                        """));
    }

    @Test
    void delegatesInstanceListingToCapabilityService() {
        CapabilityProxyClient capabilityProxyClient = mock(CapabilityProxyClient.class);
        RegistryCompatibilityController controller = new RegistryCompatibilityController(capabilityProxyClient);
        ResponseEntity<Object> delegated = ResponseEntity.ok(Map.of(
                "code", 200,
                "message", "success",
                "data", List.of(Map.of("projectCode", "demo", "instanceId", "instance-1"))
        ));
        when(capabilityProxyClient.listInstances("demo", false)).thenReturn(delegated);

        ResponseEntity<Object> response = controller.listInstances("demo", false);

        assertEquals(delegated, response);
        verify(capabilityProxyClient).listInstances("demo", false);
    }
}
