package com.enterprise.ai.control.aicoding.onboarding;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class OnboardingModuleReferencesTest {
    @Test
    void openingReferencesSurviveIncrementalReportsAndCannotBeGuessedFromLegacyIds() {
        var checkpoints = mock(ProjectOnboardingCheckpointMapper.class);
        var service = new OnboardingModuleReferences(checkpoints, new ObjectMapper());
        String key = "m_" + "a".repeat(32);
        assertFalse(service.isOpen(8, "shop", key));
        var row = new ProjectOnboardingCheckpointEntity();
        row.setProjectCode("shop");
        row.setProjectId(8L);
        row.setStage("RETROFITTING");
        when(checkpoints.selectOne(any())).thenReturn(row);
        row.setCheckpointJson("""
                {"modules":[{"moduleKey":"%s","status":"OPENED"}]}
                """.formatted(key));
        assertFalse(service.isOpen(8, "shop", key));
        row.setCheckpointJson("""
                {"modules":[{"moduleKey":"orders","status":"OPENED","formalModuleKey":"%s"}]}
                """.formatted(key));
        assertTrue(service.isOpen(8, "shop", key));
        assertFalse(service.isOpen(8, "shop", "m_" + "b".repeat(32)));
        assertThrows(IllegalStateException.class, () -> service.isOpen(8, "other", key));
        row.setCheckpointJson("invalid");
        assertThrows(IllegalStateException.class, () -> service.isOpen(8, "shop", key));
        row.setCheckpointJson("{\"modules\":[{\"formalModuleKey\":{}}]}");
        assertThrows(IllegalStateException.class, () -> service.isOpen(8, "shop", key));
    }
}
