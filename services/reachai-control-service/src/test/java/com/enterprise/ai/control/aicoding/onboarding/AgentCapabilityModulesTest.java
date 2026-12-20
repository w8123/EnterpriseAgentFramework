package com.enterprise.ai.control.aicoding.onboarding;

import com.enterprise.ai.common.agent.ProjectCapabilityLabels;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentCapabilityModulesTest {
    private final ProjectOnboardingCheckpointMapper checkpoints = mock(ProjectOnboardingCheckpointMapper.class);
    private final CapabilityProjectOnboardingClient client = mock(CapabilityProjectOnboardingClient.class);
    private final AgentCapabilityModules modules = new AgentCapabilityModules(checkpoints, client, new ObjectMapper());

    @Test void joinOnlyCurrentProjectOpenedOrSelectedModulesAndFormalClassifications() {
        var checkpoint = new ProjectOnboardingCheckpointEntity();
        checkpoint.setProjectId(7L);
        checkpoint.setProjectCode("shop");
        checkpoint.setCheckpointJson("""
            {"modules":[
              {"moduleKey":"orders","moduleName":"订单","selected":true,"capabilities":[{"name":"list","title":"查询订单"}]},
              {"moduleKey":"ignored","capabilities":[{"name":"list"}]},
              {"moduleKey":"after","status":"OPENED","capabilities":[{"name":"shop:list"}]}
            ]}
            """);
        when(checkpoints.selectOne(any())).thenReturn(checkpoint);
        var group = List.of(new ProjectCapabilityLabels.Group(8L, "客服"));
        when(client.capabilityLabels(7L)).thenReturn(new ProjectCapabilityLabels(7L, List.of(
                new ProjectCapabilityLabels.Entry("shop:list", "列表", group),
                new ProjectCapabilityLabels.Entry("http-api:shop:dev:delivery", "物流", group),
                new ProjectCapabilityLabels.Entry("other:list", "外部", group))));
        var result = modules.index(7L, "shop", true, Set.of());
        assertTrue(result.complete());
        assertEquals("查询订单", result.titles().get("shop:list"));
        assertEquals(Set.of("module:orders", "module:after", "group:8"), result.groupsFor("shop:list").keySet());
        assertEquals("客服", result.groupsFor("http-api:shop:dev:delivery").get("group:8"));
        assertTrue(result.groupsFor("other:list").isEmpty());
    }

    @Test void unavailableClassificationNeverWidensExecutionOrSilentlyDropsSavedRules() {
        when(client.capabilityLabels(7L)).thenThrow(new IllegalStateException("offline"));
        assertFalse(modules.index(7L, "shop", true, Set.of()).complete());
        assertThrows(IllegalStateException.class, () -> modules.index(7L, "shop", false, Set.of("group:1")));
        assertTrue(modules.index(7L, "shop", false, Set.of("module:orders")).complete());
        verify(client, times(2)).capabilityLabels(7L);
    }
}
