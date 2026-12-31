package com.enterprise.ai.control.prompt;

import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.prompt.ControlPromptRegistryService.PublishPromptCommand;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IndependentPromptControllerTest {
    private final ObjectMapper json = new ObjectMapper();
    private final ControlPromptTemplateMapper templates = mock(ControlPromptTemplateMapper.class);
    private final ControlPromptVersionMapper versions = mock(ControlPromptVersionMapper.class);
    private final ResourceAccessService resources = mock(ResourceAccessService.class);
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final PlatformAuthenticatedSession session = new PlatformAuthenticatedSession(
            new PlatformPrincipal(1L, "editor", "Editor"), "s", null, List.of(), List.of(), List.of());
    private final List<ControlPromptTemplateEntity> saved = new ArrayList<>();
    private final List<ControlPromptVersionEntity> contents = new ArrayList<>();
    private IndependentPromptController controller;

    @BeforeEach
    void setup() {
        var auth = mock(PlatformRequestAuthorization.class);
        when(auth.requireAuthenticated(request)).thenReturn(session);
        var registry = new ControlPromptRegistryService(templates, versions, json);
        controller = new IndependentPromptController(registry, auth, resources, mock(PlatformAuthAuditService.class));
        when(templates.insert(any(ControlPromptTemplateEntity.class))).thenAnswer(call -> {
            ControlPromptTemplateEntity entity = call.getArgument(0);
            entity.setId(1L + saved.size());
            saved.add(entity);
            return 1;
        });
        when(versions.insert(any(ControlPromptVersionEntity.class))).thenAnswer(call -> {
            contents.add(call.getArgument(0));
            return 1;
        });
    }

    private PublishPromptCommand command(String project, String key, String text) {
        return new PublishPromptCommand(null, project, key, "Team", null, null, text,
                null, null, null, null, null, null, List.of("production"));
    }

    @Test
    void sameKeyCreatesDistinctStableIdsAndFollowingVersionsKeepOriginalIdentity() {
        when(resources.canCreate(session, "PROMPT")).thenReturn(true);
        var first = controller.create(request, command(null, "rules", "one")).getData();
        var other = controller.create(request, command(null, "rules", "two")).getData();
        assertNotEquals(first.templateId(), other.templateId());
        verify(resources).register(session, "PROMPT", "1");
        verify(resources).register(session, "PROMPT", "2");
        assertNull(saved.get(0).getProjectCode());
        assertEquals("INDEPENDENT", saved.get(0).getResourceMode());
        assertEquals("rules", json.valueToTree(first).path("promptKey").asText());
        assertEquals(1L, json.valueToTree(first).path("templateId").asLong());

        when(resources.allows(session, "PROMPT", "1", "WRITE")).thenReturn(true);
        assertThrows(ResponseStatusException.class, () -> controller.publish(request, 1, command(null, "rules", "new")));
        when(resources.allows(session, "PROMPT", "1", "PUBLISH")).thenReturn(true);
        when(templates.selectOne(any())).thenReturn(saved.get(0));
        when(templates.updateById(any(ControlPromptTemplateEntity.class))).thenReturn(1);
        assertThrows(ResponseStatusException.class, () -> controller.publish(request, 1, command(null, "other", "bad")));
        var next = controller.publish(request, 1, command(null, "rules", "new")).getData();
        assertEquals(2, next.view().version());
        assertEquals(List.of(1L, 2L, 1L), contents.stream().map(ControlPromptVersionEntity::getTemplateId).toList());
    }

    @Test
    void noGrantNoProjectFallbackAndNoRegistrationAfterFailedVersionWrite() {
        when(resources.actionsById(session, "PROMPT")).thenReturn(java.util.Map.of("1", Set.of("USE")));
        assertTrue(controller.list(request).getData().isEmpty());
        assertThrows(ResponseStatusException.class, () -> controller.get(request, 1, null, null));
        assertThrows(ResponseStatusException.class, () -> controller.create(request, command(null, "rules", "demo")));
        when(resources.canCreate(session, "PROMPT")).thenReturn(true);
        assertThrows(ResponseStatusException.class, () -> controller.create(request, command("orders", "rules", "demo")));
        verifyNoInteractions(templates, versions);
        doReturn(0).when(versions).insert(any(ControlPromptVersionEntity.class));
        assertThrows(IllegalStateException.class, () -> controller.create(request, command(null, "rules", "demo")));
        verify(resources, never()).register(any(), any(), any());
    }
}
