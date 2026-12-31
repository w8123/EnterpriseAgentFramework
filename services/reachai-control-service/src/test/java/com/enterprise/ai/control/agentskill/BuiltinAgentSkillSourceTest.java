package com.enterprise.ai.control.agentskill;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BuiltinAgentSkillSourceTest {
    private static final byte[] BINARY = {31, -117, 8, 0, 13, 10, -1, 0};

    @Test void runtimeTimezoneDoesNotChangePublishedPackageIdentity() throws IOException {
        var original = java.util.TimeZone.getDefault();
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
            byte[] canonical = packageWithText("name: example\n");
            for (String zone : java.util.List.of("Asia/Shanghai", "America/Los_Angeles", "Pacific/Auckland")) {
                java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(zone));
                assertArrayEquals(canonical, packageWithText("name: example\n"), zone);
            }
        } finally { java.util.TimeZone.setDefault(original); }
    }

    @Test
    void textCheckoutLineEndingsDoNotChangeBuiltinPackageIdentity() throws IOException {
        byte[] lf = packageWithText("name: example\nsecond: line\n");
        byte[] crlf = packageWithText("name: example\r\nsecond: line\r\n");

        assertArrayEquals(lf, crlf, "Windows and Unix checkouts must publish identical bytes for one version");
    }

    @Test
    void binaryResourcesRetainTheirExactBytes() throws IOException {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(packageWithText("line\r\n")))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (entry.getName().equals("reachai-onboarding/artifacts/payload.tgz")) {
                    assertArrayEquals(BINARY, zip.readAllBytes());
                    return;
                }
            }
        }
        throw new AssertionError("Binary fixture is missing from the archive");
    }

    @Test
    void firstRegistrationAndReadOnlyExampleMatchTheJavaStarter() throws IOException {
        String root = "/ai-assist/skills/reachai-onboarding/";
        try (var config = getClass().getResourceAsStream(root + "templates/application-reachai.yml");
             var example = getClass().getResourceAsStream(root + "templates/reach-capability-example.java")) {
            assertNotNull(config);
            assertNotNull(example);
            String template = new String(config.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(template.contains("enrollment-token: ${REACHAI_REGISTRY_ENROLLMENT_TOKEN:}"));
            assertTrue(template.contains("credential-store-path: ${REACHAI_REGISTRY_CREDENTIAL_STORE_PATH:}"));
            assertTrue(template.contains("app-key: ${REACHAI_REGISTRY_APP_KEY:}"));
            assertTrue(template.contains("app-secret: ${REACHAI_REGISTRY_APP_SECRET:}"));
            assertTrue(template.lines().anyMatch(line -> line.strip().equals("sync-on-startup: false")));
            String code = new String(example.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(code.contains("sideEffect = ReachSideEffectLevel.READ"));
            assertTrue(code.contains("businessIdentityRequired = true"));
        }
    }

    @Test
    void pythonWorkbenchWaitsForModuleSelectionBeforeEnablingCapabilities() throws IOException {
        try (var stream = getClass().getResourceAsStream(
                "/ai-assist/skills/reachai-onboarding/references/python-sdk-access.md")) {
            assertNotNull(stream);
            String guide = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            int firstMount = guide.indexOf("reach.mount(app, onboarding=True)");
            int selection = guide.indexOf("选择模块后");
            assertTrue(firstMount >= 0 && selection > firstMount);
            String registration = guide.substring(firstMount, selection);
            assertTrue(registration.contains("禁止调用 `reach.mark_empty_inventory_complete()`"));
            assertTrue(registration.contains("supportsTools=false"));
            assertTrue(registration.contains("不要触发 `SDK_SYNC`"));
            int declaration = guide.indexOf("@reach.capability(");
            int normalMount = guide.indexOf("reach.mount(app)");
            assertTrue(declaration > selection && normalMount > declaration);
            assertTrue(guide.indexOf("重启业务服务", normalMount) > normalMount);
        }
    }

    @Test
    void onboardingDefaultsToSystemOnlyAndLeavesResourceActionsInTheirOwnGuide() throws IOException {
        String root = "/ai-assist/skills/reachai-onboarding/";
        try (var skill = getClass().getResourceAsStream(root + "SKILL.md");
             var agent = getClass().getResourceAsStream(root + "agents/openai.yaml")) {
            assertNotNull(skill);
            assertNotNull(agent);
            String system = new String(skill.readAllBytes(), StandardCharsets.UTF_8);
            String defaults = new String(agent.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(system.contains("references/business-resource-onboarding.md"));
            assertTrue(system.contains("embedChat=true") && system.contains("CODE_READY") && system.contains("RUNTIME_READY"));
            assertTrue(defaults.contains("system access"));
            for (String resourceAction : java.util.List.of("reachai_onboarding_checkpoint",
                    "reachai_onboarding_modules_select", "reachai_business_system_sdk_sync_scan",
                    "reachai_project_semantics_upsert", "verificationKey=SDK_SYNC")) {
                assertTrue(!system.contains(resourceAction) && !defaults.contains(resourceAction), resourceAction);
            }
        }
    }

    @Test
    void onboardingSeparatesConversationChoicesFromPersonalApprovals() throws IOException {
        String root = "/ai-assist/skills/reachai-onboarding/";
        try (var skill = getClass().getResourceAsStream(root + "references/business-resource-onboarding.md");
             var rules = getClass().getResourceAsStream(root + "references/platform-apis.md")) {
            assertNotNull(skill);
            assertNotNull(rules);
            String guide = new String(skill.readAllBytes(), StandardCharsets.UTF_8);
            for (String field : java.util.List.of("business-semantics", "displayInventory", "preview=true",
                    "display-inventory.md", "reachai_business_system_sdk_sync_scan", "resources/onboarding",
                    "reachai_onboarding_checkpoint_report", "objects[].perspectives", "cards[].fieldSemantics",
                    "targetTermKey", "timeArg", "scopePath", "reasonPath", "ioContractHash", "metricKeys", "evidence",
                    "fieldSemantics[].object", "objectKeys", "metricObjectChecks", "FILLED", "VERIFY_SCOPE", "VERIFY_OBJECT"))
                assertTrue(guide.contains(field), field);
            assertTrue(guide.contains("reachai_onboarding_modules_select") && guide.contains("expectedRevision")
                    && guide.contains("selectedModuleKeys") && guide.contains("selectionConfirmed")
                    && guide.contains("resolution=\"PENDING\""));
            String protocol = new String(rules.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(protocol.contains("reachai_platform_approval_status")
                    && protocol.contains("reachai_platform_approval_group")
                    && protocol.contains("decision.reviewPath") && protocol.contains("approvedTool.name"));
        }
    }

    @Test
    void workflowExamplesUseOrderedLlmMessagesWithoutShadowPrompts() throws IOException {
        try (var stream = getClass().getResourceAsStream(
                "/ai-assist/skills/workflow-ai-coding/references/graphspec.md")) {
            assertNotNull(stream);
            String guide = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            var examples = java.util.regex.Pattern.compile("```json(.*?)```", java.util.regex.Pattern.DOTALL)
                    .matcher(guide);
            var mapper = new ObjectMapper();
            int checked = 0;
            while (examples.find()) {
                String json = examples.group(1);
                if (!json.contains("\"LLM\"")) continue;
                for (var node : mapper.readTree(json).findValues("node")) {
                    if (!"LLM".equals(node.path("type").asText())) continue;
                    JsonNode config = node.path("config");
                    for (String retired : java.util.List.of("prompt", "systemPrompt", "userPrompt", "options")) {
                        assertTrue(!config.has(retired), retired);
                    }
                    assertEquals("system", config.at("/messages/0/role").asText());
                    assertEquals("user", config.at("/messages/1/role").asText());
                    assertEquals("{{ input }}", config.at("/messages/1/content").asText());
                    checked++;
                }
            }
            assertTrue(checked >= 2, "Check both the single-node and full patch examples");
            assertTrue(guide.contains("route_timeout") && guide.contains("route:no_evidence"));
        }
    }

    @Test
    void workflowToolExampleUsesThePublishedReferenceContract() throws IOException {
        try (var stream = getClass().getResourceAsStream(
                "/ai-assist/skills/workflow-ai-coding/references/graphspec.md")) {
            assertNotNull(stream);
            String guide = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            int section = guide.indexOf("### TOOL");
            int start = guide.indexOf("```json", section);
            int end = guide.indexOf("```", start + 7);
            assertTrue(section >= 0 && start > section && end > start);
            var node = new ObjectMapper().readTree(guide.substring(start + 7, end)).path("node");
            assertEquals("TOOL", node.path("type").asText());
            assertEquals("TOOL", node.path("ref").path("kind").asText());
            assertEquals("<availableTools[0].qualifiedName>", node.path("ref").path("qualifiedName").asText());
            assertEquals(1, node.path("config").size());
            assertTrue(node.path("config").path("inputMapping").isObject());
        }
    }

    @Test
    void bundledBytesMatchTheirReleasedVersions() throws Exception {
        JsonNode releases;
        try (var stream = getClass().getResourceAsStream("/builtin-agent-skill-releases.json")) {
            assertNotNull(stream);
            releases = new ObjectMapper()
                    .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                    .readTree(stream);
        }
        BuiltinAgentSkillSource source = new BuiltinAgentSkillSource();
        var inspector = new AgentSkillPackageInspector(20 * 1024 * 1024L, 100 * 1024 * 1024L,
                20 * 1024 * 1024L, 1024,
                64L << 20, 256L << 20, 64L << 20, 8192);
        for (var descriptor : source.descriptors()) {
            String identity = descriptor.name() + "@" + descriptor.version();
            JsonNode release = releases.path(identity);
            var inspection = inspector.inspect(source.packageBytes(descriptor.name()));
            assertTrue(release.isObject(), () -> "Record a new release before publishing " + identity
                    + " sourceSha256=" + inspection.sourceSha256()
                    + " contentTreeSha256=" + inspection.contentTreeSha256());
            assertEquals(release.path("sourceSha256").asText(), inspection.sourceSha256(),
                    () -> "Builtin package bytes changed without a version bump: " + identity
                            + " contentTreeSha256=" + inspection.contentTreeSha256());
            assertEquals(release.path("contentTreeSha256").asText(), inspection.contentTreeSha256(), identity);
        }
    }

    private byte[] packageWithText(String text) throws IOException {
        PathMatchingResourcePatternResolver resolver = mock(PathMatchingResourcePatternResolver.class);
        when(resolver.getResources(anyString())).thenReturn(new Resource[] {
                resource("SKILL.md", text.getBytes(StandardCharsets.UTF_8)),
                resource("agents/openai.yaml", text.getBytes(StandardCharsets.UTF_8)),
                resource("scripts/install.ps1", text.getBytes(StandardCharsets.UTF_8)),
                resource("references/contract.json", text.getBytes(StandardCharsets.UTF_8)),
                resource("artifacts/payload.tgz", BINARY)
        });
        BuiltinAgentSkillSource source = new BuiltinAgentSkillSource();
        ReflectionTestUtils.setField(source, "resources", resolver);
        return source.packageBytes("reachai-onboarding");
    }

    private Resource resource(String path, byte[] bytes) {
        return new ByteArrayResource(bytes) {
            @Override
            public URI getURI() {
                return URI.create("file:/fixture/ai-assist/skills/reachai-onboarding/" + path);
            }
        };
    }
}
