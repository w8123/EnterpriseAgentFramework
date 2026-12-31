package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.runtime.execution.market.MarketBinding;
import com.enterprise.ai.runtime.execution.market.RuntimeMarketExecution;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogQuery;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RuntimeMarketAgentTest {
    private final ObjectMapper json = new ObjectMapper();
    private final RuntimeAgentMapper agents = mock(RuntimeAgentMapper.class);
    private final RuntimeAgentConfigVersionMapper configs = mock(RuntimeAgentConfigVersionMapper.class);
    private final RuntimeAgentWorkflowToolMapper tools = mock(RuntimeAgentWorkflowToolMapper.class);
    private final RuntimeAgentRemoteBindingMapper remotes = mock(RuntimeAgentRemoteBindingMapper.class);
    private final RuntimeMarketExecution market = mock(RuntimeMarketExecution.class);
    private final RuntimeAgentConfigService service = new RuntimeAgentConfigService(configs, tools,
            mock(RuntimeAgentSkillBindingMapper.class), remotes, agents, mock(RuntimeWorkflowToolCatalogQuery.class), json);
    private final MarketBinding pin = new MarketBinding(9, 4, 6, "a".repeat(64));

    @Test void revokedPinBlocksPublicationWithoutChangingTheActiveAgent() throws Exception {
        ReflectionTestUtils.setField(service, "market", market);
        var agent = new RuntimeAgentEntity();
        agent.setId("policy");
        agent.setActiveConfigVersionId(3L);
        when(agents.selectById("policy")).thenReturn(agent);
        var draft = new RuntimeAgentConfigVersionEntity();
        draft.setAgentId("policy");
        draft.setId(4L);
        draft.setStatus("DRAFT");
        draft.setSystemPrompt("请查询目的地");
        draft.setModelInstanceId("model");
        draft.setToolCatalogMode("ALLOW_LIST");
        draft.setConfigJson(json.writeValueAsString(Map.of("marketTools", List.of(pin))));
        when(configs.selectById(4L)).thenReturn(draft);
        when(configs.selectOne(any())).thenReturn(draft);
        when(market.requireAgent("policy", pin, false)).thenThrow(new IllegalArgumentException("revoked"));
        assertThrows(IllegalArgumentException.class, () -> AgentDraftFixture.unit(service, agent).projectPublish(4L, "tester"));
        verify(market).requireAgent("policy", pin, false);
        assertEquals("DRAFT", draft.getStatus());
        assertEquals(3L, agent.getActiveConfigVersionId());
        agent.setProjectCode("sales");
        when(market.requireAgent("policy", pin, true)).thenThrow(new IllegalArgumentException("missing fixed params"));
        assertThrows(IllegalArgumentException.class, () -> AgentDraftFixture.unit(service, agent).projectPublish(4L, "tester"));
        verify(market).requireAgent("policy", pin, true);
        verifyNoMoreInteractions(market);
    }

    @Test void marketToolNameMustBeUniqueAcrossWorkflowAndRemoteBindings() throws Exception {
        var draft = new RuntimeAgentConfigVersionEntity();
        draft.setId(4L);
        draft.setConfigJson(json.writeValueAsString(Map.of("marketTools", List.of(pin))));
        var tool = new RuntimeAgentWorkflowToolEntity();
        tool.setToolName(pin.toolName());
        when(tools.selectList(any())).thenReturn(List.of(tool));
        assertThrows(IllegalArgumentException.class,
                () -> RuntimeAgentConfigValidator.validateUniqueToolNames(json, tools, remotes, draft));
        tool.setToolName("workflow_tool");
        var remote = new RuntimeAgentRemoteBindingEntity();
        remote.setToolName(pin.toolName());
        when(remotes.selectList(any())).thenReturn(List.of(remote));
        assertThrows(IllegalArgumentException.class,
                () -> RuntimeAgentConfigValidator.validateUniqueToolNames(json, tools, remotes, draft));
    }
}
