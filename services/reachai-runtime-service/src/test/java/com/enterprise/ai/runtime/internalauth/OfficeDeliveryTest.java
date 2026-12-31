package com.enterprise.ai.runtime.internalauth;

import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.enterprise.ai.control.platform.PlatformEmbedChatEventService;
import com.enterprise.ai.control.platform.PlatformEmbedOfficeController;
import com.enterprise.ai.control.platform.PlatformEmbedSessionEntity;
import com.enterprise.ai.control.platform.PlatformEmbedSessionService;
import com.enterprise.ai.control.platform.PlatformEmbedTokenClaims;
import com.enterprise.ai.control.platform.PlatformEmbedTokenService;
import com.enterprise.ai.control.runtime.RuntimeOfficeGateway;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.sandbox.OfficeReports;
import com.enterprise.ai.runtime.sandbox.OfficeReportRenderer;
import com.enterprise.ai.runtime.sandbox.OfficeWorkspaceStore;
import com.enterprise.ai.runtime.sandbox.RuntimeOfficeController;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class OfficeDeliveryTest {
    @Test
    void signedUploadDownloadAndClearAcrossServices(@TempDir Path root) throws Exception {
        String secret = UUID.randomUUID().toString();
        var properties = new InternalServiceAuthProperties(secret, "", 300, 600, 1000, 1024 * 1024, new org.springframework.mock.env.MockEnvironment());
        var filter = new InternalServiceAuthFilter(new InternalServiceAuthVerifier(properties,
                new InMemoryInternalAuthNonceStore()), properties);
        var store = new OfficeWorkspaceStore(new ObjectMapper(), root.toString(), "local", java.util.Optional.empty());
        var executor = mock(SkillSandboxExecutor.class);
        when(executor.available()).thenReturn(true);
        when(executor.backendName()).thenReturn("SIDECAR");
        var runtime = MockMvcBuilders.standaloneSetup(new RuntimeOfficeController(store, executor))
                .addFilters(filter).build();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/runtime/office-files", exchange -> {
            try (exchange) {
                var request = post(exchange.getRequestURI()).content(exchange.getRequestBody().readAllBytes());
                exchange.getRequestHeaders().forEach((name, values) -> request.header(name, values.toArray()));
                var response = runtime.perform(request).andReturn().getResponse();
                byte[] body = response.getContentAsByteArray();
                exchange.sendResponseHeaders(response.getStatus(), body.length);
                exchange.getResponseBody().write(body);
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
        });
        server.start();
        try {
            var gateway = new RuntimeOfficeGateway("http://127.0.0.1:" + server.getAddress().getPort(),
                    new InternalServiceAuthSigner(secret));
            var tokens = mock(PlatformEmbedTokenService.class);
            var sessions = mock(PlatformEmbedSessionService.class);
            var events = mock(PlatformEmbedChatEventService.class);
            var claims = mock(PlatformEmbedTokenClaims.class);
            when(tokens.verify("employee")).thenReturn(claims);
            var session = new PlatformEmbedSessionEntity();
            session.setSessionId("chat");
            session.setTenantId("tenant");
            session.setProjectCode("erp");
            session.setAgentId("reports");
            session.setExternalUserId("employee");
            when(sessions.requireActiveSession("chat", claims)).thenReturn(session);
            when(events.currentEpochForTransfer(session)).thenReturn(7L);
            var controller = new PlatformEmbedOfficeController(tokens, sessions, events, gateway);
            String bearer = "Bearer employee";
            assertEquals(401, controller.listFiles("chat", null).getStatusCode().value());
            byte[] payload = new byte[1024 * 1024 + 1];
            payload[0] = 42;
            var file = new MockMultipartFile("file", "部门.csv", "text/csv", payload);
            var result = controller.uploadFile("chat", file, bearer);
            assertEquals(200, result.getStatusCode().value());
            String id = result.getBody().getData().get("id").asText();
            var list = controller.listFiles("chat", bearer).getBody().getData();
            assertEquals(id, list.get(0).get("id").asText());
            assertFalse(list.toString().contains("contentBase64"));
            var response = controller.downloadFile("chat", id, bearer);
            assertEquals("部门.csv", response.getHeaders().getContentDisposition().getFilename());
            assertArrayEquals(payload, response.getBody());
            var share = controller.share("chat", id, new PlatformEmbedOfficeController.ShareRequest("colleague"), bearer);
            assertEquals(200, share.getStatusCode().value());
            assertTrue(controller.box("chat", "inbox", bearer).getBody().getData().isEmpty());
            assertTrue(controller.deleteFile("chat", id, bearer).getBody().getData());
            session.setExternalUserId("colleague");
            var inbox = controller.box("chat", "inbox", bearer).getBody().getData();
            assertEquals(1, inbox.size());
            var sharedId = inbox.get(0).get("id").asText();
            var received = controller.receive("chat", "inbox", sharedId, bearer).getBody().getData();
            assertEquals(200, controller.dismiss("chat", "inbox", sharedId, bearer).getStatusCode().value());
            assertTrue(controller.box("chat", "inbox", bearer).getBody().getData().isEmpty());
            assertEquals(200, controller.downloadFile("chat", received.get("id").asText(), bearer).getStatusCode().value());
            session.setExternalUserId("employee");
            var owner = WorkflowExecutionIdentity.fromAutomationEmployee(
                    "tenant", 1L, "erp", "employee", List.of());
            var reportScope = OfficeReports.scope(owner);
            var report = OfficeReportRenderer.render(
                    new ObjectMapper(), "weekly.txt", "本周销售额 1200 元");
            String reportId = store.publish(reportScope, List.of(report), "workflow", "run-weekly",
                    List.of()).get(0).id();
            session.setExternalUserId("colleague");
            assertTrue(controller.box("chat", "reports", bearer).getBody().getData().isEmpty());
            session.setExternalUserId("employee");
            var reports = controller.box("chat", "reports", bearer).getBody().getData();
            assertEquals(reportId, reports.get(0).get("id").asText());
            var localReport = controller.receive("chat", "reports", reportId, bearer).getBody().getData();
            assertEquals(200, controller.dismiss("chat", "reports", reportId, bearer).getStatusCode().value());
            var downloaded = controller.downloadFile("chat", localReport.get("id").asText(), bearer);
            assertEquals("本周销售额 1200 元", new String(downloaded.getBody(), StandardCharsets.UTF_8));
            var second = controller.uploadFile("chat", file, bearer);
            String secondId = second.getBody().getData().get("id").asText();
            when(events.currentEpochForTransfer(session)).thenReturn(8L);
            assertTrue(controller.listFiles("chat", bearer).getBody().getData().isEmpty());
            assertEquals(400, controller.downloadFile("chat", secondId, bearer).getStatusCode().value());
        } finally {
            server.stop(0);
        }
    }
}
