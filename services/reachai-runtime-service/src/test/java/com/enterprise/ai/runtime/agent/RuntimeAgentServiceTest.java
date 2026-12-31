package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.runtime.agent.RuntimeAgentEntity;
import com.enterprise.ai.runtime.agent.RuntimeAgentMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeAgentServiceTest {
    @org.junit.jupiter.api.BeforeAll
    static void initializeAgentSqlMetadata() {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), "agent-identity-test"),
                RuntimeAgentEntity.class);
    }

    @Test
    void embedIdentityListDoesNotLoadConfigurationsOrTools() {
        RuntimeAgentMapper mapper = mock(RuntimeAgentMapper.class);
        RuntimeAgentConfigService configs = mock(RuntimeAgentConfigService.class);
        when(mapper.selectList(any())).thenReturn(List.of(entity("agent-1")));
        RuntimeAgentService service = new RuntimeAgentService(mapper, configs);

        assertEquals(List.of(new RuntimeAgentService.EmbedIdentityView("agent-1", "orders", "orders-agent", true)),
                service.listEmbedIdentities("orders"));
        org.mockito.Mockito.verifyNoInteractions(configs);
        assertTrue(service.listEmbedIdentities(" ").isEmpty());
        verify(mapper).selectList(any());
    }

    @Test
    void createNormalizesDefaultsAndWritesRuntimeAgentTable() {
        RuntimeAgentMapper mapper = mock(RuntimeAgentMapper.class);
        RuntimeAgentConfigService configService = mock(RuntimeAgentConfigService.class);
        when(configService.resolveDisplayConfig(any())).thenReturn(Optional.empty());
        RuntimeAgentService service = new RuntimeAgentService(mapper, configService);
        RuntimeAgentIdentityRequest request = new RuntimeAgentIdentityRequest(
                null,
                7L,
                "orders",
                "orders-agent",
                "Orders Agent",
                null,
                null,
                null,
                null);

        RuntimeAgentView created = service.create(request);

        ArgumentCaptor<RuntimeAgentEntity> captor = ArgumentCaptor.forClass(RuntimeAgentEntity.class);
        verify(mapper).insert(captor.capture());
        RuntimeAgentEntity saved = captor.getValue();
        assertNotNull(saved.getId());
        assertEquals("PROJECT", saved.getVisibility());
        assertEquals(true, saved.getEnabled());
        assertEquals("orders-agent", created.keySlug());
        verify(configService, never()).saveEditableDraft(any());
        verify(configService, never()).writeDraft(any(), any());
    }

    @Test
    void operatorMayDisableCodeDefinedAgentWithoutChangingItsDefinition() {
        RuntimeAgentMapper mapper = mock(RuntimeAgentMapper.class);
        RuntimeAgentEntity agent = entity("agent-1");
        agent.setDefinitionAuthority("SDK");
        when(mapper.selectById("agent-1")).thenReturn(agent);
        RuntimeAgentConfigService configs = mock(RuntimeAgentConfigService.class);
        when(configs.resolveDisplayConfig(any())).thenReturn(Optional.empty());
        RuntimeAgentService service = new RuntimeAgentService(mapper, configs);
        service.update("agent-1", new RuntimeAgentIdentityRequest(null, null, null, null, null, null, null, null, false));
        assertEquals(false, agent.getEnabled());
        org.junit.jupiter.api.Assertions.assertThrows(RuntimeAgentConfigConflictException.class,
                () -> service.update("agent-1", new RuntimeAgentIdentityRequest(null, null, null, null, "modified", null, null, null, true)));
        assertEquals(false, agent.getEnabled());
    }

    @Test
    void updateMergesAllowedFields() {
        RuntimeAgentMapper mapper = mock(RuntimeAgentMapper.class);
        RuntimeAgentEntity existing = entity("agent-1");
        when(mapper.selectById("agent-1")).thenReturn(existing);
        RuntimeAgentConfigService configService = mock(RuntimeAgentConfigService.class);
        when(configService.resolveDisplayConfig(any())).thenReturn(Optional.empty());
        RuntimeAgentService service = new RuntimeAgentService(mapper, configService);

        RuntimeAgentView updated = service.update("agent-1", new RuntimeAgentIdentityRequest(
                null,
                null,
                null,
                null,
                "Orders Agent v2",
                "desc",
                null,
                null,
                false));

        assertEquals("Orders Agent v2", updated.name());
        assertEquals(false, existing.getEnabled());
        verify(mapper).update(org.mockito.ArgumentMatchers.isNull(), any(com.baomidou.mybatisplus.core.conditions.Wrapper.class));
        verify(configService, never()).saveEditableDraft(any());
        verify(configService, never()).writeDraft(any(), any());
    }

    @Test
    void findAndDeleteDelegateToRuntimeAgentMapper() {
        RuntimeAgentMapper mapper = mock(RuntimeAgentMapper.class);
        RuntimeAgentEntity existing = entity("agent-1");
        when(mapper.selectById("agent-1")).thenReturn(existing);
        when(mapper.deleteById("agent-1")).thenReturn(1);
        RuntimeAgentConfigService configService = mock(RuntimeAgentConfigService.class);
        when(configService.resolveDisplayConfig(any())).thenReturn(Optional.empty());
        RuntimeAgentService service = new RuntimeAgentService(mapper, configService);

        Optional<RuntimeAgentView> found = service.findById("agent-1");
        boolean deleted = service.delete("agent-1");

        assertTrue(found.isPresent());
        assertEquals("agent-1", found.get().id());
        assertEquals(true, deleted);
        verify(configService).deleteAllForAgent("agent-1");
    }

    @Test
    void findByIdOrKeySlugRetainsDisplayConfigResolution() {
        RuntimeAgentMapper mapper = mock(RuntimeAgentMapper.class);
        RuntimeAgentConfigService configService = mock(RuntimeAgentConfigService.class);
        RuntimeAgentEntity existing = entity("agent-1");
        when(mapper.selectByIdOrKeySlug("orders-agent")).thenReturn(existing);
        when(configService.resolveDisplayConfig("agent-1")).thenReturn(Optional.empty());
        RuntimeAgentService service = new RuntimeAgentService(mapper, configService);

        Optional<RuntimeAgentView> found = service.findByIdOrKeySlug("orders-agent");

        assertTrue(found.isPresent());
        assertEquals("agent-1", found.get().id());
        verify(mapper).selectByIdOrKeySlug("orders-agent");
        verify(mapper, never()).selectById(any());
        verify(configService).resolveDisplayConfig("agent-1");
    }

    @Test
    void listAppliesFiltersAndMapsResults() {
        RuntimeAgentMapper mapper = mock(RuntimeAgentMapper.class);
        when(mapper.selectList(any())).thenReturn(List.of(entity("agent-1")));
        RuntimeAgentConfigService configService = mock(RuntimeAgentConfigService.class);
        when(configService.resolveDisplayConfig(any())).thenReturn(Optional.empty());
        RuntimeAgentService service = new RuntimeAgentService(mapper, configService);

        List<RuntimeAgentView> items = service.list(7L, "orders");

        assertEquals(1, items.size());
        assertEquals("agent-1", items.get(0).id());
        verify(mapper).selectList(any());
    }

    private RuntimeAgentEntity entity(String id) {
        RuntimeAgentEntity entity = new RuntimeAgentEntity();
        entity.setId(id);
        entity.setProjectId(7L);
        entity.setProjectCode("orders");
        entity.setKeySlug("orders-agent");
        entity.setName("Orders Agent");
        entity.setVisibility("PROJECT");
        entity.setEnabled(true);
        return entity;
    }
}
