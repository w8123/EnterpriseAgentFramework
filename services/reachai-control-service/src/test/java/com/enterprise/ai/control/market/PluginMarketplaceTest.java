package com.enterprise.ai.control.market;

import com.enterprise.ai.control.agentskill.AgentSkillPackageInspector;
import com.enterprise.ai.control.client.runtime.RuntimeSandboxAdminGateway;
import com.enterprise.ai.control.identity.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static com.enterprise.ai.control.market.PluginPackage.JSON;
import static com.enterprise.ai.control.market.PluginPackage.digest;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PluginMarketplaceTest {
    private static final String ID = "local.toolbox";
    private static final String CODE = "function main(x){return {result:x.count*2}}";
    private static final String BOX = """
            {"format":"reachai-plugin","apiVersion":1,"id":"local.toolbox","version":"1.10.0",
            "name":"件数","description":"装箱","contributes":[{"id":"boxes","title":"装箱","kind":"tool",
            "content":{"runtime":"javascript","output":"number","example":{"count":2},
            "code":"function main(x){return {result:x.count*2}}"}}]}
            """;
    private static final byte[] DATA = BOX.getBytes(UTF_8);
    private static final String SHA = digest(DATA);
    private static final PluginMarketplace.Selection SELECT = new PluginMarketplace.Selection(ID, SHA, "new");
    @TempDir Path dir;
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final PlatformAuthAuditService audit = mock(PlatformAuthAuditService.class);
    private final RuntimeSandboxAdminGateway gateway = mock(RuntimeSandboxAdminGateway.class);
    private final KeyPair keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    private final String pub = Base64.getEncoder().encodeToString(keys.getPublic().getEncoded());
    private final AtomicInteger calls = new AtomicInteger();

    PluginMarketplaceTest() throws Exception {}

    private PluginRegistry registry() {
        return new PluginRegistry(dir.toString(), audit, new AgentSkillPackageInspector(
                2000000, 2000000, 2000000, 100, 64L << 20, 256L << 20, 64L << 20, 8192));
    }

    private void login(String permission) {
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, new PlatformAuthenticatedSession(
                new PlatformPrincipal(5L, "admin", "测试"), "session", null, List.of(), List.of(permission),
                List.of(new PlatformPermissionGrant(permission, "GLOBAL", "*"))));
    }

    private byte[] catalog(long seconds, String version, String sha) throws Exception {
        byte[] payload = JSON.writeValueAsBytes(Map.of("format", "reachai-market-v1",
                "expiresAt", Instant.now().plusSeconds(seconds).toString(),
                "items", List.of(new PluginMarketplace.Entry(ID, "件数", "装箱", version, sha))));
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(keys.getPrivate());
        signer.update(payload);
        var encoder = Base64.getEncoder();
        return JSON.writeValueAsBytes(Map.of("payload", encoder.encodeToString(payload),
                "signature", encoder.encodeToString(signer.sign())));
    }

    private PluginController controller(byte[] index, byte[] artifact) {
        var market = new PluginMarketplace("https://market.test/releases", pub, (url, limit) -> {
            calls.incrementAndGet();
            if (url.toString().equals("https://market.test/releases/catalog.json")) return index;
            assertEquals("https://market.test/releases/" + SHA + ".json", url.toString());
            return artifact;
        });
        return new PluginController(registry(), new PlatformRequestAuthorization(
                new PlatformAuthorizationService(null, null, null, null)), market, gateway, audit);
    }

    @Test void signsBindsAndRechecksEachReleaseWithoutDowngrade() throws Exception {
        var api = controller(catalog(600, "1.10.0", SHA), DATA);
        login("platform:read");
        assertEquals("market.test", api.market(request).source());
        assertThrows(ResponseStatusException.class, () -> api.previewMarket(request, SELECT));
        assertThrows(ResponseStatusException.class, () -> api.installMarket(request, SELECT));
        assertEquals(1, calls.get());
        login("platform:admin");
        byte[] old = BOX.replace("1.10.0", "1.9.0").getBytes(UTF_8);
        var before = registry().install(old, digest(old), "new", null);
        var preview = api.previewMarket(request, SELECT);
        assertEquals(BOX, preview.source());
        assertEquals(before, preview.preview().current());
        assertThrows(ResponseStatusException.class, () -> api.installMarket(request, SELECT));
        var selection = new PluginMarketplace.Selection(ID, SHA, before.revision());
        assertThrows(ResponseStatusException.class, () -> controller(catalog(60, "1.10.1", "0".repeat(64)), DATA)
                .installMarket(request, selection));
        var installed = api.installMarket(request, selection);
        assertFalse(installed.enabled());
        assertEquals("1.9.0", installed.previousVersion());
        assertEquals(SHA, installed.manifest().sha256());
        assertThrows(ResponseStatusException.class, () -> api.previewMarket(request, SELECT));
        assertEquals(10, calls.get());
    }

    @Test void rejectsWrongOriginsTamperingExpirationAndMetadataMismatch() throws Exception {
        assertFalse(new PluginMarketplace("", "").list().configured());
        for (String address : List.of("http://remote", "https://user@example.test", "https://example.test/?arg=foo")) {
            assertThrows(ResponseStatusException.class, () -> new PluginMarketplace(address, pub,
                    (uri, limit) -> fail("no network")).list());
        }
        login("platform:admin");
        byte[] valid = catalog(600, "1.10.0", SHA);
        byte[] corrupt = valid.clone();
        corrupt[corrupt.length - 8] = (byte) (corrupt[corrupt.length - 8] == 'a' ? 'b' : 'a');
        for (var api : List.of(controller(corrupt, DATA), controller(catalog(-10, "1.10.0", SHA), DATA),
                controller(valid, (BOX + " ").getBytes(UTF_8)), controller(catalog(600, "2.0.0", SHA), DATA),
                controller(catalog(600, "1.10.0", "../../file"), DATA), controller(new byte[524289], DATA))) {
            assertThrows(ResponseStatusException.class, () -> api.installMarket(request, SELECT));
        }
        assertTrue(registry().list(true).isEmpty());
        verifyNoInteractions(gateway);
    }

    @Test void reviewAndPinnedEnabledVersionAreRequiredForToolExecution() throws Exception {
        var api = controller(catalog(600, "1.10.0", SHA), DATA);
        login("platform:admin");
        var first = api.installMarket(request, SELECT);
        var body = JSON.createObjectNode().put("revision", first.revision()).put("reviewed", true);
        var inputs = body.putObject("inputs").put("count", 73);
        assertThrows(ResponseStatusException.class, () -> api.runTool(request, ID, "boxes", body));
        var enabled = registry().update(ID, first.revision(), "ENABLE", null);
        assertThrows(ResponseStatusException.class, () -> api.runTool(request, ID, "boxes", body));
        body.put("revision", enabled.revision());
        login("platform:read");
        assertThrows(ResponseStatusException.class, () -> api.runTool(request, ID, "boxes", body));
        login("platform:admin");
        assertThrows(ResponseStatusException.class, () -> api.runTool(request, ID, "boxes", body.deepCopy().put("code", CODE)));
        assertThrows(ResponseStatusException.class, () -> api.runTool(request, ID, "boxes", body.deepCopy().put("reviewed", false)));
        inputs.put("count", "73");
        assertThrows(ResponseStatusException.class, () -> api.runTool(request, ID, "boxes", body));
        inputs.put("count", 73);
        verifyNoInteractions(gateway);
        var result = JSON.createObjectNode().put("result", 146);
        when(gateway.execute(RuntimeSandboxAdminGateway.Action.PLUGIN_TOOL_TEST, "5",
                Map.of("code", CODE, "inputs", inputs, "output", JSON.getNodeFactory().textNode("number")))).thenReturn(result);
        assertEquals(result, api.runTool(request, ID, "boxes", body));
        verify(audit).record(any(), eq("PLUGIN_TEST_SUCCEEDED"), eq("PLUGIN"), eq(ID),
                eq(Map.of("revision", enabled.revision(), "tool", "boxes", "entry", "boxes", "codeSha256", digest(CODE.getBytes(UTF_8)))));
        registry().update(ID, enabled.revision(), "DISABLE", null);
        assertThrows(ResponseStatusException.class, () -> api.runTool(request, ID, "boxes", body));
        verify(gateway, times(1)).execute(any(), anyString(), any());
    }

    @Test void rejectsUnboundedOrInvalidToolDefinitions() {
        for (String invalid : List.of(BOX.replace("javascript", "node"), BOX.replace("count", "password"),
                BOX.replace(CODE, "x".repeat(12001)), BOX.replace("number", "object"),
                BOX.replace("\"count\":2", "\"count\":[2]"), BOX.replace("\"code\":", "\"env\":{},\"code\":"))) {
            assertThrows(ResponseStatusException.class, () -> PluginPackage.parse(invalid.getBytes(UTF_8)));
        }
    }

    @Test void extensionsRequireLocalTargetsAndImmutableEnabledBindings() throws Exception {
        String source = BOX.replace("\"contributes\":[", """
            "contributes":[
            {"id":"page","kind":"page","title":"计算器","content":{"tool":"boxes","description":"装箱",
                "fields":{"count":"数量"},"resultLabel":"件数"}},
            {"id":"calc","kind":"agentTool","title":"计算","content":{"tool":"boxes","name":"plugin_count","description":"装箱"}},
            {"id":"incoming","kind":"messageEvent","title":"标签","content":{"on":"message.received","containsAny":["箱"],"tag":"装箱"}},
            """);
        for (String invalid : List.of(source.replace("\"tool\":\"boxes\"", "\"tool\":\"page\""),
                source.replace("plugin_count", "begin_final_answer"), source.replace("message.received", "other"),
                source.replace("\"count\":\"数量\"", "\"extra\":\"别的参数\""), source.replace("装箱\"", "装箱\" ,\"html\":\"forbidden\""))) {
            assertThrows(ResponseStatusException.class, () -> PluginPackage.parse(invalid.getBytes(UTF_8)));
        }
        byte[] bytes = source.getBytes(UTF_8);
        var store = registry();
        var item = store.install(bytes, digest(bytes), "new", null);
        var bindings = new AgentPluginCatalog(store);
        var verifier = new com.enterprise.ai.control.internalauth.ControlInternalServiceAuthVerifier(
                (caller, nonce, now, ttl, max) -> true, "test-secret-for-local-only-0000000000", "", 300, 600, 30, 1048576);
        var internal = new InternalAgentPluginController(verifier, bindings);
        assertThrows(ResponseStatusException.class, () -> internal.resolve(request, "[]".getBytes(UTF_8)));
        var refs = JSON.valueToTree(List.of(Map.of("pluginId", ID, "version", "1.10.0",
                "sha256", digest(bytes), "extensionId", "calc")));
        assertTrue(bindings.resolve(refs).isEmpty());
        var active = store.update(ID, item.revision(), "ENABLE", null);
        var api = controller(null, null);
        var run = JSON.createObjectNode().put("revision", active.revision());
        run.putObject("inputs").put("count", 5);
        login("agent:read");
        assertThrows(ResponseStatusException.class, () -> api.runPage(request, ID, "page", run));
        var projectActor = (PlatformAuthenticatedSession) request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
        Map<String, Object> changes = Map.of("configJson", "{\"pluginBindings\":" + refs + "}");
        bindings.validate(projectActor, changes);
        login("platform:read");
        var actor = (PlatformAuthenticatedSession) request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
        bindings.validate(actor, changes);
        assertThrows(ResponseStatusException.class, () -> bindings.validate(null, changes));
        assertEquals(CODE, bindings.resolve(refs).get(0).tool().get("code").asText());
        var tampered = refs.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) tampered.get(0)).put("code", "ignored");
        assertThrows(ResponseStatusException.class, () -> bindings.resolve(tampered));
        when(gateway.execute(any(), anyString(), any())).thenReturn(JSON.readTree("{\"result\":10}"));
        assertEquals(10, api.runPage(request, ID, "page", run).get("result").intValue());
        login("platform:admin");
        assertEquals(10, api.runPage(request, ID, "page", run).get("result").intValue());
        assertThrows(ResponseStatusException.class, () -> api.runPage(request, ID, "calc", run));
        store.update(ID, active.revision(), "DISABLE", null);
        assertThrows(ResponseStatusException.class, () -> bindings.validate(actor, changes));
        assertTrue(bindings.resolve(refs).isEmpty());
        assertThrows(ResponseStatusException.class, () -> api.runPage(request, ID, "page", run));
    }
}
