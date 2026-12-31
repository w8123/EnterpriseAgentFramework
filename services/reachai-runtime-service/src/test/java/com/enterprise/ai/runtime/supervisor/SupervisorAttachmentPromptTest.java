package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.sandbox.OfficeWorkspaceStore;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Set;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SupervisorAttachmentPromptTest {
    @Test void distinguishesExistingBusinessReferencesFromNewOfficeUploads() {
        assertTrue(SupervisorAttachmentPrompt.instructions(Set.of()).isEmpty());
        String prompt = SupervisorAttachmentPrompt.instructions(Set.of(SupervisorAttachmentPrompt.NAME));
        assertTrue(prompt.contains("无需上传或分析文件"));
        assertTrue(prompt.contains("不得将推测的编码用于真实提交"));
        assertTrue(prompt.contains("Never request a local path"));
    }

    @Test void displayOnlyUsesHostPickerAndDoesNotCreateAnAgentInput() {
        var mapper = new ObjectMapper();
        var prompt = mapper.valueToTree(SupervisorAttachmentPrompt.notice(true));
        assertEquals("AGENT_DISPLAY", prompt.path("type").asText());
        assertFalse(prompt.path("behavior").path("blocking").asBoolean(true));
        assertEquals("session-upload", prompt.path("extension").path("officeAttachment").asText());
        var surface = prompt.at("/extension/a2ui/messages/0/createSurface");
        assertEquals(prompt.path("interactionId"), surface.path("surfaceId"));
        assertTrue(surface.path("dataModel").isEmpty());
        assertFalse(prompt.toString().contains("Button"));
        assertFalse(prompt.toString().contains("fileId"));
        var unavailable = mapper.valueToTree(SupervisorAttachmentPrompt.notice(false));
        assertFalse(unavailable.path("extension").has("officeAttachment"));
        assertTrue(unavailable.path("title").asText().contains("无法接收"));
    }

    @Test void aVisibleScriptGrantAndUsableWorkspaceAreBothRequired() {
        var executor = mock(SkillSandboxExecutor.class);
        when(executor.backendName()).thenReturn("SIDECAR");
        var toolbox = SandboxTestConsumer.toolbox(executor, new ObjectMapper(), 10);
        var tools = Set.of(SupervisorSkillScriptToolbox.CODE_TOOL_NAME);
        var config = new SupervisorSandboxConfig(true, "", true, false, false, true, false, false);
        var session = toolbox.new Session(Map.of(), config, "agent", true, null, null);
        assertFalse(session.acceptsUploads(tools));
        toolbox.setWorkspaceStore(mock(OfficeWorkspaceStore.class));
        assertTrue(session.acceptsUploads(tools));
        assertFalse(session.acceptsUploads(Set.of()));
        var denied = toolbox.new Session(Map.of(), SupervisorSandboxConfig.disabled(), "agent", true, null, null);
        assertFalse(denied.acceptsUploads(tools));
        when(executor.backendName()).thenReturn("DISABLED");
        assertFalse(session.acceptsUploads(tools));
    }
}
