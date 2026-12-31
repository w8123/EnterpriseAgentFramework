package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.runtime.model.AgentModelSelection;
import com.enterprise.ai.runtime.client.ResourceUseClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelCatalogClient;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeAgentModelsTest {
    private static final String FIXED = "{\"modelSelection\":{\"mode\":\"FIXED\"}}";
    private static final String LIMITED = "{\"modelSelection\":{\"mode\":\"LIMITED\",\"modelInstanceIds\":[\"a\",\"b\"]}}";
    private static final String ALL = "{\"modelSelection\":{\"mode\":\"ALL\"}}";
    private final RuntimeModelCatalogClient catalog = mock(RuntimeModelCatalogClient.class);
    private final ResourceUseClient grants = mock(ResourceUseClient.class);
    private final RuntimeAgentModels models = new RuntimeAgentModels(catalog, grants);

    @Test
    void draftsAndReleaseRequireValidPolicyAndListedDefault() {
        for (var selection : List.of("null", "[]", "{}", "{\"mode\":\"all\"}",
                "{\"mode\":\"LIMITED\",\"modelInstanceIds\":[\"a\"]}",
                "{\"mode\":\"LIMITED\",\"modelInstanceIds\":[\"a\",\"a\"]}",
                "{\"mode\":\"LIMITED\",\"modelInstanceIds\":[34,\"a\"]}",
                "{\"mode\":\"FIXED\",\"modelInstanceIds\":[\"a\"]}",
                "{\"mode\":\"FIXED\",\"mode\":\"ALL\"}",
                "{\"mode\":\"ALL\",\"allowAny\":true}"))
            assertThrows(IllegalArgumentException.class, () -> AgentModelSelection.read("{\"modelSelection\":" + selection + "}"));
        for (var malformed : List.of("null", "[]", "{", "{} {}", "{\"modelSelection\":null,\"modelSelection\":{}}"))
            assertThrows(IllegalArgumentException.class, () -> AgentModelSelection.read(malformed));
        assertThrows(IllegalArgumentException.class, () -> AgentModelSelection.read(LIMITED, "other"));
        assertThrows(IllegalArgumentException.class, () -> AgentModelSelection.read(LIMITED, null));
        assertThrows(IllegalArgumentException.class, () -> AgentModelSelection.read(FIXED, " a"));
        assertThrows(IllegalArgumentException.class, () -> AgentModelSelection.read("{\"engineProfile\":\"cli\"," + ALL.substring(1)));
        assertThrows(IllegalArgumentException.class, () -> AgentModelSelection.read("{\"sdkModelAlias\":\"project\"," + ALL.substring(1)));
        assertTrue(AgentModelSelection.read(FIXED, null).isPresent());
        assertTrue(AgentModelSelection.read(ALL, null).isPresent());
        assertTrue(AgentModelSelection.read(LIMITED, "a").isPresent());
    }

    @Test
    void instanceRoutingDoesNotOfferAnEmployeeModelOverride() {
        assertTrue(AgentModelSelection.read(null).isEmpty());
        assertTrue(AgentModelSelection.read("  ").isEmpty());
        for (var agent : List.of(context("{\"source\":\"project-onboarding\"}", "demohr"),
                context("{\"sdkModelAlias\":\"project\"}", "demohr", "agent", "SDK"),
                context("{}", null, "@document", "STUDIO"))) {
            assertTrue(AgentModelSelection.read(agent.config().getConfigJson()).isEmpty());
            assertTrue(models.chatOptions(agent, false).models().isEmpty());
            assertEquals("FIXED", models.chatOptions(agent, false).modelSelectionMode());
            assertSame(agent, models.select(agent, null));
            assertSame(agent, models.select(agent, "a"));
            assertThrows(IllegalArgumentException.class, () -> models.select(agent, "b"));
            assertThrows(IllegalArgumentException.class, () -> models.select(agent, List.of("a")));
        }
        verifyNoInteractions(catalog, grants);
    }

    @Test
    void fixedRequiresAnAvailablePrimaryAndSdkAuthorityNeverOffersAlternatives() {
        var fixed = context(FIXED, "demohr");
        var sdk = context(ALL, "demohr", "agent", "SDK");
        assertThrows(IllegalArgumentException.class, () -> models.chatOptions(sdk, false));
        assertThrows(IllegalArgumentException.class, () -> models.select(sdk, "b"));
        assertThrows(IllegalArgumentException.class, () -> models.select(fixed, "b"));
        verifyNoInteractions(catalog);
        catalog(List.of(row("a", "other")));
        assertThrows(IllegalArgumentException.class, () -> models.select(fixed, null));
        catalog(List.of(row("a", "demohr")));
        assertSame(fixed, models.select(fixed, null));
        assertTrue(models.chatOptions(fixed, false).models().isEmpty());
    }

    @Test
    void limitedUsesOnlyActiveOptionsAndNeverChangesThePublishedSnapshot() {
        catalog(List.of(row("a", ""), row("b", "demohr"), row("c", "")));
        var context = context(LIMITED, "demohr");
        var options = models.chatOptions(context, false);
        assertTrue(options.personalMemoryEnabled());
        assertEquals("a", options.defaultModelInstanceId());
        assertEquals(List.of("a","b"), options.models().stream().map(RuntimeAgentModels.Option::id).toList());
        assertEquals("b", models.select(context, "b").config().getModelInstanceId());
        assertEquals("a", context.config().getModelInstanceId());
        assertSame(context, models.select(context, null));
        assertThrows(IllegalArgumentException.class, () -> models.select(context, "c"));
        assertThrows(IllegalArgumentException.class, () -> models.select(context, List.of("b")));
        catalog(List.of(row("a", "")));
        assertThrows(IllegalArgumentException.class, () -> models.select(context, "b"));
        var owner = new RuntimeAgentEntity();
        owner.setId("agent");
        owner.setProjectCode("demohr");
        var draft = new RuntimeAgentConfigVersionEntity();
        draft.setConfigJson(LIMITED);
        draft.setModelInstanceId("a");
        var policy = AgentModelSelection.read(LIMITED, "a").orElseThrow();
        assertThrows(IllegalArgumentException.class, () -> models.validate(owner, draft, true, policy));
        catalog(List.of(row("a",""),row("b","demohr")));
        models.validate(owner, draft, true, policy);
    }

    @Test
    void allRespectsProjectTypeStatusAndDisabledCapabilitiesAndReflectsNewModels() {
        var context = context("{\"sandbox\":{\"enabled\":true,\"readFiles\":true,\"visionEnabled\":true}," + ALL.substring(1), "demohr");
        catalog(List.of(row("a", "other"), row("b", "demohr"), row("global", ""),
                Map.of("id","embed","modelType","EMBEDDING","status","ACTIVE"),
                Map.of("id","disabled","modelType","LLM","status","DISABLED"),
                Map.of("id","chat-only","modelType","LLM","status","ACTIVE","capabilities",List.of("chat")),
                Map.of("id","no-images","modelType","LLM","status","ACTIVE","capabilities",List.of("chat","tools")),
                Map.of("id","decision","modelType","LLM","status","ACTIVE","capabilityMode","DECISION"),
                Map.of("id","nochat","modelType","LLM","status","ACTIVE","capabilitySources",Map.of("chat","DISABLED")),
                Map.of("id","novision","modelType","LLM","status","ACTIVE","capabilitySources",Map.of("vision","UNSUPPORTED")),
                Map.of("id","notools","modelType","LLM","status","ACTIVE","capabilitySources",Map.of("tools","DISABLED"))));
        var options = models.chatOptions(context, false);
        assertNull(options.defaultModelInstanceId());
        assertEquals(List.of("b","global"), options.models().stream().map(RuntimeAgentModels.Option::id).toList());
        assertThrows(IllegalArgumentException.class, () -> models.select(context, null));
        catalog(List.of(row("new","")));
        assertEquals("new", models.select(context, "new").config().getModelInstanceId());
        verifyNoInteractions(grants);
    }

    @Test
    void standaloneAlwaysChecksTheApplicationGrantAtUseTime() {
        var context = context(ALL, null);
        catalog(List.of(row("a",""), row("b",""), row("project","demohr")));
        var grant = new ResourceUseClient.Request("AGENT","agent","MODEL","b");
        when(grants.check(grant)).thenReturn(new ResourceUseClient.Decision(true, false), new ResourceUseClient.Decision(false, false));
        var options = models.chatOptions(context, true);
        assertFalse(options.personalMemoryEnabled());
        assertEquals(List.of(new RuntimeAgentModels.Option("b","模型 b")), options.models());
        assertThrows(IllegalArgumentException.class, () -> models.select(context, "b"));
    }

    private static RuntimeAgentExecutionContext context(String json, String project) {
        return context(json, project, "agent", "STUDIO");
    }

    private static RuntimeAgentExecutionContext context(String json, String project, String id, String authority) {
        var agent = new RuntimeAgentExecutionView(id, project == null ? null : 1L, project, "assistant",
                "助手", null, null, null, true, 2L, null, null, authority);
        var config = RuntimeAgentConfigSnapshot.builder().agentId(id).id(2L).status("ACTIVE").modelInstanceId("a")
                .personalMemoryRead(true).toolCatalogMode("PROJECT_CAPABILITIES").configJson(json).build();
        return new RuntimeAgentExecutionContext(agent, config, List.of(), List.of(), List.of(), List.of(), null);
    }

    private Map<String, Object> row(String id, String project) {
        return Map.of("id",id,"status","ACTIVE","modelType","LLM","name","模型 " + id,"projectCode",project,
                "capabilities", List.of("chat", "vision", "tools"));
    }

    private void catalog(List<Map<String,Object>> items) {
        when(catalog.listInternal("LLM","ACTIVE")).thenReturn(ResponseEntity.ok(items));
    }
}
