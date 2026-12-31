package com.enterprise.ai.runtime.workflow.node;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeWorkflowNodeCapabilityRegistryTest {

    private final RuntimeWorkflowNodeCapabilityRegistry registry = new RuntimeWorkflowNodeCapabilityRegistry();

    @Test
    void stablePhase1VariableNodesStayOpen() {
        for (String type : List.of(
                "VARIABLE_ASSIGN", "TEMPLATE", "VARIABLE_AGGREGATOR")) {
            RuntimeWorkflowNodeCapabilityDescriptor item = registry.find(type).orElseThrow();
            assertEquals(WorkflowNodeMaturity.STABLE, item.maturity());
            assertTrue(item.runtimeExecutable());
            assertTrue(item.publishable());
            assertTrue(item.studioEnabled());
            assertTrue(item.aiAuthoringEnabled());
        }
    }

    @Test
    void knowledgeAndHttpAreStableOpen() {
        for (String type : List.of("KNOWLEDGE_RETRIEVAL", "HTTP_REQUEST")) {
            RuntimeWorkflowNodeCapabilityDescriptor item = registry.find(type).orElseThrow();
            assertEquals(WorkflowNodeMaturity.STABLE, item.maturity());
            assertTrue(item.runtimeExecutable());
            assertTrue(item.publishable());
            assertTrue(item.studioEnabled());
            assertTrue(item.aiAuthoringEnabled());
        }
    }

    @Test
    void loopIsStableOpen() {
        RuntimeWorkflowNodeCapabilityDescriptor item = registry.find("LOOP").orElseThrow();
        assertEquals(WorkflowNodeMaturity.STABLE, item.maturity());
        assertTrue(item.runtimeExecutable());
        assertTrue(item.publishable());
        assertTrue(item.studioEnabled());
        assertTrue(item.aiAuthoringEnabled());
    }

    @Test
    void mcpCallIsStableOpenAndAnyPlannedNodesStayClosed() {
        RuntimeWorkflowNodeCapabilityDescriptor mcp = registry.find("MCP_CALL").orElseThrow();
        assertEquals(WorkflowNodeMaturity.STABLE, mcp.maturity());
        assertTrue(mcp.runtimeExecutable());
        assertTrue(mcp.publishable());
        assertTrue(mcp.studioEnabled());
        assertTrue(mcp.aiAuthoringEnabled());

        List<RuntimeWorkflowNodeCapabilityDescriptor> planned = registry.allCatalog().stream()
                .filter(item -> item.maturity() == WorkflowNodeMaturity.PLANNED)
                .toList();
        for (RuntimeWorkflowNodeCapabilityDescriptor item : planned) {
            assertFalse(item.runtimeExecutable(), item.type());
            assertFalse(item.publishable(), item.type());
            assertFalse(item.studioEnabled(), item.type());
            assertFalse(item.aiAuthoringEnabled(), item.type());
            assertTrue(item.unavailableReason() != null && !item.unavailableReason().isBlank(), item.type());
        }
    }

    @Test
    void interactionExposesEnabledVariantsAsStableAndKeepsClosedVariantsBlocked() {
        RuntimeWorkflowNodeCapabilityDescriptor item = registry.find("INTERACTION").orElseThrow();
        assertEquals(WorkflowNodeMaturity.STABLE, item.maturity());
        assertTrue(item.runtimeExecutable());
        assertFalse(item.publishable());
        assertTrue(item.studioEnabled());
        assertTrue(item.aiAuthoringEnabled());
        assertEquals(List.of("PRESENT_OUTPUT", "COLLECT_INPUT", "USER_CHOICE", "CONFIRM_ACTION", "REVIEW_EDIT"), item.enabledVariants());
        assertTrue(registry.isPublishable("INTERACTION", java.util.Map.of(
                "interactionType", "PRESENT_OUTPUT")));
        assertTrue(registry.isAiAuthoringEnabled("INTERACTION", java.util.Map.of(
                "interactionType", "present-output")));
        assertTrue(registry.isPublishable("INTERACTION", java.util.Map.of()));
        assertFalse(registry.isPublishable("INTERACTION", java.util.Map.of("mode", "PRESENT_OUTPUT")));
        assertFalse(registry.isAiAuthoringEnabled("INTERACTION", java.util.Map.of("type", "CONFIRM_ACTION")));
        assertTrue(registry.isPublishable("INTERACTION", java.util.Map.of("interactionType", " ")));
        assertTrue(registry.isPublishable("INTERACTION", java.util.Map.of(
                "interactionType", "COLLECT_INPUT")));
        assertTrue(registry.isAiAuthoringEnabled("INTERACTION", java.util.Map.of(
                "interactionType", "CONFIRM_ACTION")));
        assertTrue(registry.isPublishable("INTERACTION", java.util.Map.of(
                "interactionType", "REVIEW_EDIT")));
        assertTrue(registry.isAiAuthoringEnabled("INTERACTION", java.util.Map.of(
                "interactionType", "review-edit")));
        assertFalse(registry.isPublishable("INTERACTION", java.util.Map.of(
                "interactionType", "CUSTOM")));
        assertFalse(registry.isAiAuthoringEnabled("INTERACTION", java.util.Map.of(
                "interactionType", "CUSTOM")));
    }

    @Test
    void pageActionIsPublishableStable() {
        RuntimeWorkflowNodeCapabilityDescriptor item = registry.find("PAGE_ACTION").orElseThrow();
        assertEquals(WorkflowNodeMaturity.STABLE, item.maturity());
        assertTrue(item.runtimeExecutable());
        assertTrue(item.publishable());
        assertTrue(item.studioEnabled());
        assertTrue(item.aiAuthoringEnabled());
    }

    @Test
    void allStudioCatalogNodesAreStable() {
        List<RuntimeWorkflowNodeCapabilityDescriptor> studioNodes = registry.studioCatalog();
        assertEquals(26, studioNodes.size());
        for (RuntimeWorkflowNodeCapabilityDescriptor descriptor : studioNodes) {
            assertEquals(WorkflowNodeMaturity.STABLE, descriptor.maturity(),
                    "Expected STABLE maturity for studio node: " + descriptor.type());
        }
    }

    @Test
    void studioAndAiAuthoringCatalogsExcludeClosedNodes() {
        Set<String> studio = registry.studioCatalog().stream()
                .map(RuntimeWorkflowNodeCapabilityDescriptor::type)
                .collect(Collectors.toSet());
        Set<String> authoring = registry.aiAuthoringCatalog().stream()
                .map(RuntimeWorkflowNodeCapabilityDescriptor::type)
                .collect(Collectors.toSet());
        assertTrue(studio.contains("INTERACTION"));
        assertTrue(studio.contains("CODE"));
        assertTrue(studio.contains("SKILL"));
        assertTrue(studio.containsAll(java.util.Set.of("KNOWLEDGE_WRITE", "FILE_INPUT", "FILE_OUTPUT")));
        assertTrue(studio.contains("LOOP"));
        assertTrue(authoring.contains("INTERACTION"));
        assertTrue(authoring.contains("HUMAN_APPROVAL"));
        assertTrue(authoring.contains("LOOP"));
        assertTrue(studio.contains("PAGE_ACTION"));
        assertTrue(authoring.contains("PAGE_ACTION"));
        assertTrue(authoring.contains("LLM"));
        assertTrue(studio.contains("VARIABLE_ASSIGN"));
        assertTrue(studio.contains("TEMPLATE"));
        assertTrue(studio.contains("VARIABLE_AGGREGATOR"));
        assertTrue(studio.contains("KNOWLEDGE_RETRIEVAL"));
        assertTrue(studio.contains("HTTP_REQUEST"));
        assertTrue(studio.contains("PARALLEL"));
        assertTrue(studio.contains("LIST_OPERATOR"));
        assertTrue(studio.contains("SUB_WORKFLOW"));
        assertTrue(studio.contains("MCP_CALL"));
        assertEquals(26, studio.size());
    }

    @Test
    void aiMutationCannotAttestSkillOrPromoteCodeToSandbox() {
        assertFalse(registry.isAiAuthoringEnabled("SKILL", java.util.Map.of("skillSnapshot", java.util.Map.of())));
        assertFalse(registry.isAiAuthoringEnabled("CODE", java.util.Map.of("executionMode", "SANDBOX")));
        assertTrue(registry.isAiAuthoringEnabled("CODE", java.util.Map.of("executionMode", "LIGHT")));
    }

    @Test
    void findsByCanonicalTypeAndCanvasKindOnly() {
        assertEquals("TOOL", registry.find("tool").orElseThrow().type());
        assertEquals("SKILL", registry.find("skill").orElseThrow().type());
        assertEquals("INTENT_CLASSIFIER", registry.find("classifier").orElseThrow().type());
        assertEquals("PAGE_ACTION", registry.find("pageAction").orElseThrow().type());
        assertEquals("LOOP", registry.find("loop").orElseThrow().type());
        assertTrue(registry.find("ui_action").isEmpty());
        assertTrue(registry.find("form_input").isEmpty());
    }
}
