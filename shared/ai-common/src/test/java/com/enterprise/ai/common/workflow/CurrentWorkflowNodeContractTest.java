package com.enterprise.ai.common.workflow;

import com.enterprise.ai.common.resources.SdkWorkflowResourceAccess;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CurrentWorkflowNodeContractTest {
    @Test void modelAccessDependsOnFlatGraphSpecFields() {
        var mapper = new ObjectMapper();
        for (var row : new String[][]{
                {"SKILL", "skillConfig", "mode", "AI"},
                {"INTENT_CLASSIFIER", "classifierConfig", "strategy", "HYBRID"}}) {
            var fields = mapper.createObjectNode().put(row[2], row[3]);
            assertTrue(SdkWorkflowResourceAccess.requiresModel(row[0], fields));
            assertFalse(SdkWorkflowResourceAccess.requiresModel(row[0], mapper.createObjectNode().set(row[1], fields)));
        }
    }

    @Test void extractionRequiresAnExplicitCanonicalModeWithoutInferringModelAccess() {
        var mapper = new ObjectMapper();
        var config = mapper.createObjectNode().put("instruction", "test").put("modelInstanceId", "fixture");
        assertThrows(IllegalArgumentException.class, () -> SdkWorkflowResourceAccess.requiresModel("PARAMETER_EXTRACT", config));
        assertThrows(IllegalArgumentException.class, () -> SdkWorkflowResourceAccess.requiresModel("PARAMETER_EXTRACT", null));
        assertTrue(SdkWorkflowResourceAccess.requiresModel("PARAMETER_EXTRACT", config.put("extractMode", "llm")));
        assertFalse(SdkWorkflowResourceAccess.requiresModel("PARAMETER_EXTRACT", config.put("extractMode", "expression")));
        for (String invalid : new String[]{"", "LLM", " llm ", "EXPRESSION", "unknown"}) {
            assertThrows(IllegalArgumentException.class, () -> SdkWorkflowResourceAccess.requiresModel(
                    "PARAMETER_EXTRACT", config.put("extractMode", invalid)));
        }
        assertThrows(IllegalArgumentException.class, () -> SdkWorkflowResourceAccess.requiresModel(
                "PARAMETER_EXTRACT", config.putNull("extractMode")));
        assertThrows(IllegalArgumentException.class, () -> SdkWorkflowResourceAccess.requiresModel(
                "PARAMETER_EXTRACT", config.put("extractMode", false)));
    }

    @Test void extractionRejectsRetiredFieldsEvenAlongsideAValidMode() {
        var mapper = new ObjectMapper();
        var legacy = mapper.createObjectNode().put("mode", "llm");
        assertThrows(IllegalArgumentException.class, () -> SdkWorkflowResourceAccess.requiresModel("PARAMETER_EXTRACT", legacy));
        assertThrows(IllegalArgumentException.class, () -> SdkWorkflowResourceAccess.requiresModel(
                "PARAMETER_EXTRACT", legacy.put("extractMode", "expression")));
        for (String alias : new String[]{"mode", "input", "parameters", "parameterConfig"}) {
            var mixed = mapper.createObjectNode().put("extractMode", "llm").putNull(alias);
            assertThrows(IllegalArgumentException.class, () -> SdkWorkflowResourceAccess.requiresModel("PARAMETER_EXTRACT", mixed));
        }
        var nested = mapper.createObjectNode();
        nested.putObject("parameterConfig").put("extractMode", "llm");
        assertThrows(IllegalArgumentException.class, () -> SdkWorkflowResourceAccess.requiresModel("PARAMETER_EXTRACT", nested));
        assertTrue(SdkWorkflowResourceAccess.requiresModel("SKILL", mapper.createObjectNode().put("mode", "AI")));
    }

    @Test void nestedCopiesCannotSupplyOrOverrideAnExecutionMode() {
        assertThrows(IllegalArgumentException.class, () -> WorkflowSandboxNodeContract.effectiveSkillConfig(
                Map.of("mode", "AI", "skillConfig", Map.of("mode", "SCRIPT"))));
        assertThrows(IllegalArgumentException.class, () -> WorkflowSandboxNodeContract.isCodeSandboxMode(
                Map.of("codeConfig", Map.of("executionMode", "SANDBOX"))));
        assertTrue(WorkflowSandboxNodeContract.isCodeSandboxMode(Map.of("executionMode", "SANDBOX")));
        assertEquals(Map.of("skillConfig", Map.of("name", "fixture")), WorkflowSandboxNodeContract.stripUntrustedClientFields(
                Map.of("skillSnapshot", "untrusted", "skillConfig", Map.of("scriptApproved", true, "name", "fixture"))));
    }
}
