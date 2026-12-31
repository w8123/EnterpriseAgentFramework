package com.enterprise.ai.control.aiassist;

import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.ArtifactEnvelope;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.TaskDescriptor;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.TaskTargetView;
import com.enterprise.ai.control.aicoding.provider.AiCodingContractResourceLoader;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.platform.PlatformEmbedE2eEvidenceService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProjectOnboardingTaskProviderTest {

    @Test
    void scopedConversationRequiresTheSameProjectAndUniqueCallbackInstance() {
        var json = new ObjectMapper();
        var evidence = mock(PlatformEmbedE2eEvidenceService.class);
        var provider = new ProjectOnboardingTaskProvider(mock(CapabilityProjectOnboardingClient.class),
                evidence, json, new AiCodingContractResourceLoader(json));
        var start = java.time.LocalDateTime.of(2026, 12, 26, 9, 0);
        var task = new TaskDescriptor("ait_test", 7L, "orders", "PROJECT_ONBOARDING",
                ProjectOnboardingTaskProvider.TASK_KIND, "v1", "CODEX", "接入", "验证",
                "READ_WRITE", "RUNNING", json.createObjectNode(), List.of(), start, start);
        var facts = new java.util.LinkedHashMap<String, Object>();
        facts.putAll(Map.of("projectCode", "orders", "projectId", 7, "instanceExists", true,
                "online", true, "instanceCount", 1, "latestInstanceStatus", "ONLINE", "latestInstanceId", "one"));
        facts.putAll(Map.of("sdkLanguage", "python", "sdkCallbackLanguage", "python", "sdkCallbackInstanceId", "one",
                "sdkCallbackSnapshotSyncId", "snap", "sdkCallbackStatus", "PASS", "sdkCallbackEvidence", "verified",
                "sdkCallbackVerifiedAt", "2026-12-26T09:01"));
        var passed = PlatformEmbedE2eEvidenceService.EmbedConversationEvidence.passed("ok", "SDK_INSTANCE");
        when(evidence.latestSuccessfulSdkConversation("orders", start, "python", "one")).thenReturn(passed);
        assertFalse(provider.conversationEvidence(task, start, "python", facts).passed());
        facts.put("onlineInstanceCount", 1);
        assertEquals(passed, provider.conversationEvidence(task, start, "python", facts));
        Map.of("projectId", 2, "projectCode", "foreign", "onlineInstanceCount", 2, "online", false,
                "sdkLanguage", "node", "latestInstanceId", "", "latestInstanceStatus", "OFFLINE")
                .forEach((key, value) -> {
                    var changed = new java.util.LinkedHashMap<>(facts);
                    changed.put(key, value);
                    assertEquals(false, provider.conversationEvidence(task, start, "python", changed).passed(), key);
                });
        verify(evidence).latestSuccessfulSdkConversation("orders", start, "python", "one");
        org.mockito.Mockito.verifyNoMoreInteractions(evidence);
        facts.keySet().removeIf(key -> key.startsWith("sdkCallback"));
        assertEquals(passed, provider.conversationEvidence(task, start, "python", facts));
        facts.put("onlineInstanceCount", 2); // multiple instances can share one callback target
        assertFalse(provider.conversationEvidence(task, start, "python", facts).passed());
    }

    @Test
    void callbackRequiresAnOnlineInstanceAndVerifiedLanguageBoundSnapshot() {
        for (String language : List.of("python", "node", "go", "php")) {
            Map<String, Object> facts = new java.util.LinkedHashMap<>();
            facts.put("instanceExists", true);
            facts.put("online", true);
            facts.put("instanceCount", 1);
            facts.put("latestInstanceStatus", "ONLINE");
            facts.put("latestInstanceId", "dev-1");
            facts.put("sdkLanguage", language);
            facts.put("sdkCallbackLanguage", language);
            facts.put("sdkCallbackInstanceId", "dev-1");
            facts.put("sdkCallbackSnapshotSyncId", "sync-1");
            facts.put("sdkCallbackStatus", "PASS");
            facts.put("sdkCallbackEvidence", "https://orders.example.com/reachai/registry/capabilities/sync");
            facts.put("sdkCallbackVerifiedAt", "2026-12-26T09:00");
            assertEquals(facts, ProjectOnboardingTaskProvider.factsForLanguage(language, facts));
            Map.of("online", false, "latestInstanceStatus", "STALE", "instanceCount", 2,
                    "sdkLanguage", "java", "sdkCallbackLanguage", "java", "sdkCallbackInstanceId", "dev-2",
                    "sdkCallbackSnapshotSyncId", "", "sdkCallbackVerifiedAt", "", "sdkCallbackStatus", "WARN")
                    .forEach((key, value) -> {
                        var changed = new java.util.LinkedHashMap<>(facts);
                        changed.put(key, value);
                        var scoped = ProjectOnboardingTaskProvider.factsForLanguage(language, changed);
                        assertEquals("WARN", scoped.get("sdkCallbackStatus"), key);
                        assertEquals(null, scoped.get("sdkCallbackVerifiedAt"), key);
                        assertEquals(null, scoped.get("sdkCallbackInstanceId"), key);
                    });
        }
    }

    @Test
    void goReadinessRejectsOtherLanguagesAndUnscopedEvidence() {
        for (String language : List.of("java", "csharp", "python", "node")) {
            var other = ProjectOnboardingTaskProvider.factsForLanguage("go", Map.of(
                    "sdkLanguage", language, "instanceExists", true, "online", true,
                    "sdkCallbackStatus", "PASS", "sdkCallbackEvidence", "other-language callback"));
            assertEquals(false, other.get("instanceExists"));
            assertEquals(false, other.get("online"));
            assertEquals("WARN", other.get("sdkCallbackStatus"));
            assertEquals(null, other.get("sdkCallbackEvidence"));
        }
        var same = ProjectOnboardingTaskProvider.factsForLanguage("go", Map.of(
                "sdkLanguage", "go", "instanceExists", true, "online", true));
        assertEquals(true, same.get("online"));
        assertEquals("WARN", same.get("sdkCallbackStatus"));
    }

    @Test
    void nodeReadinessRejectsOtherLanguagesAndUnscopedCallbackEvidence() {
        var other = ProjectOnboardingTaskProvider.factsForLanguage("node", Map.of(
                "sdkLanguage", "python", "instanceExists", true, "online", true,
                "sdkCallbackStatus", "PASS", "sdkCallbackEvidence", "old callback"));
        assertEquals(false, other.get("instanceExists"));
        assertEquals(false, other.get("online"));
        assertEquals("WARN", other.get("sdkCallbackStatus"));
        assertEquals(null, other.get("sdkCallbackEvidence"));
        var same = ProjectOnboardingTaskProvider.factsForLanguage("node", Map.of(
                "sdkLanguage", "node", "instanceExists", true, "online", true));
        assertEquals(true, same.get("online"));
        assertEquals("WARN", same.get("sdkCallbackStatus"));
    }

    @Test
    void pythonReadinessRejectsUnscopedOrOtherLanguageEvidence() {
        Map<String, Object> javaFacts = Map.of("sdkLanguage", "java", "instanceExists", true,
                "online", true, "sdkCallbackStatus", "PASS", "sdkCallbackEvidence", "old callback");
        var scoped = ProjectOnboardingTaskProvider.factsForLanguage("python", javaFacts);
        assertEquals(false, scoped.get("instanceExists"));
        assertEquals(false, scoped.get("online"));
        assertEquals("WARN", scoped.get("sdkCallbackStatus"));
        assertEquals(null, scoped.get("sdkCallbackEvidence"));
        var pythonFacts = ProjectOnboardingTaskProvider.factsForLanguage("python", Map.of(
                "sdkLanguage", "python", "instanceExists", true, "online", true));
        assertEquals(true, pythonFacts.get("online"));
        assertEquals("WARN", pythonFacts.get("sdkCallbackStatus"));
        assertEquals(javaFacts, ProjectOnboardingTaskProvider.factsForLanguage("java", javaFacts));
    }

    @Test
    void languageSelectionRequiresExplicitEvidenceAndPrioritizesTarget() {
        ObjectMapper json = new ObjectMapper();
        TaskTargetView target = new TaskTargetView(1L, "PROJECT", "orders", "PRIMARY", "READ_WRITE",
                json.createObjectNode().put("sdkLanguage", "csharp"));
        TaskDescriptor task = new TaskDescriptor("id", 7L, "orders", "PROJECT_ONBOARDING",
                "PROJECT_ONBOARDING", "v1", "CODEX", "title", "objective", "READ_WRITE", "READY",
                json.createObjectNode(), List.of(target), null, null);
        assertEquals("csharp", ProjectOnboardingTaskProvider.sdkLanguage(task, Map.of("sdkLanguage", "java")));
        assertEquals("csharp", ProjectOnboardingTaskProvider.sdkLanguage(null, Map.of("sdkLanguage", "csharp")));
        assertEquals("python", ProjectOnboardingTaskProvider.sdkLanguage(null, Map.of("sdkLanguage", "python")));
        assertEquals("go", ProjectOnboardingTaskProvider.sdkLanguage(null, Map.of("sdkLanguage", "go")));
        assertEquals("unknown", ProjectOnboardingTaskProvider.sdkLanguage(null, Map.of("sdkLanguage", "other")));
        assertEquals("java", ProjectOnboardingTaskProvider.sdkLanguage(null, Map.of("sdkLanguage", "Java")));
        assertEquals("unknown", ProjectOnboardingTaskProvider.sdkLanguage(null, null));
        assertEquals("unknown", ProjectOnboardingTaskProvider.sdkLanguage(null, Map.of()));
        assertEquals("unknown", ProjectOnboardingTaskProvider.sdkLanguage(null, Map.of("sdkLanguage", 1)));
    }

    @Test
    void javaAndCsharpRequireAnExplicitMatchingHeartbeat() {
        for (String selected : List.of("java", "csharp")) {
            for (String reported : List.of("", "unknown", "go")) {
                var facts = new java.util.LinkedHashMap<String, Object>();
                if (!reported.isEmpty()) facts.put("sdkLanguage", reported);
                facts.put("online", true);
                facts.put("instanceExists", true);
                facts.put("sdkCallbackStatus", "PASS");
                facts.put("sdkCallbackEvidence", "another instance");
                var scoped = ProjectOnboardingTaskProvider.factsForLanguage(selected, facts);
                assertEquals(false, scoped.get("online"));
                assertEquals(false, scoped.get("instanceExists"));
                assertEquals("WARN", scoped.get("sdkCallbackStatus"));
                assertFalse(scoped.containsKey("sdkCallbackEvidence"));
            }
        }
    }

    @Test
    void exposesSdkOwnedEmbedPageIdentityContract() {
        CapabilityProjectOnboardingClient client =
                mock(CapabilityProjectOnboardingClient.class);
        when(client.getOnboardingProjectById(7L)).thenReturn(Map.of(
                "id", 7L,
                "projectCode", "orders",
                "name", "Orders"));
        ObjectMapper objectMapper = new ObjectMapper();
        PlatformEmbedE2eEvidenceService e2eEvidenceService =
                mock(PlatformEmbedE2eEvidenceService.class);
        ProjectOnboardingTaskProvider provider =
                new ProjectOnboardingTaskProvider(
                        client,
                        e2eEvidenceService,
                        objectMapper,
                        new AiCodingContractResourceLoader(objectMapper));
        TaskDescriptor task = new TaskDescriptor(
                "ait_test",
                7L,
                "orders",
                "PROJECT_ONBOARDING",
                ProjectOnboardingTaskProvider.TASK_KIND,
                "v1",
                "TRAE",
                "接入 ReachAI",
                "完成项目接入",
                "READ_WRITE",
                "READY",
                objectMapper.createObjectNode(),
                List.of(new TaskTargetView(1L, "PROJECT", "orders", "PRIMARY", "READ_WRITE",
                        objectMapper.createObjectNode().put("embedChat", true))),
                null,
                null);

        JsonNode context = provider.buildContext(task);
        ((com.fasterxml.jackson.databind.node.ObjectNode) task.contextSnapshot()).setAll(
                (com.fasterxml.jackson.databind.node.ObjectNode) context);
        assertEquals("unknown", context.path("sdkLanguage").asText());
        assertTrue(context.at("/implementationGuidance/secretEnvironmentVariable").isNull());
        assertTrue(context.at("/implementationGuidance/secretSetupCommandTemplate").isNull());
        assertTrue(context.at("/scope/embedChat").asBoolean());
        assertFalse(context.toString().contains("businessSemantics"));
        assertFalse(context.toString().contains("BUSINESS_API"));
        assertFalse(context.toString().contains("SDK_SYNC"));
        assertEquals(5, context.path("canonicalSteps").size());
        assertEquals("STARTER", context.path("canonicalSteps").path(1).path("stepKey").asText());
        assertEquals("后端 SDK", context.path("canonicalSteps").path(1).path("title").asText());
        JsonNode contract = context
                .path("implementationGuidance")
                .path("embedPageIdentityContract");

        assertEquals(
                "@reachai/embed-chat tokenProvider context",
                contract.path("source").asText());
        assertEquals(
                List.of("pageKey", "pageInstanceId", "route", "origin"),
                objectMapper.convertValue(
                        contract.path("requiredFields"),
                        objectMapper.getTypeFactory()
                                .constructCollectionType(List.class, String.class)));
        assertEquals(
                "Never generate a replacement pageInstanceId in the browser token provider, business broker or platform client.",
                contract.path("fallbackRule").asText());
        assertEquals("基础接入验收", context.at("/canonicalSteps/4/title").asText());
        assertEquals(List.of("CODE_READY", "RUNTIME_READY", "E2E_READY"), provider.acceptanceReadinessKeys(task));

        JsonNode materialized = provider.materializeContext(
                task,
                context,
                "http://localhost:18603/");
        assertEquals(
                "http://localhost:18603/api/ai-assist/artifacts/java-sdk/"
                        + "reachai-capability-sdk/" + ControlJavaSdkArtifactSupport.VERSION + ".jar",
                materialized.path("sdkArtifacts")
                        .path(0)
                        .path("downloadUrl")
                        .asText());
        assertEquals(
                "http://localhost:18603/api/ai-assist/skills/"
                        + "reachai-onboarding/latest.zip",
                materialized.path("implementationGuidance")
                        .path("skillPackageUrl")
                        .asText());

        var requiredResources = provider.requiredResources(
                task,
                "http://localhost:18603/");
        assertEquals(1, requiredResources.size());
        assertEquals("reachai-onboarding-skill", requiredResources.get(0).id());
        assertEquals("reachai-onboarding/SKILL.md", requiredResources.get(0).entrypoint());
        assertEquals(true, requiredResources.get(0).requiredBeforeEditing());

        var verificationGuide = provider.verificationGuide(task);
        assertEquals(2, verificationGuide.size());
        assertEquals("OBSERVATION", verificationGuide.get(0).type());
        assertEquals("EMBED_CONVERSATION_E2E", verificationGuide.get(0).key());
        assertEquals("READINESS_GATE", verificationGuide.get(1).type());
        assertThrows(IllegalArgumentException.class, () -> provider.requestVerification(task, "SDK_SYNC"));
        verify(client, org.mockito.Mockito.never()).triggerSdkSync(7L);
    }

    @Test
    void rejectsSnapshotsWithoutExplicitScopeBeforeResumingOrCheckingReadiness() {
        var json = new ObjectMapper();
        var provider = new ProjectOnboardingTaskProvider(mock(CapabilityProjectOnboardingClient.class),
                mock(PlatformEmbedE2eEvidenceService.class), json, new AiCodingContractResourceLoader(json));
        var snapshot = json.createObjectNode();
        snapshot.putObject("implementationGuidance").put("businessSemantics", "old");
        snapshot.putObject("scope").putArray("requiredChecks").add("register business methods");
        var steps = snapshot.putArray("canonicalSteps");
        for (String key : List.of("PROJECT", "STARTER", "GATEWAY", "BUSINESS_API", "EMBED_TOKEN", "FINAL_CHECK")) {
            steps.addObject().put("stepKey", key);
        }
        var task = new TaskDescriptor("ait_old", 7L, "orders", "PROJECT_ONBOARDING",
                ProjectOnboardingTaskProvider.TASK_KIND, "v1", "CODEX", "接入", "验证",
                "READ_WRITE", "RUNNING", snapshot, List.of(), null, null);
        assertThrows(IllegalArgumentException.class, () -> provider.materializeContext(task, snapshot, ""));
        assertThrows(IllegalArgumentException.class, () -> provider.acceptanceReadinessKeys(task));
        snapshot.withObject("/scope").put("embedChat", true);
        assertThrows(IllegalArgumentException.class, () -> provider.verificationGuide(task));
    }

    @Test
    void systemOnlyScopeNeedsNoResourceOrAssistantAndRejectsLegacyReports() {
        var client = mock(CapabilityProjectOnboardingClient.class);
        var evidence = mock(PlatformEmbedE2eEvidenceService.class);
        var json = new ObjectMapper();
        var provider = new ProjectOnboardingTaskProvider(client, evidence, json, new AiCodingContractResourceLoader(json));
        var task = new TaskDescriptor("ait_test", 7L, "orders", "PROJECT_ONBOARDING",
                ProjectOnboardingTaskProvider.TASK_KIND, "v1", "CODEX", "接入", "验证",
                "READ_WRITE", "RUNNING", json.createObjectNode(), List.of(), null, null);
        when(client.getOnboardingProjectById(7L)).thenReturn(Map.of("id", 7L, "projectCode", "orders",
                "registryCredentialConfigured", true));
        when(client.getReadinessFacts(7L)).thenReturn(Map.of("online", true, "instanceExists", true));
        JsonNode context = provider.buildContext(task);
        ((com.fasterxml.jackson.databind.node.ObjectNode) task.contextSnapshot()).setAll(
                (com.fasterxml.jackson.databind.node.ObjectNode) context);
        assertFalse(context.at("/scope/embedChat").asBoolean());
        assertTrue(context.at("/implementationGuidance/projectCopilotProvisioning").isMissingNode());
        assertTrue(provider.verificationGuide(task).isEmpty());
        assertEquals(List.of("CODE_READY", "RUNTIME_READY"), provider.acceptanceReadinessKeys(task));
        assertEquals(provider.acceptanceReadinessKeys(task), provider.readiness(task).stream().map(item -> item.key()).toList());

        var report = provider.contract().example().deepCopy();
        var envelope = new ArtifactEnvelope(null, null, null, null, report);
        assertEquals(5, report.path("steps").size());
        provider.applyArtifact(task, envelope);
        var steps = (com.fasterxml.jackson.databind.node.ArrayNode) report.path("steps");
        steps.add(json.createObjectNode().put("stepKey", "BUSINESS_API").put("status", "SKIPPED").put("message", "legacy"));
        assertThrows(IllegalArgumentException.class, () -> provider.applyArtifact(task, envelope));
        steps.remove(0);
        assertThrows(IllegalArgumentException.class, () -> provider.applyArtifact(task, envelope));
        org.mockito.Mockito.verifyNoInteractions(evidence);
        verify(client, org.mockito.Mockito.never()).triggerSdkSync(7L);
    }
}
