package com.enterprise.ai.capability.internalauth;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class CapabilityInternalAuthFilterTest {

    private static final String SECRET = "filter-contract-secret-32bytes!!";

    @Test void httpApiIdentityReadRequiresExactControlSignatureIncludingNormalizedIdentityPath() throws Exception {
        String canonical = "/internal/capability/http-apis/21/identity";
        for (String uri : List.of(canonical, "/internal/capability//http-apis/21/./identity;ignored=x")) {
            var unsigned = new MockHttpServletRequest("GET", uri);
            var denied = new MockHttpServletResponse(); var deniedChain = mock(FilterChain.class);
            filter().doFilter(unsigned, denied, deniedChain);
            assertEquals(401, denied.getStatus()); verifyNoInteractions(deniedChain);
            var signed = new MockHttpServletRequest("GET", uri);
            signedControlHeaders("GET", canonical, new byte[0]).forEach(signed::addHeader);
            var accepted = new MockHttpServletResponse(); var acceptedChain = mock(FilterChain.class);
            filter().doFilter(signed, accepted, acceptedChain);
            assertEquals(200, accepted.getStatus()); verify(acceptedChain).doFilter(any(), same(accepted));
        }
        var wrongPath = new MockHttpServletRequest("GET", canonical);
        signedControlHeaders("GET", "/internal/capability/http-apis/21", new byte[0]).forEach(wrongPath::addHeader);
        var denied = new MockHttpServletResponse(); var chain = mock(FilterChain.class);
        filter().doFilter(wrongPath, denied, chain);
        assertEquals(401, denied.getStatus()); verifyNoInteractions(chain);

        // POST /batch-accept and POST /mcp-contract require signed Control headers; POST /execution-context requires signed Runtime tenant headers.
        for (String controlPostPath : List.of("/internal/capability/http-apis/batch-accept", "/internal/capability/http-apis/mcp-contract")) {
            byte[] postBody = "{\"projectId\":7,\"qualifiedName\":\"http-api:orders:default:abc\"}".getBytes(StandardCharsets.UTF_8);
            var unsignedPost = new MockHttpServletRequest("POST", controlPostPath);
            unsignedPost.setContent(postBody);
            var deniedPost = new MockHttpServletResponse();
            filter().doFilter(unsignedPost, deniedPost, mock(FilterChain.class));
            assertEquals(401, deniedPost.getStatus(), controlPostPath);

            var signedPost = new MockHttpServletRequest("POST", controlPostPath);
            signedPost.setContent(postBody);
            signedControlHeaders("POST", controlPostPath, postBody).forEach(signedPost::addHeader);
            var acceptedPost = new MockHttpServletResponse();
            var acceptedPostChain = mock(FilterChain.class);
            filter().doFilter(signedPost, acceptedPost, acceptedPostChain);
            assertEquals(200, acceptedPost.getStatus(), controlPostPath);
            verify(acceptedPostChain).doFilter(any(), same(acceptedPost));
        }

        String runtimeExecPath = "/internal/capability/http-apis/execution-context";
        byte[] runtimeBody = "{\"qualifiedName\":\"http-api:orders:default:abc\",\"context\":{\"tenantId\":\"orders\"}}".getBytes(StandardCharsets.UTF_8);
        var controlAttemptOnRuntimeExec = new MockHttpServletRequest("POST", runtimeExecPath);
        controlAttemptOnRuntimeExec.setContent(runtimeBody);
        signedControlHeaders("POST", runtimeExecPath, runtimeBody).forEach(controlAttemptOnRuntimeExec::addHeader);
        var deniedControlOnExec = new MockHttpServletResponse();
        filter().doFilter(controlAttemptOnRuntimeExec, deniedControlOnExec, mock(FilterChain.class));
        assertEquals(401, deniedControlOnExec.getStatus());

        var runtimeSignedExec = new MockHttpServletRequest("POST", runtimeExecPath);
        runtimeSignedExec.setContent(runtimeBody);
        String ts = String.valueOf(System.currentTimeMillis());
        String nonce = UUID.randomUUID().toString();
        String digest = InternalServiceHmac.bodySha256Hex(runtimeBody);
        String canonicalSig = InternalServiceHmac.canonical("POST", runtimeExecPath,
                InternalServiceAuthHeaders.CALLER_RUNTIME,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_RUNTIME_TENANT_TRUSTED,
                "orders", "", ts, nonce, digest);
        Map.of(
                InternalServiceAuthHeaders.CALLER, InternalServiceAuthHeaders.CALLER_RUNTIME,
                InternalServiceAuthHeaders.IDENTITY_SOURCE, InternalServiceAuthHeaders.IDENTITY_SOURCE_RUNTIME_TENANT_TRUSTED,
                InternalServiceAuthHeaders.IDENTITY_TENANT_ID, "orders",
                InternalServiceAuthHeaders.IDENTITY_USER_ID, "",
                InternalServiceAuthHeaders.TIMESTAMP, ts,
                InternalServiceAuthHeaders.NONCE, nonce,
                InternalServiceAuthHeaders.BODY_SHA256, digest,
                InternalServiceAuthHeaders.SIGNATURE, InternalServiceHmac.sign(SECRET, canonicalSig)
        ).forEach(runtimeSignedExec::addHeader);
        var acceptedRuntimeExec = new MockHttpServletResponse();
        var acceptedRuntimeChain = mock(FilterChain.class);
        filter().doFilter(runtimeSignedExec, acceptedRuntimeExec, acceptedRuntimeChain);
        assertEquals(200, acceptedRuntimeExec.getStatus());
        verify(acceptedRuntimeChain).doFilter(any(), same(acceptedRuntimeExec));
    }

    @Test void moduleReadsAndMutationsAreRestrictedToSignedControlRequests() throws Exception {
        String base = "/internal/capability/projects/by-id/7/modules";
        for (String suffix : List.of("", "/scope", "/create", "/m_key/update", "/assign")) {
            String method = suffix.isEmpty() || "/scope".equals(suffix) ? "GET" : "POST";
            String path = base + suffix;
            byte[] body = "GET".equals(method) ? new byte[0] : "{}".getBytes(StandardCharsets.UTF_8);
            var unsigned = new MockHttpServletRequest(method, path);
            unsigned.setContent(body);
            var denied = new MockHttpServletResponse();
            filter().doFilter(unsigned, denied, (request, response) -> { throw new AssertionError(); });
            assertEquals(401, denied.getStatus());
            var signed = new MockHttpServletRequest(method, path);
            signed.setContent(body);
            signedControlHeaders(method, path, body).forEach(signed::addHeader);
            var accepted = new MockHttpServletResponse();
            filter().doFilter(signed, accepted, (request, response) -> {
                var actor = (CapabilityVerifiedInternalServiceAuth) request.getAttribute(CapabilityVerifiedInternalServiceAuth.REQUEST_ATTR);
                assertEquals("42", actor.identityUserId());
                ((jakarta.servlet.http.HttpServletResponse) response).setStatus(204);
            });
            assertEquals(204, accepted.getStatus());
        }
        var runtime = new MockHttpServletRequest("GET", base);
        signedRuntimeLookupHeaders("GET", base).forEach(runtime::addHeader);
        var denied = new MockHttpServletResponse();
        filter().doFilter(runtime, denied, (request, response) -> { throw new AssertionError(); });
        assertEquals(401, denied.getStatus());
    }

    @Test void toolsAndModulesRequireControlSignatureEvenForNormalizedPaths() throws Exception {
        for (var route : List.of(
                new RequestCase("GET", "/internal/capability/projects/by-id/7/tools", "/internal/capability/projects/by-id/7/tools"),
                new RequestCase("POST", "/internal/capability//projects/by-id/7/./modules/assign;ignored=x", "/internal/capability/projects/by-id/7/modules/assign"))) {
            byte[] body = "GET".equals(route.method()) ? new byte[0] : "{}".getBytes(StandardCharsets.UTF_8);
            var unsigned = new MockHttpServletRequest(route.method(), route.uri()); unsigned.setContent(body);
            var rejected = new MockHttpServletResponse(); var rejectedChain = mock(FilterChain.class); filter().doFilter(unsigned, rejected, rejectedChain);
            assertEquals(401, rejected.getStatus()); verifyNoInteractions(rejectedChain);
            var signed = new MockHttpServletRequest(route.method(), route.uri()); signed.setContent(body);
            signedControlHeaders(route.method(), route.canonicalPath(), body).forEach(signed::addHeader);
            var accepted = new MockHttpServletResponse(); var acceptedChain = mock(FilterChain.class); filter().doFilter(signed, accepted, acceptedChain);
            assertEquals(200, accepted.getStatus()); verify(acceptedChain).doFilter(any(), same(accepted));
        }
    }

    @Test
    void internalRoutesIncludingRetiredAndEncodedPathsAreProtected() {
        CapabilityInternalAuthFilter filter = filter();

        MockHttpServletRequest plain = new MockHttpServletRequest(
                "POST", "/internal/capability/tools/bzjs20:team.memory.resolve/execute");
        MockHttpServletRequest encoded = new MockHttpServletRequest(
                "POST", "/internal/capability/tools/bzjs20%3Ateam.memory.resolve/execute");
        MockHttpServletRequest lookup = new MockHttpServletRequest(
                "GET", "/internal/capability/tools/bzjs20:team.memory.resolve");
        MockHttpServletRequest invocation = new MockHttpServletRequest(
                "POST", "/internal/capability/invocations");
        MockHttpServletRequest catalog = new MockHttpServletRequest(
                "GET", "/api/tools");
        MockHttpServletRequest catalogItem = new MockHttpServletRequest(
                "GET", "/api/tools/orders_read");
        MockHttpServletRequest businessMethodCatalog = new MockHttpServletRequest(
                "GET", "/internal/capability/business-methods");
        MockHttpServletRequest businessMethodItem = new MockHttpServletRequest(
                "GET", "/internal/capability/business-methods/orders_create");
        MockHttpServletRequest businessMethodInvocationContext = new MockHttpServletRequest(
                "GET", "/internal/capability/business-methods/orders_create/invocation-context");
        MockHttpServletRequest projectLookup = new MockHttpServletRequest(
                "GET", "/internal/capability/projects/by-id/7");
        MockHttpServletRequest unknownCatalogPath = new MockHttpServletRequest(
                "GET", "/api/tools/orders_read/extra");
        MockHttpServletRequest projectVerification = new MockHttpServletRequest(
                "POST", "/internal/capability/registry/project-requests/verify");
        MockHttpServletRequest capabilityReview = new MockHttpServletRequest(
                "POST", "/api/registry/projects/orders/capability-diff-items/12/review");
        MockHttpServletRequest snapshotDiffItems = new MockHttpServletRequest(
                "GET", "/api/registry/projects/orders/capability-snapshots/21/diff-items");
        MockHttpServletRequest capabilityDiff = new MockHttpServletRequest(
                "POST", "/api/registry/projects/orders/capabilities/diff");
        MockHttpServletRequest sdkSync = new MockHttpServletRequest(
                "POST", "/api/registry/projects/orders/capabilities/sync");
        MockHttpServletRequest retiredBulkApply = new MockHttpServletRequest(
                "POST", "/api/registry/projects/orders/capabilities/apply");
        MockHttpServletRequest retiredIdOnlyReview = new MockHttpServletRequest(
                "POST", "/api/registry/capability-diff-items/12/review");

        assertFalse(filter.shouldNotFilter(plain));
        assertFalse(filter.shouldNotFilter(encoded));
        assertFalse(filter.shouldNotFilter(invocation));
        assertFalse(filter.shouldNotFilter(catalog));
        assertFalse(filter.shouldNotFilter(catalogItem));
        assertFalse(filter.shouldNotFilter(businessMethodCatalog));
        assertFalse(filter.shouldNotFilter(businessMethodItem));
        assertFalse(filter.shouldNotFilter(businessMethodInvocationContext));
        for (String path : List.of("/internal/capability/business-methods/orders:normalize/execution-context",
                "/internal/capability/business-methods/orders%3Anormalize/execution-context",
                "/internal/capability//business-methods/./orders:normalize;ignored=x/execution-context")) {
            assertFalse(filter.shouldNotFilter(new MockHttpServletRequest("POST", path)));
        }
        assertFalse(filter.shouldNotFilter(projectLookup));
        assertTrue(filter.shouldNotFilter(unknownCatalogPath));
        assertFalse(filter.shouldNotFilter(lookup));
        assertFalse(filter.shouldNotFilter(projectVerification));
        assertFalse(filter.shouldNotFilter(capabilityReview));
        assertFalse(filter.shouldNotFilter(snapshotDiffItems));
        assertFalse(filter.shouldNotFilter(capabilityDiff));
        assertTrue(filter.shouldNotFilter(sdkSync));
        assertTrue(filter.shouldNotFilter(retiredBulkApply));
        assertTrue(filter.shouldNotFilter(retiredIdOnlyReview));
    }

    @Test
    void unsignedInvocationIsRejectedBeforeController() throws Exception {
        CapabilityInternalAuthFilter filter = filter();
        MockHttpServletRequest request = new MockHttpServletRequest(
                "POST", "/internal/capability/invocations");
        request.setContentType("application/json");
        request.setContent("{\"input\":{}}".getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString().contains("CAPABILITY_INTERNAL_AUTH_REQUIRED"));
        verifyNoInteractions(chain);
    }

    @Test
    void unsignedCapabilityReviewOperationIsRejectedBeforeController() throws Exception {
        CapabilityInternalAuthFilter filter = filter();
        MockHttpServletRequest request = new MockHttpServletRequest(
                "POST", "/api/registry/projects/orders/capability-diff-items/12/review");
        request.setContentType("application/json");
        request.setContent("{\"action\":\"APPLY\"}".getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString().contains("CAPABILITY_INTERNAL_AUTH_REQUIRED"));
        verifyNoInteractions(chain);
    }

    @Test
    void unsignedCatalogReadAndProjectLookupAreRejectedBeforeController() throws Exception {
        CapabilityInternalAuthFilter filter = filter();
        for (String path : List.of("/api/tools", "/api/tools/orders_read",
                "/internal/capability/business-methods",
                "/internal/capability/business-methods/orders_create",
                "/internal/capability/projects/by-id/7")) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
            MockHttpServletResponse response = new MockHttpServletResponse();
            FilterChain chain = mock(FilterChain.class);

            filter.doFilter(request, response, chain);

            assertEquals(401, response.getStatus(), path);
            assertTrue(response.getContentAsString().contains("CAPABILITY_INTERNAL_AUTH_REQUIRED"), path);
            verifyNoInteractions(chain);
        }
    }

    @Test
    void capabilityReviewRouteVariantsAreCanonicalizedAndRequireHmac() throws Exception {
        String diffPath = "/api/registry/projects/orders/capabilities/diff";
        List<RequestCase> cases = List.of(
                new RequestCase("POST", diffPath, diffPath),
                new RequestCase("GET", "/api/registry/projects/orders/capability-snapshots",
                        "/api/registry/projects/orders/capability-snapshots"),
                new RequestCase("GET", "/api/registry/projects/orders/capability-changes",
                        "/api/registry/projects/orders/capability-changes"),
                new RequestCase("GET", "/api/registry/projects/orders/capability-snapshots/12/diff-items",
                        "/api/registry/projects/orders/capability-snapshots/12/diff-items"),
                new RequestCase("POST", "/api/registry/projects/orders/capability-diff-items/34/review",
                        "/api/registry/projects/orders/capability-diff-items/34/review"),
                new RequestCase("POST", "/api/registry/projects/orders/capability-diff-items/34/rollback",
                        "/api/registry/projects/orders/capability-diff-items/34/rollback"),
                new RequestCase("POST", diffPath + "/", diffPath),
                new RequestCase("POST", diffPath + ";x=1", diffPath),
                new RequestCase("POST", diffPath + "%3Bx=1", diffPath),
                new RequestCase("POST", "/api//registry/projects/orders/capabilities/diff", diffPath),
                new RequestCase("POST", "/api/registry/projects/ignored/../orders/capabilities/diff", diffPath),
                new RequestCase("POST", "/api/registry/projects/ignored/%2e%2e/orders/capabilities/diff", diffPath),
                new RequestCase("POST", "/api%2Fregistry/projects/orders/capabilities/diff", diffPath),
                new RequestCase("POST", "/api%5Cregistry%5Cprojects%5Corders%5Ccapabilities%5Cdiff", diffPath));

        CapabilityInternalAuthFilter filter = filter();
        for (RequestCase requestCase : cases) {
            MockHttpServletRequest request = new MockHttpServletRequest(requestCase.method(), requestCase.uri());
            if ("POST".equals(requestCase.method())) {
                request.setContentType("application/json");
                request.setContent("{\"capabilities\":[]}".getBytes(StandardCharsets.UTF_8));
            }
            assertEquals(requestCase.canonicalPath(), CapabilityInternalAuthFilter.normalizePath(request),
                    requestCase.uri());
            assertFalse(filter.shouldNotFilter(request), requestCase.uri());

            MockHttpServletResponse response = new MockHttpServletResponse();
            FilterChain chain = mock(FilterChain.class);
            filter.doFilter(request, response, chain);

            assertEquals(401, response.getStatus(), requestCase.uri());
            assertTrue(response.getContentAsString().contains("CAPABILITY_INTERNAL_AUTH_REQUIRED"),
                    requestCase.uri());
            verifyNoInteractions(chain);
        }
    }

    @Test
    void signedCanonicalCapabilityReviewRequestReachesControllerWithExactBody() throws Exception {
        String path = "/api/registry/projects/orders/capabilities/diff";
        byte[] body = "{\"source\":\"manual-debug\",\"capabilities\":[]}".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setContentType("application/json");
        request.setContent(body);
        signedReviewHeaders(path, body).forEach(request::addHeader);
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter().doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        verify(chain).doFilter(any(), same(response));
    }

    @Test
    void signedCatalogReadAndProjectLookupUseExactReadOnlyPaths() throws Exception {
        CapabilityInternalAuthFilter filter = filter();
        for (String path : List.of("/api/tools", "/api/tools/orders_read",
                "/internal/capability/business-methods",
                "/internal/capability/business-methods/orders_create",
                "/internal/capability/projects/by-id/7")) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
            byte[] body = new byte[0];
            signedControlHeaders("GET", path, body).forEach(request::addHeader);
            MockHttpServletResponse response = new MockHttpServletResponse();
            FilterChain chain = mock(FilterChain.class);

            filter.doFilter(request, response, chain);

            assertEquals(200, response.getStatus(), path);
            verify(chain).doFilter(any(), same(response));
        }
    }

    @Test
    void signedBusinessMethodInvocationContextBindsTheExactPathAndActor() throws Exception {
        String path = "/internal/capability/business-methods/orders.lookup/invocation-context";
        byte[] body = new byte[0];
        CapabilityInternalAuthFilter filter = filter();
        MockHttpServletRequest accepted = new MockHttpServletRequest("GET", path);
        signedControlHeaders("GET", path, body).forEach(accepted::addHeader);
        MockHttpServletResponse acceptedResponse = new MockHttpServletResponse();
        FilterChain acceptedChain = mock(FilterChain.class);
        filter.doFilter(accepted, acceptedResponse, acceptedChain);
        assertEquals(200, acceptedResponse.getStatus());
        verify(acceptedChain).doFilter(any(), same(acceptedResponse));

        MockHttpServletRequest forgedPath = new MockHttpServletRequest("GET",
                "/internal/capability/business-methods/other.lookup/invocation-context");
        signedControlHeaders("GET", path, body).forEach(forgedPath::addHeader);
        MockHttpServletResponse forgedPathResponse = new MockHttpServletResponse();
        filter.doFilter(forgedPath, forgedPathResponse, mock(FilterChain.class));
        assertEquals(401, forgedPathResponse.getStatus());

        MockHttpServletRequest forgedActor = new MockHttpServletRequest("GET", path);
        signedControlHeaders("GET", path, body).forEach((name, value) -> {
            if (!InternalServiceAuthHeaders.IDENTITY_USER_ID.equals(name)) forgedActor.addHeader(name, value);
        });
        forgedActor.addHeader(InternalServiceAuthHeaders.IDENTITY_USER_ID, "43");
        MockHttpServletResponse forgedActorResponse = new MockHttpServletResponse();
        filter.doFilter(forgedActor, forgedActorResponse, mock(FilterChain.class));
        assertEquals(401, forgedActorResponse.getStatus());
    }

    @Test
    void marketCatalogRoutesRequireSignedControlRequests() throws Exception {
        for (String suffix : List.of("/entries", "/entries/orders", "/categories", "/stats", "/sources")) {
            String path = "/internal/capability/api-market" + suffix;
            var route = new RequestCase("GET", path, path);
            byte[] body = new byte[0];
            var unsigned = new MockHttpServletRequest(route.method(), route.uri()); unsigned.setContent(body);
            var refused = new MockHttpServletResponse(); var refusedChain = mock(FilterChain.class);
            filter().doFilter(unsigned, refused, refusedChain);
            assertEquals(401, refused.getStatus(), route.uri()); verifyNoInteractions(refusedChain);
            var signed = new MockHttpServletRequest(route.method(), route.uri()); signed.setContent(body);
            signedControlHeaders(route.method(), route.canonicalPath(), body).forEach(signed::addHeader);
            var accepted = new MockHttpServletResponse(); var acceptedChain = mock(FilterChain.class);
            filter().doFilter(signed, accepted, acceptedChain);
            assertEquals(200, accepted.getStatus(), route.uri()); verify(acceptedChain).doFilter(any(), same(accepted));
        }
    }

    @Test
    void allInternalCapabilityRoutesIncludingOnboardingEmbedProjectAndToolLookupsAreFailClosed() throws Exception {
        CapabilityInternalAuthFilter filter = filter();
        assertTrue(filter.shouldNotFilter(new MockHttpServletRequest("GET", "/internal/capability/health")));
        assertFalse(filter.shouldNotFilter(new MockHttpServletRequest("POST", "/internal/capability/health")));

        var controlOnlyRoutes = List.of(
                new RequestCase("GET", "/internal/capability/projects/by-id/7/onboarding",
                        "/internal/capability/projects/by-id/7/onboarding"),
                new RequestCase("PUT", "/internal/capability/projects/by-id/7/ai-coding-access",
                        "/internal/capability/projects/by-id/7/ai-coding-access"),
                new RequestCase("POST", "/internal/capability/projects/by-id/7/sdk-sync",
                        "/internal/capability/projects/by-id/7/sdk-sync"),
                new RequestCase("GET", "/internal/capability/projects/by-id/7/business-method-states",
                        "/internal/capability/projects/by-id/7/business-method-states"),
                new RequestCase("GET", "/internal/capability/embed/credentials",
                        "/internal/capability/embed/credentials"),
                new RequestCase("PUT", "/internal/capability/embed/credentials/3/policy",
                        "/internal/capability/embed/credentials/3/policy"),
                new RequestCase("POST", "/internal/capability/embed/token/exchange/verify",
                        "/internal/capability/embed/token/exchange/verify"),
                new RequestCase("GET", "/%69nternal;v=1/capability//projects/by-id/7/./onboarding",
                        "/internal/capability/projects/by-id/7/onboarding"));

        for (var route : controlOnlyRoutes) {
            byte[] body = "GET".equals(route.method()) ? new byte[0] : "{}".getBytes(StandardCharsets.UTF_8);
            var unsigned = new MockHttpServletRequest(route.method(), route.uri());
            unsigned.setContent(body);
            assertFalse(filter.shouldNotFilter(unsigned), route.uri());
            var denied = new MockHttpServletResponse();
            var deniedChain = mock(FilterChain.class);
            filter.doFilter(unsigned, denied, deniedChain);
            assertEquals(401, denied.getStatus(), route.uri());
            verifyNoInteractions(deniedChain);

            var signed = new MockHttpServletRequest(route.method(), route.uri());
            signed.setContent(body);
            signedControlHeaders(route.method(), route.canonicalPath(), body).forEach(signed::addHeader);
            var accepted = new MockHttpServletResponse();
            var acceptedChain = mock(FilterChain.class);
            filter.doFilter(signed, accepted, acceptedChain);
            assertEquals(200, accepted.getStatus(), route.uri());
            verify(acceptedChain).doFilter(any(), same(accepted));
        }

        // Runtime service-level GET lookups succeed on permitted lookup routes, but fail 401 on /onboarding
        for (String lookupPath : List.of(
                "/internal/capability/projects/orders",
                "/internal/capability/projects/by-id/7",
                "/internal/capability/projects/by-id/7/tools",
                "/internal/capability/projects/by-id/7/readiness-facts",
                "/internal/capability/tools/bzjs20:team.memory.resolve")) {
            var unsigned = new MockHttpServletRequest("GET", lookupPath);
            var denied = new MockHttpServletResponse();
            filter.doFilter(unsigned, denied, mock(FilterChain.class));
            assertEquals(401, denied.getStatus(), lookupPath);

            var runtimeSigned = new MockHttpServletRequest("GET", lookupPath);
            signedRuntimeLookupHeaders("GET", lookupPath).forEach(runtimeSigned::addHeader);
            var accepted = new MockHttpServletResponse();
            var acceptedChain = mock(FilterChain.class);
            filter.doFilter(runtimeSigned, accepted, acceptedChain);
            assertEquals(200, accepted.getStatus(), lookupPath);
            verify(acceptedChain).doFilter(any(), same(accepted));
        }

        var runtimeOnboardingAttempt = new MockHttpServletRequest(
                "GET", "/internal/capability/projects/by-id/7/onboarding");
        signedRuntimeLookupHeaders("GET", "/internal/capability/projects/by-id/7/onboarding")
                .forEach(runtimeOnboardingAttempt::addHeader);
        var runtimeOnboardingDenied = new MockHttpServletResponse();
        filter.doFilter(runtimeOnboardingAttempt, runtimeOnboardingDenied, mock(FilterChain.class));
        assertEquals(401, runtimeOnboardingDenied.getStatus());

        // Malformed percent encoding fails closed with 401
        var malformed = new MockHttpServletRequest("GET", "/%69nternal/capability/projects/by-id/7/onboarding;x=%ZZ");
        assertFalse(filter.shouldNotFilter(malformed));
        var malformedDenied = new MockHttpServletResponse();
        filter.doFilter(malformed, malformedDenied, mock(FilterChain.class));
        assertEquals(401, malformedDenied.getStatus());
    }

    private Map<String, String> signedRuntimeLookupHeaders(String method, String path) {
        String timestamp = String.valueOf(System.currentTimeMillis());
        String nonce = UUID.randomUUID().toString();
        String digest = InternalServiceHmac.bodySha256Hex(new byte[0]);
        String canonical = InternalServiceHmac.canonical(
                method, path, InternalServiceAuthHeaders.CALLER_RUNTIME,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_RUNTIME_UNTRUSTED,
                "", "", timestamp, nonce, digest);
        return Map.of(
                InternalServiceAuthHeaders.CALLER, InternalServiceAuthHeaders.CALLER_RUNTIME,
                InternalServiceAuthHeaders.IDENTITY_SOURCE,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_RUNTIME_UNTRUSTED,
                InternalServiceAuthHeaders.IDENTITY_TENANT_ID, "",
                InternalServiceAuthHeaders.IDENTITY_USER_ID, "",
                InternalServiceAuthHeaders.TIMESTAMP, timestamp,
                InternalServiceAuthHeaders.NONCE, nonce,
                InternalServiceAuthHeaders.BODY_SHA256, digest,
                InternalServiceAuthHeaders.SIGNATURE, InternalServiceHmac.sign(SECRET, canonical));
    }

    private CapabilityInternalAuthFilter filter() {
        CapabilityInternalAuthProperties properties = new CapabilityInternalAuthProperties(
                SECRET, "", 300, 600, 10_000, 1_048_576, new org.springframework.mock.env.MockEnvironment());
        properties.validate();
        CapabilityInternalAuthNonceStore nonceStore =
                (caller, nonce, nowMillis, ttlSeconds, maxEntries) -> true;
        CapabilityInternalAuthVerifier verifier = new CapabilityInternalAuthVerifier(
                properties, nonceStore, new ObjectMapper());
        return new CapabilityInternalAuthFilter(verifier, properties);
    }

    private Map<String, String> signedReviewHeaders(String path, byte[] body) {
        return signedControlHeaders("POST", path, body);
    }

    private Map<String, String> signedControlHeaders(String method, String path, byte[] body) {
        String timestamp = String.valueOf(System.currentTimeMillis());
        String nonce = UUID.randomUUID().toString();
        String digest = InternalServiceHmac.bodySha256Hex(body);
        String canonical = InternalServiceHmac.canonical(
                method,
                path,
                InternalServiceAuthHeaders.CALLER_CONTROL,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                "42",
                timestamp,
                nonce,
                digest);
        return Map.of(
                InternalServiceAuthHeaders.CALLER, InternalServiceAuthHeaders.CALLER_CONTROL,
                InternalServiceAuthHeaders.IDENTITY_SOURCE,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                InternalServiceAuthHeaders.IDENTITY_USER_ID, "42",
                InternalServiceAuthHeaders.TIMESTAMP, timestamp,
                InternalServiceAuthHeaders.NONCE, nonce,
                InternalServiceAuthHeaders.BODY_SHA256, digest,
                InternalServiceAuthHeaders.SIGNATURE, InternalServiceHmac.sign(SECRET, canonical));
    }

    private record RequestCase(String method, String uri, String canonicalPath) {
    }
}
