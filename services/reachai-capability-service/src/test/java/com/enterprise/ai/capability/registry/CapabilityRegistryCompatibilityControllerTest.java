package com.enterprise.ai.capability.registry;

import com.enterprise.ai.agent.registry.RegistryContracts.ProjectRegisterRequest;
import com.enterprise.ai.agent.registry.RegistryContracts.RegistryProjectResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CapabilityRegistryCompatibilityControllerTest {

    @Test
    void keepsSdkRegistryRouteShapeForControlDelegation() throws Exception {
        RequestMapping controllerMapping =
                CapabilityRegistryCompatibilityController.class.getAnnotation(RequestMapping.class);
        Method registerProject = CapabilityRegistryCompatibilityController.class
                .getDeclaredMethod("registerProject", ProjectRegisterRequest.class, String.class, String.class,
                        String.class, String.class, String.class);
        Method listInstances = CapabilityRegistryCompatibilityController.class
                .getDeclaredMethod("listInstances", String.class, boolean.class);

        assertArrayEquals(new String[] {"/api/registry/projects"}, controllerMapping.value());
        assertArrayEquals(new String[] {"/register"}, registerProject.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/{projectCode}/instances"}, listInstances.getAnnotation(GetMapping.class).value());
    }

    @Test
    void registerProjectRouteDelegatesToCapabilityRegistryService() {
        CapabilityRegistryService registryService = mock(CapabilityRegistryService.class);
        CapabilityRegistryCompatibilityController controller =
                new CapabilityRegistryCompatibilityController(registryService);
        ProjectRegisterRequest request = new ProjectRegisterRequest(
                "demo",
                "Demo",
                "dev",
                "owner",
                "PRIVATE",
                "http://localhost:8080",
                "/demo",
                List.of("http://localhost:5173"),
                List.of("agent-1"),
                120,
                Map.of("source", "test")
        );
        RegistryProjectResponse delegated = new RegistryProjectResponse(1L, "demo", "Demo", "dev", "PRIVATE", null, null);
        when(registryService.registerProject(org.mockito.ArgumentMatchers.eq(request),
                org.mockito.ArgumentMatchers.eq("ren_once"), org.mockito.ArgumentMatchers.any())).thenReturn(delegated);

        ResponseEntity<?> response = controller.registerProject(request, "ren_once", null, null, null, null);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(delegated, response.getBody());
        verify(registryService).registerProject(org.mockito.ArgumentMatchers.eq(request),
                org.mockito.ArgumentMatchers.eq("ren_once"), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void registrationBodyCannotReplaceTheSignedIdentity() throws Exception {
        var registry = mock(CapabilityRegistryService.class);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders
                .standaloneSetup(new CapabilityRegistryCompatibilityController(registry)).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/registry/projects/register")
                .contentType("application/json")
                .header("X-ReachAI-App-Key", "signed-key")
                .header("X-ReachAI-Timestamp", "123")
                .header("X-ReachAI-Nonce", "nonce")
                .header("X-ReachAI-Signature", "signature")
                .content("""
                        {"projectCode":"demo","name":"Demo","baseUrl":"https://demo.invalid",
                         "appKey":"untrusted-body-key","appSecret":"untrusted-body-secret"}
                        """)).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        var body = org.mockito.ArgumentCaptor.forClass(ProjectRegisterRequest.class);
        verify(registry).registerProject(body.capture(), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.eq(new com.enterprise.ai.agent.registry.RegistrySecurityService.RegistrySignatureHeaders(
                        "signed-key", "123", "nonce", "signature")));
        var fields = new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(body.getValue());
        assertEquals("demo", fields.path("projectCode").asText());
        org.junit.jupiter.api.Assertions.assertFalse(fields.has("appKey") || fields.has("appSecret"));
    }

    @Test
    void listInstancesRouteDelegatesToCapabilityRegistryService() {
        CapabilityRegistryService registryService = mock(CapabilityRegistryService.class);
        CapabilityRegistryCompatibilityController controller =
                new CapabilityRegistryCompatibilityController(registryService);
        when(registryService.listInstances("demo", false)).thenReturn(List.of());

        ResponseEntity<?> response = controller.listInstances("demo", false);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(List.of(), response.getBody());
        verify(registryService).listInstances("demo", false);
    }
}
