package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.runtime.RuntimeSandboxAdminGateway;
import com.enterprise.ai.control.identity.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SandboxImageImportTest {
    private static final String REPO = "registry.example.org:5443/team/office";
    private static final String DIGEST = "sha256:" + "a".repeat(64);
    private static final String EXECUTABLE = ProcessHandle.current().info().command().orElseThrow();
    private final RuntimeSandboxAdminGateway gateway = mock(RuntimeSandboxAdminGateway.class);
    private final PlatformRequestAuthorization auth = new PlatformRequestAuthorization(
            new PlatformAuthorizationService(null, null, null, null));

    private MockHttpServletRequest request(String scope) {
        String admin = PlatformPermissions.PLATFORM_ADMIN;
        var request = new MockHttpServletRequest();
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE,
                new PlatformAuthenticatedSession(new PlatformPrincipal(42L, "alice", "Alice"), "id", null,
                        List.of(), List.of(admin), List.of(new PlatformPermissionGrant(admin, scope, "*"))));
        request.setContent(new byte[]{1, 2, 3});
        return request;
    }

    private void overview(String backend, String prefix) {
        when(gateway.execute(RuntimeSandboxAdminGateway.Action.OVERVIEW, "42", Map.of()))
                .thenReturn(new ObjectMapper().valueToTree(Map.of("backend", backend, "allowedImagePrefixes", List.of(prefix))));
    }

    @Test
    void checksAdminConfigurationAndRuntimeBeforeReadingTheBody() {
        var disabled = new SandboxImageImportController(auth, gateway, "", "");
        assertEquals(401, assertThrows(ResponseStatusException.class,
                () -> disabled.status(new MockHttpServletRequest())).getStatusCode().value());
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> disabled.importImage(request("PROJECT"))).getStatusCode().value());
        assertFalse(disabled.status(request("GLOBAL")).getData().enabled());
        verifyNoInteractions(gateway);
        var configured = new SandboxImageImportController(auth, gateway, REPO, EXECUTABLE);
        overview("sidecar", REPO);
        assertFalse(configured.status(request("GLOBAL")).getData().enabled());
        overview("opensandbox", "registry.example.org:5443/other/");
        assertFalse(configured.status(request("GLOBAL")).getData().enabled());
        overview("opensandbox", REPO);
        var ready = configured.status(request("GLOBAL")).getData();
        assertTrue(ready.enabled(), ready.reason());
        var empty = request("GLOBAL");
        empty.setContent(new byte[0]);
        assertEquals(400, assertThrows(ResponseStatusException.class,
                () -> configured.importImage(empty)).getStatusCode().value());
        var oversized = spy(request("GLOBAL"));
        doReturn(SandboxImageImportController.MAX_BYTES + 1).when(oversized).getContentLengthLong();
        assertEquals(413, assertThrows(ResponseStatusException.class,
                () -> configured.importImage(oversized)).getStatusCode().value());
    }

    @Test
    void usesOnlyServerChosenDestinationAndCleansUpOnInvalidDigestAndSuccess() {
        overview("opensandbox", "registry.example.org:5443/team/");
        var controller = new SandboxImageImportController(auth, gateway, REPO, EXECUTABLE) {
            Path dir;
            String digest = "invalid";
            @Override int runSkopeo(List<String> command, Path workDir) throws IOException {
                dir = workDir;
                assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(dir.resolve("image.tar")));
                assertEquals(List.of(EXECUTABLE, "copy", "--dest-tls-verify=true", "--digestfile", "digest",
                        "docker-archive:image.tar"), command.subList(0, 6));
                assertTrue(command.get(6).startsWith("docker://" + REPO + ":import-"));
                Files.writeString(dir.resolve("digest"), digest);
                return 0;
            }
        };
        assertEquals(502, assertThrows(ResponseStatusException.class,
                () -> controller.importImage(request("GLOBAL"))).getStatusCode().value());
        assertFalse(Files.exists(controller.dir));
        controller.digest = DIGEST;
        assertEquals(REPO + "@" + DIGEST, controller.importImage(request("GLOBAL")).getData().image());
        assertFalse(Files.exists(controller.dir));
    }

    @Test
    void classifiesSkopeoStderrFailureReasonsAndRedactsCredentials() throws Exception {
        Path temp = Files.createTempDirectory("skopeo-err-test-");
        try {
            Path errFile = temp.resolve("skopeo.err");
            Files.writeString(errFile, "time=\"...\" msg=\"https://user:secret123@registry.example.org/v2/: x509: certificate signed by unknown authority --dest-creds admin:topsecret\"");
            String sanitized = SandboxImageImportController.readSkopeoStderr(errFile);
            assertFalse(sanitized.contains("secret123"));
            assertFalse(sanitized.contains("topsecret"));
            assertTrue(SandboxImageImportController.classifySkopeoFailure(sanitized).contains("TLS 证书"));
            assertTrue(SandboxImageImportController.classifySkopeoFailure("unauthorized: authentication required").contains("鉴权"));
            assertTrue(SandboxImageImportController.classifySkopeoFailure("Error reading manifest.json: unexpected EOF").contains("单镜像"));
        } finally {
            Files.deleteIfExists(temp.resolve("skopeo.err"));
            Files.deleteIfExists(temp);
        }
    }
}
