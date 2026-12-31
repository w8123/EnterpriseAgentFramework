package com.enterprise.ai.agent.registry;

import com.enterprise.ai.reach.sdk.auth.ReachAiProjectRequestHeaders;
import com.enterprise.ai.reach.sdk.auth.ReachAiProjectRequestSigner;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RegistryProjectRequestVerificationServiceTest {

    @Test
    void sdkRegistrySignaturesAreBoundToTheirProjectAndAssetKind() {
        var mapper = mock(RegistryCredentialMapper.class);
        var nonces = mock(RegistryProjectRequestNonceStore.class);
        when(mapper.selectOne(any())).thenReturn(credential());
        when(nonces.tryConsume(any(), any(), any(), anyLong(), anyLong(), anyInt())).thenReturn(true);
        var verifier = new RegistryProjectRequestVerificationService(mapper, nonces, 300, 600, 1000);
        String agents = "/api/registry/projects/orders/agents/sync";
        String graphs = "/api/registry/projects/orders/agent-graphs/sync";
        var signed = ReachAiProjectRequestSigner.sign("rak_orders", "ras_orders", "orders", "POST", agents, new byte[0]);
        assertEquals("orders", verifier.verify(request(signed, "POST", agents)).projectCode());
        assertThrows(IllegalArgumentException.class, () -> verifier.verify(request(signed, "POST", graphs)));
        assertThrows(IllegalArgumentException.class, () -> verifier.verify(request(signed, "POST", agents.replace("orders", "other"))));
        var graphSignature = ReachAiProjectRequestSigner.sign("rak_orders", "ras_orders", "orders", "POST", graphs, new byte[0]);
        assertEquals("orders", verifier.verify(request(graphSignature, "POST", graphs)).projectCode());
    }

    @Test
    void verifiesBodyBoundSessionRevocationAndRejectsCopiedExchangeSignature() {
        RegistryCredentialMapper mapper = mock(RegistryCredentialMapper.class);
        RegistryProjectRequestNonceStore nonces = mock(RegistryProjectRequestNonceStore.class);
        when(mapper.selectOne(any())).thenReturn(credential());
        when(nonces.tryConsume(any(), any(), any(), anyLong(), anyLong(), anyInt())).thenReturn(true);
        var service = new RegistryProjectRequestVerificationService(mapper, nonces, 300, 600, 1000);
        String path = "/api/embed/token/business-session/revoke";
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        var signature = ReachAiProjectRequestSigner.sign("rak_orders", "ras_orders", "orders", "POST", path, body);
        assertEquals(3L, service.verify(request(signature, "POST", path)).credentialId());
        assertThrows(IllegalArgumentException.class,
                () -> service.verify(request(signature, "POST", "/api/embed/token/exchange")));
    }

    private static final String PATH =
            "/api/knowledge-ingress/projects/orders/biz-index/orders_idx/batch";

    @Test
    void resourceSignaturesCannotCrossProjectOrOperation() {
        RegistryCredentialMapper mapper = mock(RegistryCredentialMapper.class);
        RegistryProjectRequestNonceStore nonces = mock(RegistryProjectRequestNonceStore.class);
        when(mapper.selectOne(any())).thenReturn(credential());
        when(nonces.tryConsume(any(), any(), any(), anyLong(), anyLong(), anyInt())).thenReturn(true);
        var service = new RegistryProjectRequestVerificationService(mapper, nonces, 300, 600, 1000);
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        java.util.List<String> resourcePaths = java.util.List.of(
                "/api/project-resources/orders/model/capabilities",
                "/api/project-resources/orders/model/files",
                "/api/project-resources/orders/model/media",
                "/api/project-resources/orders/model/generate",
                "/api/project-resources/orders/model/chat",
                "/api/project-resources/orders/model/chat/stream",
                "/api/project-resources/orders/model/embed",
                "/api/project-resources/orders/model/rerank",
                "/api/project-resources/orders/knowledge/search",
                "/api/project-resources/orders/prompts/get",
                "/api/project-resources/orders/prompts/render",
                "/api/project-resources/orders/store/put",
                "/api/project-resources/orders/store/get",
                "/api/project-resources/orders/store/delete",
                "/api/project-resources/orders/store/search",
                "/api/project-resources/orders/store/namespaces");
        for (int i = 0; i < resourcePaths.size(); i++) {
            String path = resourcePaths.get(i);
            String otherOperation = resourcePaths.get((i + 1) % resourcePaths.size());
            var signed = ReachAiProjectRequestSigner.sign("rak_orders", "ras_orders", "orders", "POST", path, body);
            assertEquals(3L, service.verify(request(signed, "POST", path)).credentialId());
            assertThrows(IllegalArgumentException.class,
                    () -> service.verify(request(signed, "GET", path)));
            assertThrows(IllegalArgumentException.class,
                    () -> service.verify(request(signed, "POST", otherOperation)));
            assertThrows(IllegalArgumentException.class,
                    () -> service.verify(request(signed, "POST", path.replace("/orders/", "/finance/"))));
        }
        for (String disallowed : java.util.List.of(
                "/api/project-resources/orders/unknown",
                "/api/project-resources/orders/model/unknown",
                "/api/project-resources/orders/prompts/delete",
                "/api/project-resources/orders/store/clear")) {
            var signed = ReachAiProjectRequestSigner.sign("rak_orders", "ras_orders", "orders", "POST", disallowed, body);
            assertThrows(IllegalArgumentException.class,
                    () -> service.verify(request(signed, "POST", disallowed)));
        }
    }

    @Test
    void verifiesBodyBoundCredentialAndConsumesNonce() {
        RegistryCredentialMapper mapper = mock(RegistryCredentialMapper.class);
        RegistryProjectRequestNonceStore nonceStore = mock(RegistryProjectRequestNonceStore.class);
        when(mapper.selectOne(any())).thenReturn(credential());
        when(nonceStore.tryConsume(any(), any(), any(), anyLong(), anyLong(), anyInt()))
                .thenReturn(true);
        RegistryProjectRequestVerificationService service = new RegistryProjectRequestVerificationService(
                mapper, nonceStore, 300, 600, 1000);
        byte[] body = "{\"items\":[]}".getBytes(StandardCharsets.UTF_8);
        ReachAiProjectRequestHeaders signed = ReachAiProjectRequestSigner.sign(
                "rak_orders", "ras_orders", "orders", "POST", PATH, body);

        var verified = service.verify(request(signed, "POST", PATH));

        assertEquals(9L, verified.projectId());
        assertEquals(3L, verified.credentialId());
        assertEquals("orders", verified.projectCode());
    }

    @Test
    void verifiesActivityIngressOnlyForItsOwnProjectAndPost() {
        RegistryCredentialMapper mapper = mock(RegistryCredentialMapper.class);
        RegistryProjectRequestNonceStore nonceStore = mock(RegistryProjectRequestNonceStore.class);
        when(mapper.selectOne(any())).thenReturn(credential());
        when(nonceStore.tryConsume(any(), any(), any(), anyLong(), anyLong(), anyInt()))
                .thenReturn(true);
        RegistryProjectRequestVerificationService service = new RegistryProjectRequestVerificationService(
                mapper, nonceStore, 300, 600, 1000);
        String path = "/api/activity-ingress/projects/orders/events";
        byte[] body = "{\"events\":[]}".getBytes(StandardCharsets.UTF_8);
        ReachAiProjectRequestHeaders signed = ReachAiProjectRequestSigner.sign(
                "rak_orders", "ras_orders", "orders", "POST", path, body);

        assertEquals(3L, service.verify(request(signed, "POST", path)).credentialId());
        assertThrows(IllegalArgumentException.class,
                () -> service.verify(request(signed, "DELETE", path)));
        assertThrows(IllegalArgumentException.class,
                () -> service.verify(request(signed, "POST", "/api/activity-ingress/projects/other/events")));
    }

    @Test
    void verifiesEmbedExchangeAndRejectsReplayAndChangedBodyDigest() {
        RegistryCredentialMapper mapper = mock(RegistryCredentialMapper.class);
        RegistryProjectRequestNonceStore nonceStore = mock(RegistryProjectRequestNonceStore.class);
        when(mapper.selectOne(any())).thenReturn(credential());
        when(nonceStore.tryConsume(any(), any(), any(), anyLong(), anyLong(), anyInt()))
                .thenReturn(true, false);
        RegistryProjectRequestVerificationService service = new RegistryProjectRequestVerificationService(
                mapper, nonceStore, 300, 600, 1000);
        String path = "/api/embed/token/exchange";
        ReachAiProjectRequestHeaders signed = ReachAiProjectRequestSigner.sign(
                "rak_orders", "ras_orders", "orders", "POST", path,
                "{\"tenantId\":\"1\"}".getBytes(StandardCharsets.UTF_8));
        assertEquals(3L, service.verify(request(signed, "POST", path)).credentialId());
        assertThrows(IllegalArgumentException.class, () -> service.verify(request(signed, "POST", path)));
        var changed = new RegistryProjectRequestVerificationService.ProjectRequest("orders", signed.getAppKey(),
                "POST", path, signed.getTimestamp(), signed.getNonce(),
                ReachAiProjectRequestSigner.bodySha256Hex("{\"tenantId\":\"2\"}".getBytes(StandardCharsets.UTF_8)),
                signed.getSignature());
        assertThrows(IllegalArgumentException.class, () -> service.verify(changed));
    }

    @Test
    void rejectsReplayAndSignatureCopiedToAnotherPath() {
        RegistryCredentialMapper mapper = mock(RegistryCredentialMapper.class);
        RegistryProjectRequestNonceStore nonceStore = mock(RegistryProjectRequestNonceStore.class);
        when(mapper.selectOne(any())).thenReturn(credential());
        when(nonceStore.tryConsume(any(), any(), any(), anyLong(), anyLong(), anyInt()))
                .thenReturn(false);
        RegistryProjectRequestVerificationService service = new RegistryProjectRequestVerificationService(
                mapper, nonceStore, 300, 600, 1000);
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        ReachAiProjectRequestHeaders signed = ReachAiProjectRequestSigner.sign(
                "rak_orders", "ras_orders", "orders", "POST", PATH, body);

        assertThrows(IllegalArgumentException.class,
                () -> service.verify(request(signed, "POST", PATH)));

        when(nonceStore.tryConsume(any(), any(), any(), anyLong(), anyLong(), anyInt()))
                .thenReturn(true);
        assertThrows(IllegalArgumentException.class,
                () -> service.verify(request(signed, "POST", PATH.replace("batch", "upsert"))));
    }

    @Test
    void verifiesProjectWorkflowExecutionEndpointsForOwnProjectOnly() {
        RegistryCredentialMapper mapper = mock(RegistryCredentialMapper.class);
        RegistryProjectRequestNonceStore nonceStore = mock(RegistryProjectRequestNonceStore.class);
        when(mapper.selectOne(any())).thenReturn(credential());
        when(nonceStore.tryConsume(any(), any(), any(), anyLong(), anyLong(), anyInt())).thenReturn(true);
        var service = new RegistryProjectRequestVerificationService(mapper, nonceStore, 300, 600, 1000);
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);

        for (String postPath : java.util.List.of(
                "/api/project-workflows/orders/run",
                "/api/project-workflows/orders/stream",
                "/api/project-workflows/orders/start",
                "/api/project-workflows/orders/executions/query",
                "/api/project-workflows/orders/executions/wfe_123456/signal",
                "/api/project-workflows/orders/executions/wfe_123456/cancel",
                "/api/project-workflows/orders/executions/wfe_123456/state",
                "/api/project-workflows/orders/executions/wfe_123456/recover",
                "/api/project-workflows/orders/executions/wfe_123456/feedback",
                "/api/project-workflows/orders/executions/wfe_123456/spans")) {
            var signed = ReachAiProjectRequestSigner.sign("rak_orders", "ras_orders", "orders", "POST", postPath, body);
            assertEquals("orders", service.verify(request(signed, "POST", postPath)).projectCode());
            assertThrows(IllegalArgumentException.class,
                    () -> service.verify(request(signed, "GET", postPath)));
            assertThrows(IllegalArgumentException.class,
                    () -> service.verify(request(signed, "POST", postPath.replace("/orders/", "/other/"))));
        }

        for (String getPath : java.util.List.of(
                "/api/project-workflows/orders/executions/wfe_123456",
                "/api/project-workflows/orders/executions/wfe_123456/trace",
                "/api/project-workflows/orders/executions/wfe_123456/checkpoints",
                "/api/project-workflows/orders/executions/wfe_123456/checkpoints/wfcp_987654",
                "/api/project-workflows/orders/executions/wfe_123456/feedback")) {
            var signed = ReachAiProjectRequestSigner.sign("rak_orders", "ras_orders", "orders", "GET", getPath, new byte[0]);
            assertEquals("orders", service.verify(request(signed, "GET", getPath)).projectCode());
            assertThrows(IllegalArgumentException.class,
                    () -> service.verify(request(signed, "POST", getPath)));
            assertThrows(IllegalArgumentException.class,
                    () -> service.verify(request(signed, "GET", getPath.replace("/orders/", "/other/"))));
        }

        for (String invalidWorkflowPath : java.util.List.of(
                "/api/project-workflows/orders/executions/wfe_123456/unknown",
                "/api/project-workflows/orders/executions/wfe_123456/checkpoints/ab",
                "/api/project-workflows/orders/executions/wfe_123456/checkpoints/wfcp_987654/extra")) {
            var signedPost = ReachAiProjectRequestSigner.sign("rak_orders", "ras_orders", "orders", "POST", invalidWorkflowPath, body);
            assertThrows(IllegalArgumentException.class,
                    () -> service.verify(request(signedPost, "POST", invalidWorkflowPath)));
            var signedGet = ReachAiProjectRequestSigner.sign("rak_orders", "ras_orders", "orders", "GET", invalidWorkflowPath, new byte[0]);
            assertThrows(IllegalArgumentException.class,
                    () -> service.verify(request(signedGet, "GET", invalidWorkflowPath)));
        }
    }

    private static RegistryProjectRequestVerificationService.ProjectRequest request(
            ReachAiProjectRequestHeaders headers, String method, String path) {
        return new RegistryProjectRequestVerificationService.ProjectRequest(
                "orders", headers.getAppKey(), method, path,
                headers.getTimestamp(), headers.getNonce(), headers.getBodySha256(),
                headers.getSignature());
    }

    private static RegistryCredentialEntity credential() {
        RegistryCredentialEntity credential = new RegistryCredentialEntity();
        credential.setId(3L);
        credential.setProjectId(9L);
        credential.setProjectCode("orders");
        credential.setAppKey("rak_orders");
        credential.setAppSecret("ras_orders");
        credential.setStatus("ACTIVE");
        credential.setExpiresAt(LocalDateTime.now().plusHours(1));
        return credential;
    }
}
