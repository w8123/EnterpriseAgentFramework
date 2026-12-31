package com.enterprise.ai.runtime.internalauth;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InternalServiceAuthFilterTest {

    @Test
    void candidateDraftIsBoundToTheControlServiceAndTheExactSignedCommand() throws Exception {
        String secret = "runtime-test-secret";
        var properties = new InternalServiceAuthProperties(secret, "", 300, 600, 1000, 1024 * 1024,
                new org.springframework.mock.env.MockEnvironment());
        var filter = new InternalServiceAuthFilter(new InternalServiceAuthVerifier(properties,
                new InMemoryInternalAuthNonceStore()), properties);
        String path = "/internal/runtime/runops/workflow-candidates/drafts";
        String source = InternalServiceAuthHeaders.IDENTITY_SOURCE_TRACE_WORKFLOW_CANDIDATE;
        String control = InternalServiceAuthHeaders.CALLER_CONTROL;
        byte[] body = "{\"taskId\":\"task-1\",\"projectId\":7}".getBytes(StandardCharsets.UTF_8);
        var chain = new MockFilterChain();
        var response = new MockHttpServletResponse();
        filter.doFilter(signedRequest(secret, path, body, "draft-ok", "POST", source, "default", control),
                response, chain);
        assertEquals(200, response.getStatus());
        var principal = assertInstanceOf(VerifiedInternalServiceAuth.class,
                chain.getRequest().getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR));
        assertEquals(source, principal.identitySource());
        assertEquals(control, principal.identityUserId());
        var changed = signedRequest(secret, path, body, "draft-changed", "POST", source, "default", control);
        changed.setContent("{\"taskId\":\"task-2\",\"projectId\":7}".getBytes(StandardCharsets.UTF_8));
        var unsignedTenant = signedRequest(secret, path, body, "draft-tenant", "POST", source, "default", control);
        unsignedTenant.removeHeader(InternalServiceAuthHeaders.IDENTITY_TENANT_ID);
        for (var request : java.util.List.of(
                new MockHttpServletRequest("POST", path), changed, unsignedTenant,
                signedRequest(secret, path, body, "draft-ok", "POST", source, "default", control),
                signedRequest(secret, path, body, "draft-method", "PUT", source, "default", control),
                signedRequest(secret, path, body, "draft-user", "POST", source, "default", "42"),
                signedRequest(secret, path, body, "draft-other", "POST", source, "tenant-a", control),
                signedRequest(secret, path, body, "draft-session", "POST",
                        InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, "default", "42"),
                signedRequest(secret, "/internal/runtime/agents/execute", body,
                        "draft-agent", "POST", source, "default", control))) {
            var rejected = new MockHttpServletResponse();
            filter.doFilter(request, rejected, new MockFilterChain());
            assertEquals(401, rejected.getStatus());
        }
    }

    @Test void personalWriteProofAndDispatchEachRequireTheDedicatedSignedEmployeeEnvelope() throws Exception {
        String secret = "runtime-test-secret";
        var properties = new InternalServiceAuthProperties(secret, "", 300, 600, 1000, 1024 * 1024, new org.springframework.mock.env.MockEnvironment());
        var filter = new InternalServiceAuthFilter(new InternalServiceAuthVerifier(properties,
                new InMemoryInternalAuthNonceStore()), properties);
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        for (String action : java.util.List.of("preflight", "execute")) {
            String path = "/internal/runtime/business-writes/" + action;
            String source = "BUSINESS_APPLICATION_WRITE";
            var chain = new MockFilterChain();
            var response = new MockHttpServletResponse();
            filter.doFilter(signedRequest(secret, path, body, "write-" + action, "POST", source, "east", "alice"), response, chain);
            assertEquals(200, response.getStatus());
            var signed = assertInstanceOf(VerifiedInternalServiceAuth.class,
                    chain.getRequest().getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR));
            assertEquals("east", signed.identityTenantId());
            assertEquals("alice", signed.identityUserId());
            var invalid = new MockHttpServletResponse();
            filter.doFilter(signedRequest(secret, path, body, "wrong-" + action, "POST",
                    InternalServiceAuthHeaders.IDENTITY_SOURCE_MCP_EMPLOYEE, "east", "alice"), invalid, new MockFilterChain());
            assertEquals(401, invalid.getStatus());
            var changed = signedRequest(secret, path, body, "changed-" + action, "POST", source, "east", "alice");
            changed.setContent("[]".getBytes(StandardCharsets.UTF_8));
            var rejected = new MockHttpServletResponse();
            filter.doFilter(changed, rejected, new MockFilterChain());
            assertEquals(401, rejected.getStatus());
        }
    }

    @Test void marketReadCannotReuseAReviewSignatureOrTheGeneralWritePurpose() throws Exception {
        String secret = "runtime-test-secret";
        var properties = new InternalServiceAuthProperties(secret, "", 300, 600, 1000, 1024 * 1024, new org.springframework.mock.env.MockEnvironment());
        var filter = new InternalServiceAuthFilter(new InternalServiceAuthVerifier(properties,
                new InMemoryInternalAuthNonceStore()), properties);
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        String source = "BUSINESS_WRITE_MARKET_CONDITION";
        for (boolean review : new boolean[] {true,false}) {
            String path = "/internal/runtime/business-writes/" + (review ? "market-pin" : "market-read");
            String actor = review ? "binding-review" : "platform-user:7";
            for (int i = 0; i < 5; i++) {
                var request = signedRequest(secret,path,body,"market-" + review + i,"POST",
                        i == 1 ? "BUSINESS_APPLICATION_WRITE" : source,i == 2 ? "foreign" : "default",
                        i == 3 ? (review ? "platform-user:7" : "binding-review") : actor);
                if (i == 4) request.setContent("[]".getBytes(StandardCharsets.UTF_8));
                var response = new MockHttpServletResponse();
                var chain = new MockFilterChain();
                filter.doFilter(request,response,chain);
                assertEquals(i == 0 ? 200 : 401,response.getStatus());
            }
        }
    }

    @Test void agentLookupAndPersonalRunsRequireTheirOwnAuthenticatedRequest() throws Exception {
        String secret = "runtime-test-secret";
        var properties = new InternalServiceAuthProperties(secret, "", 300, 600, 1000, 1024 * 1024, new org.springframework.mock.env.MockEnvironment());
        var filter = new InternalServiceAuthFilter(new InternalServiceAuthVerifier(properties,
                new InMemoryInternalAuthNonceStore()), properties);
        for (boolean workflow : new boolean[] {false, true}) {
            String path = workflow ? "/internal/runtime/workflows/personal/run" : "/internal/runtime/agents/execution-target";
            String source = workflow ? InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION : "AGENT";
            String user = workflow ? "platform-user:8" : "";
            byte[] body = (workflow ? "{\"workflowId\":\"wf\",\"message\":\"hi\"}" : "{\"lookup\":\"alias\"}")
                    .getBytes(StandardCharsets.UTF_8);
            var unsigned = new MockHttpServletResponse();
            filter.doFilter(new MockHttpServletRequest("POST", path), unsigned, new MockFilterChain());
            assertEquals(401,unsigned.getStatus());
            var chain = new MockFilterChain();
            var accepted = new MockHttpServletResponse();
            filter.doFilter(signedRequest(secret,path,body,"signed-target-" + workflow,"POST",source,"default",user),
                    accepted,chain);
            assertEquals(200,accepted.getStatus());
            var auth = assertInstanceOf(VerifiedInternalServiceAuth.class,
                    chain.getRequest().getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR));
            assertEquals(source,auth.identitySource());
            assertEquals(workflow ? user : null,auth.identityUserId());
            if (!workflow) {
                var agents = org.mockito.Mockito.mock(com.enterprise.ai.runtime.agent.RuntimeAgentService.class);
                var view = org.mockito.Mockito.mock(com.enterprise.ai.runtime.agent.RuntimeAgentView.class);
                org.mockito.Mockito.when(view.id()).thenReturn("canonical");
                org.mockito.Mockito.when(agents.findByIdOrKeySlug("alias")).thenReturn(java.util.Optional.of(view));
                var endpoint = new com.enterprise.ai.runtime.agent.RuntimeAgentTargetInternalController(agents);
                var query = new com.enterprise.ai.runtime.agent.RuntimeAgentTargetInternalController.Query("alias");
                assertEquals(401,endpoint.executionTarget(new MockHttpServletRequest(),query).getStatusCode().value());
                var target = endpoint.executionTarget((jakarta.servlet.http.HttpServletRequest)chain.getRequest(),query);
                assertEquals("canonical",target.getBody().id());
            }
            var tampered = signedRequest(secret,path,body,"changed-target-" + workflow,"POST",source,"default",user);
            tampered.setContent("{}".getBytes(StandardCharsets.UTF_8));
            var rejected = new MockHttpServletResponse();
            filter.doFilter(tampered,rejected,new MockFilterChain());
            assertEquals(401,rejected.getStatus());
        }
    }

    @Test void pageSmokeInternalPathRequiresSignedUntamperedControlRequest() throws Exception {
        String secret = "runtime-test-secret";
        var properties = new InternalServiceAuthProperties(secret, "", 300, 600, 1000, 1024 * 1024, new org.springframework.mock.env.MockEnvironment());
        var filter = new InternalServiceAuthFilter(new InternalServiceAuthVerifier(properties,
                new InMemoryInternalAuthNonceStore()), properties);
        String path = "/internal/runtime/workflows/ai-coding/page-assistant/smoke-test";
        byte[] body = "{\"workflowId\":\"wf\"}".getBytes(StandardCharsets.UTF_8);
        var unsigned = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("POST", path), unsigned, new MockFilterChain());
        assertEquals(401, unsigned.getStatus());
        var chain = new MockFilterChain(); var accepted = new MockHttpServletResponse();
        filter.doFilter(signedRequest(secret, path, body, "smoke-valid", "POST", "EMBED_SESSION", "tenant-a", "Alice"), accepted, chain);
        assertEquals(200, accepted.getStatus());
        assertEquals("Alice", assertInstanceOf(VerifiedInternalServiceAuth.class,
                chain.getRequest().getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR)).identityUserId());
        var tampered = signedRequest(secret, path, body, "smoke-tampered", "POST", "EMBED_SESSION", "tenant-a", "Alice");
        tampered.setContent("{}".getBytes(StandardCharsets.UTF_8));
        var rejected = new MockHttpServletResponse();
        filter.doFilter(tampered, rejected, new MockFilterChain());
        assertEquals(401, rejected.getStatus());
    }
    @Test void workflowAttachmentRequiresProjectSignatureAndBindsTheProjectPath() throws Exception {
        String secret = "fixture-attachment-filter-secret-at-least-32bytes";
        var properties = new InternalServiceAuthProperties(secret, "", 300, 600, 1000, 1024 * 1024, new org.springframework.mock.env.MockEnvironment());
        var filter = new InternalServiceAuthFilter(new InternalServiceAuthVerifier(properties, new InMemoryInternalAuthNonceStore()), properties);
        String path = "/internal/runtime/projects/7/agent-supervisor/workflow-tools/attach";
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        var unsigned = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("POST", path), unsigned, new MockFilterChain());
        assertEquals(401, unsigned.getStatus());
        var accepted = new MockHttpServletResponse();
        filter.doFilter(signedRequest(secret, path, body, "attach-ok", "POST", InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL,
                "orders", "ai-coding-" + "a".repeat(64)), accepted, new MockFilterChain());
        assertEquals(200, accepted.getStatus());
        var platform = new MockHttpServletResponse();
        filter.doFilter(signedRequest(secret, path, body, "attach-platform", "POST", InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                "orders", "42"), platform, new MockFilterChain());
        assertEquals(401, platform.getStatus());
        var changed = signedRequest(secret, path, body, "attach-path", "POST", InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL,
                "orders", "ai-coding-" + "a".repeat(64));
        changed.setRequestURI(path.replace("/7/", "/8/"));
        var refused = new MockHttpServletResponse(); filter.doFilter(changed, refused, new MockFilterChain());
        assertEquals(401, refused.getStatus());
    }

    @Test void projectAgentDraftsRequireIndependentProjectHmacAndRejectReplayTamperAndPlatformSource() throws Exception {
        String secret = "project-agent-draft-test-secret-at-least-32-bytes";
        var properties = new InternalServiceAuthProperties(secret, "", 300, 600, 1000, 1024 * 1024, new org.springframework.mock.env.MockEnvironment());
        var filter = new InternalServiceAuthFilter(new InternalServiceAuthVerifier(properties,
                new InMemoryInternalAuthNonceStore()), properties);
        byte[] body = "{\"projectCode\":\"orders\"}".getBytes(StandardCharsets.UTF_8);
        String actor = "ai-coding-" + "a".repeat(64);
        for (String action : java.util.List.of("context", "versions", "save", "publish")) {
            String path = "/internal/runtime/project-agent-config-drafts/" + action;
            var unsigned = new MockHttpServletResponse();
            filter.doFilter(new MockHttpServletRequest("POST", path), unsigned, new MockFilterChain());
            assertEquals(401, unsigned.getStatus());
            var accepted = new MockHttpServletResponse();
            var chain = new MockFilterChain();
            filter.doFilter(signedRequest(secret, path, body, "project-" + action, "POST",
                    InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL, "orders", actor), accepted, chain);
            assertEquals(200, accepted.getStatus());
            assertEquals(actor, assertInstanceOf(VerifiedInternalServiceAuth.class,
                    chain.getRequest().getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR)).identityUserId());
            var replay = new MockHttpServletResponse();
            filter.doFilter(signedRequest(secret, path, body, "project-" + action, "POST",
                    InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL, "orders", actor), replay, new MockFilterChain());
            assertEquals(401, replay.getStatus());
            var tampered = signedRequest(secret, path, body, "tamper-" + action, "POST",
                    InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL, "orders", actor);
            tampered.setContent("{}".getBytes(StandardCharsets.UTF_8));
            var rejected = new MockHttpServletResponse();
            filter.doFilter(tampered, rejected, new MockFilterChain());
            assertEquals(401, rejected.getStatus());
            var platform = new MockHttpServletResponse();
            filter.doFilter(signedRequest(secret, path, body, "platform-" + action, "POST",
                    InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, "orders", "42"), platform, new MockFilterChain());
            assertEquals(401, platform.getStatus());
            var wrongDomain = new MockHttpServletResponse();
            String platformAction = action.equals("publish") ? "publish-approved" : action;
            filter.doFilter(signedRequest(secret, "/internal/runtime/agent-config-drafts/" + platformAction, body, "wrong-" + action, "POST",
                    InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL, "orders", actor), wrongDomain, new MockFilterChain());
            assertEquals(401, wrongDomain.getStatus());
        }
    }

    @Test void workflowReleaseRoutesRequirePlatformHmacAndRejectTamperedCommands() throws Exception {
        String secret = "workflow-release-test-secret-at-least-32-bytes";
        var properties = new InternalServiceAuthProperties(secret, "", 300, 600, 1000, 1024 * 1024, new org.springframework.mock.env.MockEnvironment());
        var filter = new InternalServiceAuthFilter(new InternalServiceAuthVerifier(properties,
                new InMemoryInternalAuthNonceStore()), properties);
        byte[] body = "{\"baseRevision\":\"revision\"}".getBytes(StandardCharsets.UTF_8);
        for (String path : java.util.List.of("/api/workflows/wf-1/versions/publish",
                "/api/workflows/wf-1/versions/7/rollback",
                "/internal/runtime/runops/traces/trace-1/replay",
                "/internal/runtime/workflows/studio/read-only-trials",
                "/internal/runtime/agent-config-drafts/context",
                "/internal/runtime/agent-config-drafts/versions",
                "/internal/runtime/agent-config-drafts/save",
                "/internal/runtime/agent-config-drafts/copy",
                "/internal/runtime/agent-config-drafts/publication-context",
                "/internal/runtime/agent-config-drafts/publish-approved",
                "/internal/runtime/workflow-releases/context",
                "/internal/runtime/workflow-releases/publish")) {
            var unsigned = new MockHttpServletResponse();
            filter.doFilter(new MockHttpServletRequest("POST", path), unsigned, new MockFilterChain());
            assertEquals(401, unsigned.getStatus());
            var signed = signedRequest(secret, path, body, "valid-" + path, "POST",
                    InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, "default", "42");
            var accepted = new MockHttpServletResponse();
            filter.doFilter(signed, accepted, new MockFilterChain());
            assertEquals(200, accepted.getStatus());
            var replay = new MockHttpServletResponse();
            filter.doFilter(signedRequest(secret, path, body, "valid-" + path, "POST",
                    InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, "default", "42"),
                    replay, new MockFilterChain());
            assertEquals(401, replay.getStatus());
            var tampered = signedRequest(secret, path, body, "tampered-" + path, "POST",
                    InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, "default", "42");
            tampered.setContent("{\"baseRevision\":\"forged\"}".getBytes(StandardCharsets.UTF_8));
            var rejected = new MockHttpServletResponse();
            filter.doFilter(tampered, rejected, new MockFilterChain());
            assertEquals(401, rejected.getStatus());
            var remote = new MockHttpServletResponse();
            filter.doFilter(signedRequest(secret, path, body, "remote-" + path, "POST",
                    InternalServiceAuthHeaders.IDENTITY_SOURCE_A2A_REMOTE_AGENT, "default", "remote"),
                    remote, new MockFilterChain());
            assertEquals(401, remote.getStatus());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"agent-graphs/sync", "agents/sync", "workflow-run-events"})
    void sdkSourceWritesRequireProjectCredentialForTheSameProject(String operation) throws Exception {
        String secret = "agent-graph-sync-test-secret-at-least-32-bytes";
        var properties = new InternalServiceAuthProperties(secret, "", 300, 600, 1000, 1024 * 1024, new org.springframework.mock.env.MockEnvironment());
        var filter = new InternalServiceAuthFilter(new InternalServiceAuthVerifier(properties,
                new InMemoryInternalAuthNonceStore()), properties);
        String path = "/internal/runtime/registry/projects/yudao-erp/" + operation;
        byte[] body = "{\"graphs\":[]}".getBytes(StandardCharsets.UTF_8);

        var unsigned = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("POST", path), unsigned, new MockFilterChain());
        assertEquals(401, unsigned.getStatus());

        var accepted = new MockHttpServletResponse();
        filter.doFilter(signedRequest(secret, path, body, "graph-ok", "POST",
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL, "yudao-erp", "credential:1"),
                accepted, new MockFilterChain());
        assertEquals(200, accepted.getStatus());

        var otherProject = new MockHttpServletResponse();
        filter.doFilter(signedRequest(secret, path, body, "graph-other", "POST",
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL, "orders", "credential:2"),
                otherProject, new MockFilterChain());
        assertEquals(401, otherProject.getStatus());

        var platform = new MockHttpServletResponse();
        filter.doFilter(signedRequest(secret, path, body, "graph-platform", "POST",
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, "yudao-erp", "42"),
                platform, new MockFilterChain());
        assertEquals(401, platform.getStatus());

        var projectElsewhere = new MockHttpServletResponse();
        filter.doFilter(signedRequest(secret, "/api/workflows/wf-1/versions/publish", body, "graph-elsewhere", "POST",
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL, "yudao-erp", "credential:1"),
                projectElsewhere, new MockFilterChain());
        assertEquals(401, projectElsewhere.getStatus());
    }

    @Test void capabilityReferencesRequireAttestedPlatformSession() throws Exception {
        String secret = "runtime-capability-reference-secret-at-least-32bytes";
        var properties = new InternalServiceAuthProperties(secret, "", 300, 600, 1000, 1024 * 1024, new org.springframework.mock.env.MockEnvironment());
        properties.validate();
        var filter = new InternalServiceAuthFilter(new InternalServiceAuthVerifier(properties, new InMemoryInternalAuthNonceStore()), properties);
        String path = "/internal/runtime/capability-references";
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        var valid = new MockHttpServletResponse();
        filter.doFilter(signedRequest(secret, path, body, "references-platform", "POST",
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, "tenant-a", "42"), valid, new MockFilterChain());
        assertEquals(200, valid.getStatus());
        var invalid = new MockHttpServletResponse();
        filter.doFilter(signedRequest(secret, path, body, "references-remote", "POST",
                InternalServiceAuthHeaders.IDENTITY_SOURCE_A2A_REMOTE_AGENT, "tenant-a", "remote"), invalid, new MockFilterChain());
        assertEquals(401, invalid.getStatus());
    }

    @Test
    void retentionPrefixIsFailClosedAndForwardsVerifiedPlatformIdentity() throws Exception {
        String secret = "runtime-session-retention-filter-secret-32bytes";
        InternalServiceAuthProperties properties = new InternalServiceAuthProperties(
                secret, "", 300, 600, 1000, 1024 * 1024, new org.springframework.mock.env.MockEnvironment());
        properties.validate();
        InternalServiceAuthFilter filter = new InternalServiceAuthFilter(
                new InternalServiceAuthVerifier(properties, new InMemoryInternalAuthNonceStore()),
                properties);
        String path = "/internal/runtime/session-retention/tenants/tenant-a/sessions/session-a/legal-hold";
        byte[] body = "{\"enabled\":true,\"reasonCode\":\"LEGAL_CASE\"}"
                .getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = signedRequest(secret, path, body, "nonce-a");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        Object verified = chain.getRequest().getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR);
        VerifiedInternalServiceAuth identity =
                assertInstanceOf(VerifiedInternalServiceAuth.class, verified);
        assertEquals(InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                identity.identitySource());
        assertEquals("tenant-a", identity.identityTenantId());
        assertEquals("42", identity.identityUserId());

        MockHttpServletResponse replayResponse = new MockHttpServletResponse();
        filter.doFilter(signedRequest(secret, path, body, "nonce-a"),
                replayResponse, new MockFilterChain());
        assertEquals(401, replayResponse.getStatus());
    }

    @Test
    void a2aExecutionPathAcceptsControlAttestedRemotePrincipal() throws Exception {
        String secret = "runtime-a2a-filter-secret-at-least-32bytes";
        InternalServiceAuthProperties properties = new InternalServiceAuthProperties(
                secret, "", 300, 600, 1000, 1024 * 1024, new org.springframework.mock.env.MockEnvironment());
        properties.validate();
        InternalServiceAuthFilter filter = new InternalServiceAuthFilter(
                new InternalServiceAuthVerifier(properties, new InMemoryInternalAuthNonceStore()),
                properties);
        String path = "/internal/runtime/a2a/executions";
        byte[] body = "{\"executionId\":\"exec-1\"}".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = signedRequest(
                secret, path, body, "nonce-a2a", "POST",
                InternalServiceAuthHeaders.IDENTITY_SOURCE_A2A_REMOTE_AGENT,
                "tenant-a", "principal-a");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        VerifiedInternalServiceAuth identity = assertInstanceOf(
                VerifiedInternalServiceAuth.class,
                chain.getRequest().getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR));
        assertEquals(InternalServiceAuthHeaders.IDENTITY_SOURCE_A2A_REMOTE_AGENT,
                identity.identitySource());
        assertEquals("tenant-a", identity.identityTenantId());
        assertEquals("principal-a", identity.identityUserId());
    }

    @Test
    void consoleCapabilityRoutesRequireAnExactPlatformHmacForPathActorAndBody() throws Exception {
        String secret = "runtime-console-capability-filter-secret-32bytes";
        InternalServiceAuthProperties properties = new InternalServiceAuthProperties(
                secret, "", 300, 600, 1000, 1024 * 1024, new org.springframework.mock.env.MockEnvironment());
        properties.validate();
        InternalServiceAuthFilter filter = new InternalServiceAuthFilter(
                new InternalServiceAuthVerifier(properties, new InMemoryInternalAuthNonceStore()), properties);
        String root = "/internal/runtime/console-capability-invocations";
        String id = "00000000-0000-0000-0000-000000000042";
        byte[] body = "{\"invocationId\":\"".concat(id).concat("\"}").getBytes(StandardCharsets.UTF_8);

        MockHttpServletResponse unsigned = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("POST", root), unsigned, new MockFilterChain());
        assertEquals(401, unsigned.getStatus());

        MockHttpServletResponse accepted = new MockHttpServletResponse();
        filter.doFilter(signedRequest(secret, root, body, "console-post", "POST",
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, "default", "42"), accepted,
                new MockFilterChain());
        assertEquals(200, accepted.getStatus());

        MockHttpServletRequest changedBody = signedRequest(secret, root, body, "console-body", "POST",
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, "default", "42");
        changedBody.setContent("{\"invocationId\":\"forged\"}".getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse changedBodyResponse = new MockHttpServletResponse();
        filter.doFilter(changedBody, changedBodyResponse, new MockFilterChain());
        assertEquals(401, changedBodyResponse.getStatus());

        MockHttpServletRequest changedPath = signedRequest(secret, root, body, "console-path", "POST",
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, "default", "42");
        changedPath.setRequestURI(root + "/" + id);
        MockHttpServletResponse changedPathResponse = new MockHttpServletResponse();
        filter.doFilter(changedPath, changedPathResponse, new MockFilterChain());
        assertEquals(401, changedPathResponse.getStatus());

        MockHttpServletRequest signedActor = signedRequest(secret, root, body, "console-actor", "POST",
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, "default", "42");
        MockHttpServletRequest changedActor = new MockHttpServletRequest("POST", root);
        java.util.Collections.list(signedActor.getHeaderNames()).forEach(name -> {
            if (!InternalServiceAuthHeaders.IDENTITY_USER_ID.equals(name)) {
                changedActor.addHeader(name, signedActor.getHeader(name));
            }
        });
        changedActor.setContent(body);
        changedActor.addHeader(InternalServiceAuthHeaders.IDENTITY_USER_ID, "43");
        MockHttpServletResponse changedActorResponse = new MockHttpServletResponse();
        filter.doFilter(changedActor, changedActorResponse, new MockFilterChain());
        assertEquals(401, changedActorResponse.getStatus());

        MockHttpServletResponse queryAccepted = new MockHttpServletResponse();
        filter.doFilter(signedRequest(secret, root + "/" + id, new byte[0], "console-get", "GET",
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, "default", "42"), queryAccepted,
                new MockFilterChain());
        assertEquals(200, queryAccepted.getStatus());
    }

    @Test
    void httpApiConnectionRouteRequiresPlatformHmac() throws Exception {
        String secret = "runtime-http-api-connection-filter-secret-32bytes";
        var properties = new InternalServiceAuthProperties(secret, "", 300, 600, 1000, 1024 * 1024, new org.springframework.mock.env.MockEnvironment());
        var filter = new InternalServiceAuthFilter(new InternalServiceAuthVerifier(properties,
                new InMemoryInternalAuthNonceStore()), properties);
        String path = "/internal/runtime/http-api-connections";
        byte[] body = "{\"projectCode\":\"orders\"}".getBytes(StandardCharsets.UTF_8);

        var unsigned = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("POST", path), unsigned, new MockFilterChain());
        assertEquals(401, unsigned.getStatus());
        var accepted = new MockHttpServletResponse();
        filter.doFilter(signedRequest(secret, path, body, "api-connection-valid", "POST",
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, "orders", "42"),
                accepted, new MockFilterChain());
        assertEquals(200, accepted.getStatus());
        var remote = new MockHttpServletResponse();
        filter.doFilter(signedRequest(secret, path, body, "api-connection-remote", "POST",
                InternalServiceAuthHeaders.IDENTITY_SOURCE_A2A_REMOTE_AGENT, "orders", "remote"),
                remote, new MockFilterChain());
        assertEquals(401, remote.getStatus());
    }

    @Test
    void automationWebhookRouteAcceptsWorkflowApiKeyAndBlocksNonWebhookAutomationRoutes() throws Exception {
        String secret = "runtime-automation-webhook-filter-secret-32bytes";
        var properties = new InternalServiceAuthProperties(secret, "", 300, 600, 1000, 1024 * 1024, new org.springframework.mock.env.MockEnvironment());
        var filter = new InternalServiceAuthFilter(new InternalServiceAuthVerifier(properties,
                new InMemoryInternalAuthNonceStore()), properties);
        String webhookPath = "/internal/runtime/automations/aut_0123456789abcdef0123456789abcdef:webhook";
        String runPath = "/internal/runtime/automations/aut_0123456789abcdef0123456789abcdef:run";
        byte[] body = "{\"rawBody\":\"{}\"}".getBytes(StandardCharsets.UTF_8);

        var accepted = new MockHttpServletResponse();
        filter.doFilter(signedRequest(secret, webhookPath, body, "aut-wh-ok", "POST",
                InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_API_KEY, "default", "webhook:aut_0123456789abcdef0123456789abcdef"),
                accepted, new MockFilterChain());
        assertEquals(200, accepted.getStatus());

        var wrongIdentity = new MockHttpServletResponse();
        filter.doFilter(signedRequest(secret, webhookPath, body, "aut-wh-wrong-id", "POST",
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, "default", "1"),
                wrongIdentity, new MockFilterChain());
        assertEquals(401, wrongIdentity.getStatus());

        var blockedRun = new MockHttpServletResponse();
        filter.doFilter(signedRequest(secret, runPath, body, "aut-run-blocked", "POST",
                InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_API_KEY, "default", "webhook:aut_0123456789abcdef0123456789abcdef"),
                blockedRun, new MockFilterChain());
        assertEquals(401, blockedRun.getStatus());
    }

    @Test
    void blocksMatrixParameterPercentEncodedAndMalformedUriBypassesWhileAllowingHealthAndManagedWorkerContract() throws Exception {
        String secret = "runtime-path-canonical-filter-secret-32bytes";
        var properties = new InternalServiceAuthProperties(secret, "", 300, 600, 1000, 1024 * 1024, new org.springframework.mock.env.MockEnvironment());
        var filter = new InternalServiceAuthFilter(new InternalServiceAuthVerifier(properties,
                new InMemoryInternalAuthNonceStore()), properties);

        assertTrue(filter.shouldNotFilter(new MockHttpServletRequest("GET", "/internal/runtime/health")));
        assertTrue(filter.shouldNotFilter(new MockHttpServletRequest(
                "POST", "/internal/runtime/managed-worker/executions/exec-1:claim")));

        for (String bypassUri : java.util.List.of(
                "/internal;v=1/runtime/agents/execute",
                "/%69nternal/runtime/agents/execute",
                "/internal//runtime/./agents/ignored/../execute",
                "/internal/runtime/automations;x=1",
                "/internal%3Bv=1/runtime/usage/model-tokens",
                "/%69nternal/runtime/agents/execute;bad=%ZZ")) {
            MockHttpServletRequest unsigned = new MockHttpServletRequest("POST", bypassUri);
            assertFalse(filter.shouldNotFilter(unsigned), bypassUri);
            MockHttpServletResponse denied = new MockHttpServletResponse();
            filter.doFilter(unsigned, denied, new MockFilterChain());
            assertEquals(401, denied.getStatus(), bypassUri);
        }
    }

    @Test
    void flowImprovementRequiresPlatformIdentityIncludingReviewedDraftSaves() throws Exception {
        String secret = "runtime-flow-test-secret";
        var properties = new InternalServiceAuthProperties(secret, "", 300, 600, 1000, 1024 * 1024, new org.springframework.mock.env.MockEnvironment());
        var filter = new InternalServiceAuthFilter(new InternalServiceAuthVerifier(properties,
                new InMemoryInternalAuthNonceStore()), properties);
        int nonce = 0;
        for (String route : java.util.List.of("GET overview", "POST crystallize", "POST sop/save-reviewed-draft",
                "PUT projects/erp/auto-draft", "POST projects/erp/sop-samples", "POST experience/review")) {
            String[] parts = route.split(" ");
            String path = "/api/flow-evolution/" + parts[1];
            var denied = new MockHttpServletResponse();
            filter.doFilter(new MockHttpServletRequest(parts[0], path), denied, new MockFilterChain());
            assertEquals(401, denied.getStatus(), route);
            for (String source : java.util.List.of(InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                    InternalServiceAuthHeaders.IDENTITY_SOURCE_MCP_EMPLOYEE)) {
                var result = new MockHttpServletResponse();
                var request = signedRequest(secret, path, "{}".getBytes(StandardCharsets.UTF_8), "flow-review-" + nonce++,
                        parts[0], source, "default", "actor");
                filter.doFilter(request, result, new MockFilterChain());
                assertEquals(InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION.equals(source) ? 200 : 401,
                        result.getStatus(), route);
            }
        }
    }

    private static MockHttpServletRequest signedRequest(
            String secret, String path, byte[] body, String nonce) {
        return signedRequest(
                secret, path, body, nonce, "PUT",
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                "tenant-a", "42");
    }

    private static MockHttpServletRequest signedRequest(
            String secret,
            String path,
            byte[] body,
            String nonce,
            String method,
            String identitySource,
            String tenantId,
            String userId) {
        long now = System.currentTimeMillis();
        String timestamp = String.valueOf(now);
        String digest = InternalServiceHmac.bodySha256Hex(body);
        String canonical = InternalServiceHmac.canonical(
                method,
                path,
                InternalServiceAuthHeaders.CALLER_CONTROL,
                identitySource,
                tenantId,
                userId,
                timestamp,
                nonce,
                digest);
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setContent(body);
        request.addHeader(InternalServiceAuthHeaders.CALLER,
                InternalServiceAuthHeaders.CALLER_CONTROL);
        request.addHeader(InternalServiceAuthHeaders.IDENTITY_SOURCE,
                identitySource);
        request.addHeader(InternalServiceAuthHeaders.IDENTITY_TENANT_ID, tenantId);
        request.addHeader(InternalServiceAuthHeaders.IDENTITY_USER_ID, userId);
        request.addHeader(InternalServiceAuthHeaders.TIMESTAMP, timestamp);
        request.addHeader(InternalServiceAuthHeaders.NONCE, nonce);
        request.addHeader(InternalServiceAuthHeaders.BODY_SHA256, digest);
        request.addHeader(InternalServiceAuthHeaders.SIGNATURE,
                InternalServiceHmac.sign(secret, canonical));
        return request;
    }
}
