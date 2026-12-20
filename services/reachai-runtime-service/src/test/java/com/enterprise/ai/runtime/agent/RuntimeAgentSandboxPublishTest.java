package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.runtime.sandbox.SandboxAdminException;
import com.enterprise.ai.runtime.sandbox.SandboxConsumerService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeAgentSandboxPublishTest {
    private final RuntimeAgentSkillBindingMapper skills = mock(RuntimeAgentSkillBindingMapper.class);
    private final SandboxConsumerService sandbox = mock(SandboxConsumerService.class);
    private final RuntimeAgentConfigVersionEntity config = new RuntimeAgentConfigVersionEntity();
    private final RuntimeAgentConfigService service = new RuntimeAgentConfigService(
            null, null, skills, null, null, null, new ObjectMapper());

    RuntimeAgentSandboxPublishTest() {
        service.setSandboxConsumer(sandbox);
        config.setAgentId("reports");
        config.setId(32L);
    }

    @Test
    void disabledAndLegacyConfigsDoNotRequireWorker() {
        service.verifySandbox(config);
        config.setConfigJson("{\"sandbox\":{\"enabled\":false}}");
        service.verifySandbox(config);
        verifyNoInteractions(sandbox, skills);
    }

    @Test
    void publicationChecksLanguagesAndActualPackageDependencies() {
        config.setConfigJson("""
                {"sandbox":{"enabled":true,"python":true,"javascript":true,"environmentId":"office"}}
                """);
        var binding = new RuntimeAgentSkillBindingEntity();
        binding.setEnabled(true);
        binding.setScriptPolicy("SANDBOX_REVIEWED");
        binding.setPublisher("acme");
        binding.setStandardName("sales");
        binding.setPackageManifestJson("""
                {"files":[{"kind":"SCRIPT","path":"scripts/report.py"}],"sandbox":{"required":["pandas"]}}
                """);
        when(skills.selectList(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class))).thenReturn(List.of(binding));
        when(sandbox.verify("acme/sales", "office", "python", List.of("pandas")))
                .thenThrow(SandboxAdminException.badRequest("缺少 pandas"));
        var error = assertThrows(SandboxAdminException.class, () -> service.verifySandbox(config));
        assertTrue(error.getMessage().contains("pandas"));
        verify(sandbox).verifyCode("agent/reports", "office", "python");
        verify(sandbox).verifyCode("agent/reports", "office", "node");
    }
}
