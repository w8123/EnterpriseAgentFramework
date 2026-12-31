package com.enterprise.ai.control.mcp.api.protocol;

import com.enterprise.ai.control.identity.PlatformAiApprovalService.ApprovalView;
import com.enterprise.ai.control.identity.PlatformAiManagedCardService.Status;
import com.enterprise.ai.control.mcp.application.protocol.McpProtocolApplicationService.McpToolCallResult;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class McpApprovalAppTest {
    @Test void managedCardRefusesAnUnboundTaskOrUnsafeConsoleLink() {
        String task = "ait_" + "1".repeat(24), execution = "mex_" + "2".repeat(32);
        var app = new McpApprovalApp("https://reach.example", "https://cards.example");
        for (Status invalid : List.of(
                new Status(20L, task, execution, null, "RUNNING", null, "orders"),
                new Status(19L, task + "0", execution, null, "RUNNING", null, "orders"),
                new Status(19L, task, "not-an-execution", null, "RUNNING", null, "orders"),
                new Status(19L, task, execution, null, "RUNNING", null, "../other"))) {
            assertThrows(McpDomainException.class, () -> app.managedResult(19L, task, invalid));
        }
        assertThrows(McpDomainException.class, () -> new McpApprovalApp("", "").managedTaskId(Map.of("taskId", task)));
    }

    @Test @EnabledIfSystemProperty(named = "reachai.review.browser", matches = "true")
    void managedCardBrowserChecksConfirmationAndIsolationWithInterceptedHttp() throws Exception {
        var script = Path.of("..", "..", "scripts", "evaluation", "test-managed-review-card.mjs").toAbsolutePath().normalize();
        var process = new ProcessBuilder("node", script.toString()).redirectErrorStream(true).start();
        if (!process.waitFor(90, TimeUnit.SECONDS)) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            fail("Managed approval browser fixture timed out");
        }
        assertEquals(0, process.exitValue(), new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
    }

    @Test void cardNavigationIncludesOnlyPendingGroupMembersAndNeverOffersAnApprovalOperation() {
        var app = new McpApprovalApp("https://reach.example", "https://card.example");
        var decision = Map.of("kind", "PLATFORM_APPROVAL", "reviewPath", "/me/work", "requiresOwner", true);
        var pending = new ApprovalView(UUID.randomUUID().toString(), 19L, "CAPABILITY_CHANGE_REVIEW", "CAPABILITY_CHANGE:a:1",
                null, "PENDING", null, null, null, null, null, null, null);
        var done = new ApprovalView(UUID.randomUUID().toString(), 19L, "CAPABILITY_CHANGE_REVIEW", "CAPABILITY_CHANGE:a:2",
                null, "REJECTED", null, null, null, null, null, null, null);
        var result = new McpToolCallResult(true, Map.of("decision",decision,
                "items",List.of(Map.of("data",done),Map.of("data",pending))),null,null,null);
        assertSame(result, new McpApprovalApp("", "").present(result,false));
        var shown = (Map<?,?>)app.present(result,false).output().get("decision");
        assertEquals(Map.of("tool","reachai_review","arguments",Map.of("approvalIds",List.of(pending.id()))),shown.get("card"));
        assertFalse(shown.containsKey("submit"));
        assertEquals(decision,app.present(result,true).output().get("decision"));
        var unsupported = new ApprovalView(UUID.randomUUID().toString(), 19L, "ACCOUNT_CHANGE", "ACCOUNT:1",
                null, "PENDING", null, null, null, null, null, null, null);
        for (Object data : List.of(unsupported,done,Map.of("id",pending.id(),"status","PENDING"))) {
            var other = new McpToolCallResult(true, Map.of("decision",decision,"data",data),null,null,null);
            assertSame(other, app.present(other,false));
        }
    }

    @Test void disabledByDefaultAndInvalidConfigurationNeverWidensAccess() {
        var off = new McpApprovalApp("", "");
        assertFalse(off.enabled());
        assertNull(off.origin());
        assertFalse(off.allowsOrigin("https://chat.example"));
        assertThrows(McpDomainException.class, () -> off.resourceResult("resources/list", Map.of()));
        for (String base : List.of("", "http://reach.example", "http://localhost.example", "http://127.0.0.1.example",
                "http://127.0.0.1@other.example/", "https://user:pwd@reach.example", "https://reach.example:0",
                "https://reach.example:65536", "https://reach.example:", "https://reach.example/?redirect",
                "https://reach.example/#anything", "https://reach.example//foo", "https://reach.example/../other",
                "https://reach.example/a/./b", "https://reach.example/a/%2e%2e/b", "https://reach.example/</script>",
                "https://reach.example/\r\nInjected:1", "file:///tmp/test", "null", "//reach.example")) {
            assertThrows(IllegalArgumentException.class, () -> new McpApprovalApp(base, "https://chat.example"), base);
        }
        for (String trusted : List.of("", "null", "*", "https://*.example", "https://chat.example/path",
                "https://chat.example/", "https://chat.example, ", "http://chat.example", "https://user@chat.example",
                "https://chat.example?x", "https://chat.example#x", "https://chat.example,null")) {
            assertThrows(IllegalArgumentException.class, () -> new McpApprovalApp("https://reach.example", trusted), trusted);
        }
    }

    @Test void resourceUsesOnlyConfiguredBaseAndOriginsMatchExactly() {
        var app = new McpApprovalApp("HTTPS://Reach.Example:443/reverse/proxy/",
                "https://Chat.Example:443, http://127.0.0.1:5201, http://[::1]:8080");
        assertTrue(app.enabled());
        assertEquals("https://reach.example", app.origin());
        assertTrue(app.allowsOrigin("https://chat.example"));
        assertTrue(app.allowsOrigin("http://127.0.0.1:5201"));
        assertTrue(app.allowsOrigin("http://[::1]:8080"));
        assertFalse(app.allowsOrigin(null));
        for (String value : List.of("null", "https://reach.example", "http://chat.example", "https://chat.example/",
                "https://chat.example.evil.test", "https://chat.example:8443", "http://localhost:5201")) {
            assertFalse(app.allowsOrigin(value), value);
        }
        var document = new ObjectMapper().valueToTree(app.resourceResult("resources/read",
                Map.of("uri", McpApprovalApp.URI_NAME))).at("/contents/0");
        assertEquals("text/html;profile=mcp-app", document.path("mimeType").asText());
        assertEquals("https://reach.example", document.at("/_meta/ui/csp/connectDomains/0").asText());
        assertTrue(document.at("/_meta/ui/csp/resourceDomains").isArray());
        assertTrue(document.at("/_meta/ui/csp/resourceDomains").isEmpty());
        String html = document.path("text").asText();
        assertTrue(html.contains("\"https://reach.example/reverse/proxy\""));
        assertFalse(html.contains("__REACHAI_REVIEW_BASE__"));
        assertFalse(html.contains("__REACHAI_REVIEW_ORIGINS__"));
        assertTrue(html.contains("[\"http://127.0.0.1:5201\",\"http://[::1]:8080\",\"https://chat.example\"]"));
    }

    @Test void cardAcceptsOnlyOneToTwentyDistinctCanonicalApprovalIds() {
        var app = new McpApprovalApp("http://localhost:5200", "https://chat.example");
        var ids = IntStream.range(0, 21).mapToObj(i -> UUID.randomUUID().toString()).toList();
        String first = ids.get(0);
        assertEquals(Map.of("tool", "reachai_platform_approval_status", "arguments", Map.of("approvalId", first)),
                app.readArguments(Map.of("approvalIds", List.of(first))));
        assertEquals(Map.of("tool", "reachai_platform_approval_group", "arguments", Map.of("approvalIds", ids.subList(0, 20))),
                app.readArguments(Map.of("approvalIds", ids.subList(0, 20))));
        for (Object invalid : List.of(ids, List.of(), List.of(first, first), first, List.of("0-0-0-0-0"),
                List.of(1), List.of(first + " "), List.of("AAAAAAAA-0000-0000-0000-000000000000"))) {
            assertThrows(McpDomainException.class, () -> app.readArguments(Map.of("approvalIds", invalid)));
        }
        for (String injected : List.of("stage", "tool", "approve", "owner", "connectionId", "arguments", "waitSeconds")) {
            assertThrows(McpDomainException.class, () -> app.readArguments(Map.of("approvalIds", List.of(first), injected, true)));
        }
    }
}
