package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.common.capability.ProjectModuleCatalog.*;
import com.enterprise.ai.runtime.client.capability.RuntimeModuleClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeModuleReferencesTest {
    final String key = "m_" + "a".repeat(32);
    final ReferenceQuery query = new ReferenceQuery(2L, "shop", key);
    final RuntimeAgentConfigVersionMapper configs = mock(RuntimeAgentConfigVersionMapper.class);
    final RuntimeModuleClient client = mock(RuntimeModuleClient.class);
    final RuntimeModuleReferences refs = new RuntimeModuleReferences(configs, client, new ObjectMapper());
    final String config = """
            {"businessDiscovery":{"scope":{"projectCode":"shop","mode":"CUSTOM","follow":"READ",
            "modules":{"project-module:%s":"READ"},"include":[],"exclude":[],"pins":{}}}}
            """.formatted(key);

    @Test void matchesExactScopeAndRejectsUnparseableEvidence() {
        when(configs.lockModuleScopes(2L,"shop")).thenReturn(List.of(new RuntimeAgentConfigVersionMapper.ModuleScope(2L,"shop",config)));
        assertTrue(refs.inspect(query).inUse());
        assertFalse(refs.inspect(new ReferenceQuery(2L,"shop","m_"+"b".repeat(32))).inUse());
        when(configs.lockModuleScopes(2L,"shop")).thenReturn(List.of(new RuntimeAgentConfigVersionMapper.ModuleScope(2L,"shop","{")));
        assertThrows(IllegalStateException.class, () -> refs.inspect(query));
    }
    @Test void anotherProjectCanReferenceTheModuleThroughAnExplicitLink() {
        var linked = """
                {"businessDiscovery":{"sourceVersion":2,"systems":[{"projectId":2,"projectCode":"shop",
                "scope":{"projectCode":"shop","mode":"CUSTOM","follow":"READ",
                "modules":{"project-module:%s":"READ"},"include":[],"exclude":[]}}]}}
                """.formatted(key);
        when(configs.lockModuleScopes(2L,"shop")).thenReturn(List.of(new RuntimeAgentConfigVersionMapper.ModuleScope(1L,"erp",linked)));
        assertTrue(refs.inspect(query).inUse());
    }

    @Test void verifiesKeyBeforeCommitAndRejectsOnboardingGroups() {
        var agent = new RuntimeAgentEntity();
        agent.setProjectId(2L);
        agent.setProjectCode("shop");
        assertThrows(IllegalArgumentException.class, () -> refs.checkSaved(agent, config.replace("project-module:", "module:")));
        verifyNoInteractions(client);
        when(client.activeModuleKeys(2L)).thenReturn(new ActiveKeys(2L,List.of()), new ActiveKeys(3L,List.of(key)), new ActiveKeys(2L,List.of(key)));
        assertThrows(RuntimeAgentDraftConflictException.class, () -> refs.checkSaved(agent,config));
        assertThrows(RuntimeAgentDraftConflictException.class, () -> refs.checkSaved(agent,config));
        assertDoesNotThrow(() -> refs.checkSaved(agent,config));
    }
}
