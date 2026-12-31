package com.enterprise.ai.control.market;

import com.enterprise.ai.control.agentskill.AgentSkillPackageInspector;
import com.enterprise.ai.control.client.runtime.RuntimeSandboxAdminGateway;
import com.enterprise.ai.control.identity.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static com.enterprise.ai.control.market.PluginPackage.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PluginStudioControllerTest {
    private static final String ID = "local.freight";
    private static final String V = "1.0.0";
    private static final String SOURCE = """
            {"format":"reachai-plugin","apiVersion":1,"id":"local.freight","version":"1.0.0",
            "name":"运费","description":"吨数","contributes":[{"id":"quote","title":"报价","kind":"tool",
            "content":{"runtime":"javascript","output":"number","example":{"units":2},
            "code":"function main(x){return {result:x.units*2}}"}}]}
            """;
    private static final String SHA = digest(SOURCE.getBytes(UTF_8));
    private final PlatformAuthAuditService audit = mock(PlatformAuthAuditService.class);
    private final RuntimeSandboxAdminGateway sandbox = mock(RuntimeSandboxAdminGateway.class);
    private final MockHttpServletRequest author = login(10L, "platform:read", "platform:write");
    private final MockHttpServletRequest reader = login(11L, "platform:read");
    private final MockHttpServletRequest admin = login(12L, "platform:admin");
    private final MockMultipartFile file = new MockMultipartFile("file", SOURCE.getBytes(UTF_8));
    private final PluginRegistry registry;
    private final PluginStudioController studio;

    PluginStudioControllerTest(@TempDir Path directory) {
        registry = new PluginRegistry(directory.toString(), audit, new AgentSkillPackageInspector(
                2000000, 2000000, 2000000, 100, 64L << 20, 256L << 20, 64L << 20, 8192));
        studio = new PluginStudioController(registry, new PluginReleases(registry, audit),
                new PlatformRequestAuthorization(new PlatformAuthorizationService(null, null, null, null)), sandbox, audit);
    }

    private MockHttpServletRequest login(long id, String... permissions) {
        var request = new MockHttpServletRequest();
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, new PlatformAuthenticatedSession(
                new PlatformPrincipal(id, "test", "用户"), "fixture", null, List.of(), List.of(permissions),
                Arrays.stream(permissions).map(p -> new PlatformPermissionGrant(p, "GLOBAL", "*")).toList()));
        return request;
    }

    private PluginReleases.Decision decide(PluginReleases.Entry item, String action, boolean reviewed) {
        return new PluginReleases.Decision(item.revision(), item.sha256(), action, reviewed, "核对完成");
    }

    private boolean acceptsPost(MockHttpServletRequest request, String path) {
        var session = (PlatformAuthenticatedSession) request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
        var rule = PlatformConsolePermissionPolicy.ruleFor(path).orElseThrow();
        return PlatformConsolePermissionPolicy.admits(rule, "POST", path, session);
    }

    @Test void consoleAllowsDraftPostsWithoutGrantingInstallationOrReview() {
        assertTrue(acceptsPost(reader, "/api/plugins/studio/check"));
        assertTrue(acceptsPost(reader, "/api/plugins/local.freight/pages/desk/run"));
        for (var path : List.of("/api/plugins/studio/test", "/api/plugins/studio/submit")) {
            assertTrue(acceptsPost(author, path));
            assertFalse(acceptsPost(reader, path));
        }
        for (var path : List.of("/api/plugins/studio/releases/local.freight/1.0.0/review",
                "/api/plugins/install", "/api/plugins/local.freight/tools/quote/run")) {
            assertFalse(acceptsPost(author, path));
            assertTrue(acceptsPost(admin, path));
        }
        var scoped = new MockHttpServletRequest();
        scoped.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, new PlatformAuthenticatedSession(
                new PlatformPrincipal(13L, "dev", "项目开发者"), "fixture", null, List.of(),
                List.of("platform:read", "platform:write"), List.of(
                new PlatformPermissionGrant("platform:read", "GLOBAL", "*"),
                new PlatformPermissionGrant("platform:write", "PROJECT", "local"))));
        assertThrows(ResponseStatusException.class, () -> studio.submit(scoped, file, SHA));
        assertThrows(ResponseStatusException.class, () -> studio.test(scoped, file, SHA, "quote", "{}", true));
        verifyNoInteractions(sandbox);
    }

    @Test void checksInputsAndNeverInstallsForDraftDebugging() throws Exception {
        assertEquals(SHA, studio.inspect(reader, file).sha256());
        assertThrows(ResponseStatusException.class, () -> studio.inspect(new MockHttpServletRequest(), file));
        assertThrows(ResponseStatusException.class, () -> studio.test(reader, file, SHA, "quote", "{}", true));
        assertThrows(ResponseStatusException.class, () -> studio.test(author, file, SHA, "quote", "{\"units\":3}", false));
        assertThrows(ResponseStatusException.class, () -> studio.test(author, file, "old", "quote", "{\"units\":3}", true));
        for (var raw : List.of("{}", "{\"units\":1,\"units\":2}", "{\"units\":\"3\"}", "{\"units\":1,\"code\":0}")) {
            assertThrows(ResponseStatusException.class, () -> studio.test(author, file, SHA, "quote", raw, true));
        }
        verifyNoInteractions(sandbox);
        when(sandbox.execute(eq(RuntimeSandboxAdminGateway.Action.PLUGIN_DRAFT_TEST), eq("10"), any()))
                .thenReturn(JSON.readTree("{\"result\":6}"));
        assertEquals(6, studio.test(author, file, SHA, "quote", "{\"units\":3}", true).get("result").asInt());
        assertTrue(registry.list(true).isEmpty());
        assertTrue(studio.list(author).items().isEmpty());
    }

    @Test void authorSubmissionReviewPublicationAndInstallationAreSeparate() throws Exception {
        assertThrows(ResponseStatusException.class, () -> studio.submit(reader, file, SHA));
        assertThrows(ResponseStatusException.class, () -> studio.submit(author, file, "wrong"));
        var draft = studio.submit(author, file, SHA);
        assertEquals(draft, studio.submit(author, file, SHA));
        assertEquals(1, studio.list(author).items().size());
        assertTrue(studio.list(reader).items().isEmpty());
        assertThrows(ResponseStatusException.class, () -> studio.source(reader, ID, V, draft.revision()));
        assertEquals(SOURCE, studio.source(admin, ID, V, draft.revision()).getBody().get("source"));
        assertThrows(ResponseStatusException.class, () -> studio.review(author, ID, V, decide(draft, "PUBLISH", true)));
        assertThrows(ResponseStatusException.class, () -> studio.review(admin, ID, V, decide(draft, "PUBLISH", false)));
        assertThrows(ResponseStatusException.class, () -> studio.review(admin, ID, V,
                new PluginReleases.Decision(draft.revision(), "wrong", "PUBLISH", true, "")));
        var live = studio.review(admin, ID, V, decide(draft, "PUBLISH", true));
        assertEquals(PluginReleases.Status.PUBLISHED, live.status());
        assertThrows(ResponseStatusException.class, () -> studio.review(admin, ID, V, decide(draft, "REJECT", true)));
        assertEquals(live, studio.list(reader).items().get(0));
        assertEquals(SOURCE, studio.source(reader, ID, V, live.revision()).getBody().get("source"));
        assertTrue(registry.list(true).isEmpty());
        assertThrows(ResponseStatusException.class, () -> registry.preview((SOURCE + " ").getBytes(UTF_8)));
        var installed = registry.install(file.getBytes(), SHA, "new", null);
        assertFalse(installed.enabled());
        var enabled = registry.update(ID, installed.revision(), "ENABLE", null);
        studio.review(admin, ID, V, decide(live, "WITHDRAW", true));
        assertTrue(studio.list(reader).items().isEmpty());
        assertEquals(enabled, registry.list(false).get(0));
    }

    @Test void resubmissionInvalidatesOldReviewAndRejectsChangedBytes() throws Exception {
        var old = studio.submit(author, file, SHA);
        studio.review(admin, ID, V, decide(old, "REJECT", true));
        var updated = new MockMultipartFile("file", (SOURCE + " ").getBytes(UTF_8));
        var next = studio.submit(author, updated, digest(updated.getBytes()));
        assertNotEquals(old.revision(), next.revision());
        assertThrows(ResponseStatusException.class, () -> studio.review(admin, ID, V, decide(old, "PUBLISH", true)));
        Files.writeString(registry.dir(ID).resolve("candidate-" + next.sha256() + ".json"), SOURCE);
        assertThrows(ResponseStatusException.class, () -> studio.review(admin, ID, V, decide(next, "PUBLISH", true)));
        assertTrue(registry.list(true).isEmpty());
    }
}
