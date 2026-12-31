package com.enterprise.ai.control.market;

import com.enterprise.ai.control.agentskill.AgentSkillPackageInspector;
import com.enterprise.ai.control.identity.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PluginRegistryTest {
    @TempDir Path root;
    private final PlatformAuthAuditService audit = mock(PlatformAuthAuditService.class);
    private static final String PACKAGE = """
            {"format":"reachai-plugin","apiVersion":1,"id":"local.sales","name":"销售助手",
            "description":"销售分析","version":"1.0.0","contributes":[
            {"kind":"mcp","id":"query","title":"订单查询","content":{"toolName":"order.query","arguments":["id"]}},
            {"kind":"skill","id":"help","title":"分析","content":{"SKILL.md":"---\\nname: helper\\ndescription: 说明\\n---\\n操作说明","scripts/a.js":"throw Error()"}},
            {"kind":"openapi","id":"api","title":"查询","content":{"openapi":"3.0.0","paths":{"/orders":{}}}}]}
            """;

    PluginRegistry registry() {
        return new PluginRegistry(root.toString(), audit, new AgentSkillPackageInspector(
                2000000, 2000000, 2000000, 100, 64L << 20, 256L << 20, 64L << 20, 8192));
    }

    @Test void restrictsDiskNamesToValidatedPluginIdsAndVersions() {
        var registry = registry();
        for (String id : List.of("sales", "local.sales/extra", "local.sales\\extra", "local..sales", "local.sales.")) {
            assertThrows(ResponseStatusException.class, () -> registry.dir(id));
        }
        for (String version : List.of("1.0", "01.0.0", "1.00.0", "1.0.01", "1.0.0/extra", "1.0.0\\extra", "1.0.0.json", "123456789.0.0")) {
            assertThrows(ResponseStatusException.class, () -> registry.packageFile("local.sales", version));
        }
        assertEquals(root.resolve("p-local.sales/v-1.0.0.json"), registry.packageFile("local.sales", "1.0.0"));
    }

    @Test void checksPackageWithoutLoadingCode() throws Exception {
        var info = registry().preview(PACKAGE.getBytes(UTF_8)).manifest();
        assertEquals("销售助手", info.name());
        assertTrue(info.extensions().get(1).scripts());
        assertEquals(0, root.toFile().list().length);
        assertThrows(ResponseStatusException.class, () ->
                registry().preview(PACKAGE.replace("name: helper", "fake: helper").getBytes(UTF_8)));
        for (var bad : List.of(PACKAGE.replace("scripts/a.js", "../bad.js"), PACKAGE.replace("local.sales", "../sales"),
                PACKAGE.replace("help", "query"), PACKAGE.replace("\"query\"", "\"__proto__\""),
                PACKAGE.replace("\"title\":\"分析\"", "\"title\":\"分析\",\"title\":\"x\""),
                PACKAGE.replace("\"mcp\"", "\"dsh\""), PACKAGE.replace("\"id\"]", "\"constructor\"]"),
                PACKAGE.replace("openapi\":\"3", "credentialRef\":\"3"), PACKAGE.replace("1.0.0", "01.0.0"),
                PACKAGE.replace("\"apiVersion\":1", "\"apiVersion\":2"), PACKAGE + "{}")) {
            assertThrows(ResponseStatusException.class, () -> PluginPackage.parse(bad.getBytes(UTF_8)), bad);
        }
        assertThrows(ResponseStatusException.class, () -> PluginPackage.parse(new byte[PluginPackage.MAX_BYTES + 1]));
    }

    @Test void installEnableUpgradeRollbackAndUninstallKeepIdentityAndArePinned() throws Exception {
        var registry = registry();
        byte[] v1 = PACKAGE.getBytes(UTF_8);
        String sha = registry.preview(v1).manifest().sha256();
        assertThrows(ResponseStatusException.class, () -> registry.install(v1, "bad", "new", null));
        var first = registry.install(v1, sha, "new", null);
        assertFalse(first.enabled());
        assertTrue(registry.list(false).isEmpty());
        assertEquals(first, registry().list(true).get(0));
        assertThrows(ResponseStatusException.class, () -> registry.contribution("local.sales", first.revision(), "help"));
        var active = registry.update("local.sales", first.revision(), "ENABLE", null);
        assertEquals(active, registry.install(v1, sha, active.revision(), null));
        assertTrue(registry.contribution("local.sales", active.revision(), "help").content().get("SKILL.md").asText().endsWith("操作说明"));
        assertThrows(ResponseStatusException.class, () -> registry.update("local.sales", first.revision(), "UNINSTALL", null));
        assertThrows(ResponseStatusException.class, () -> registry.preview(PACKAGE.replace("销售助手", "另一份").getBytes(UTF_8)));
        byte[] v2 = PACKAGE.replace("1.0.0", "1.0.1").getBytes(UTF_8);
        var upgraded = registry.install(v2, PluginPackage.digest(v2), active.revision(), null);
        assertFalse(upgraded.enabled());
        var reverted = registry.update("local.sales", upgraded.revision(), "ROLLBACK", null);
        assertEquals(first.manifest(), reverted.manifest());
        var restored = registry.update("local.sales", reverted.revision(), "ENABLE", null);
        assertThrows(ResponseStatusException.class, () -> registry.contribution("local.sales", active.revision(), "help"));
        var off = registry.update("local.sales", restored.revision(), "DISABLE", null);
        assertTrue(registry.list(false).isEmpty());
        registry.update("local.sales", off.revision(), "UNINSTALL", null);
        assertTrue(registry.list(true).isEmpty());
        assertThrows(ResponseStatusException.class, () -> registry.preview(PACKAGE.replace("销售助手", "另一份").getBytes(UTF_8)));
        verify(audit, times(7)).record(isNull(), anyString(), eq("PLUGIN"), eq("local.sales"), anyMap());
    }

    @Test void tamperedArtifactCannotBeEnabled() throws Exception {
        byte[] data = PACKAGE.getBytes(UTF_8);
        var first = registry().install(data, PluginPackage.digest(data), "new", null);
        Files.writeString(root.resolve("p-local.sales/v-1.0.0.json"), PACKAGE + " ");
        assertThrows(ResponseStatusException.class, () -> registry().update("local.sales", first.revision(), "ENABLE", null));
    }

    @Test void consoleRequiresGlobalPermissionAndOnlyAdminsCanChangeState() throws Exception {
        var request = new MockHttpServletRequest();
        var auth = new PlatformRequestAuthorization(new PlatformAuthorizationService(null, null, null, null));
        var controller = new PluginController(registry(), auth, new PluginMarketplace("", ""), null, audit);
        var file = new MockMultipartFile("file", PACKAGE.getBytes(UTF_8));
        assertThrows(ResponseStatusException.class, () -> controller.list(request));
        login(request, "platform:admin", "PROJECT");
        assertThrows(ResponseStatusException.class, () -> controller.preview(request, file));
        login(request, "platform:admin", "GLOBAL");
        var info = controller.preview(request, file);
        var installed = controller.install(request, file, info.manifest().sha256(), "new");
        assertEquals(1, controller.list(request).items().size());
        login(request, "platform:read", "GLOBAL");
        assertTrue(controller.list(request).items().isEmpty());
        assertThrows(ResponseStatusException.class, () -> controller.preview(request, file));
        login(request, "model:read", "PROJECT");
        assertThrows(ResponseStatusException.class, () -> controller.list(request));
        login(request, "platform:admin", "GLOBAL");
        var enabled = controller.update(request, "local.sales", new PluginController.Action(installed.revision(), "ENABLE")).getBody();
        assertNotNull(enabled);
        login(request, "agent:read", "PROJECT");
        var scopedCatalog = controller.list(request);
        assertFalse(scopedCatalog.canManage());
        assertEquals(1, scopedCatalog.items().size());
        for (var permission : List.of("agent:read", "workflow:read", "platform:read")) {
            login(request, permission, "PROJECT");
            assertEquals(1, controller.list(request).items().size());
            assertThrows(ResponseStatusException.class, () -> controller.market(request));
            assertThrows(ResponseStatusException.class,
                    () -> controller.contribution(request, "local.sales", "help", enabled.revision()));
            var denied = assertThrows(ResponseStatusException.class,
                    () -> controller.runPage(request, "local.sales", "desk", null));
            assertEquals(403, denied.getStatusCode().value());
        }
        login(request, "platform:read", "GLOBAL");
        assertNotNull(controller.contribution(request, "local.sales", "help", enabled.revision()));
        var obsolete = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode()
                .put("revision", enabled.revision()).put("reviewed", true);
        obsolete.putObject("inputs");
        var invalid = assertThrows(ResponseStatusException.class,
                () -> controller.runPage(request, "local.sales", "desk", obsolete));
        assertTrue(invalid.getReason().contains("reviewed"));
        assertEquals(List.of("platform:admin"), PlatformConsolePermissionPolicy.ruleFor("/api/plugins/install")
                .orElseThrow().requiredAnyOf("POST"));
    }

    private void login(MockHttpServletRequest request, String permission, String scope) {
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, new PlatformAuthenticatedSession(
                new PlatformPrincipal(1L, "admin", "测试"), "session", null, List.of(), List.of(permission),
                List.of(new PlatformPermissionGrant(permission, scope, "*"))));
    }
}
