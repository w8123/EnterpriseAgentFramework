package com.enterprise.ai.runtime.client.control;

import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.internal.InternalPromptReferenceController;
import com.enterprise.ai.control.internalauth.ControlInternalServiceAuthVerifier;
import com.enterprise.ai.control.prompt.ControlPromptRegistryService;
import com.enterprise.ai.control.prompt.ControlPromptRegistryService.PromptVersionView;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.RequestTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RuntimePromptReferenceContractTest {
    @Test
    void signedRuntimeBodyRoundTripsThroughControlAndCannotBeReplayed() throws Exception {
        var mapper = new ObjectMapper();
        var projects = mock(CapabilityProjectOnboardingClient.class);
        var registry = mock(ControlPromptRegistryService.class);
        when(projects.getProjectById(7L)).thenReturn(Map.of("projectId", 7, "projectCode", "orders"));
        when(registry.getPrompt("orders", "rules", null, "production")).thenReturn(new PromptVersionView(
                "orders", "rules", "规则", 3, "production", Map.of("production", 3),
                "逐条核实", "请核实 {{input}}", List.of(), null, null, null, null, null, "digest", null, null));
        var consumed = new HashSet<String>();
        String secret = "runtime-control-test-secret";
        var verifier = new ControlInternalServiceAuthVerifier(
                (caller, nonce, now, ttl, max) -> consumed.add(nonce), secret, "", 300, 600, 1000, 4096);
        var mvc = MockMvcBuilders.standaloneSetup(
                new InternalPromptReferenceController(verifier, projects, registry, mapper)).build();

        var payload = new RuntimeControlCatalogClient.PromptRequest(7L,
                List.of(new RuntimeControlCatalogClient.PromptReference("rules", null)));
        String path = "/internal/control/prompts/resolve";
        var template = new RequestTemplate().method("POST").uri(path);
        template.body(mapper.writeValueAsBytes(payload), StandardCharsets.UTF_8);
        new RuntimeAgentSkillInternalAuthFeignConfig().runtimeAgentSkillInternalAuthInterceptor(secret).apply(template);
        var request = post(path).contentType(MediaType.APPLICATION_JSON).content(template.body());
        template.headers().forEach((key, values) -> values.forEach(value -> request.header(key, value)));
        var body = mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        List<RuntimeControlCatalogClient.PromptFragment> result = mapper.readValue(body, new TypeReference<>() {});
        assertEquals(List.of(new RuntimeControlCatalogClient.PromptFragment("rules", 3, "逐条核实")), result);
        mvc.perform(request).andExpect(status().isUnauthorized());
        verify(projects).getProjectById(7L);
    }
}
