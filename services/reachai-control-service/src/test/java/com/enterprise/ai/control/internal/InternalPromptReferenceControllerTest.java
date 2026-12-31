package com.enterprise.ai.control.internal;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.identity.PlatformConsoleRoutePolicy;
import com.enterprise.ai.control.internal.InternalPromptReferenceController.ResolvedPromptSnippet;
import com.enterprise.ai.control.internalauth.ControlInternalAuthNonceStore;
import com.enterprise.ai.control.internalauth.ControlInternalServiceAuthVerifier;
import com.enterprise.ai.control.prompt.ControlPromptRegistryService;
import com.enterprise.ai.control.prompt.ControlPromptRegistryService.PromptMessageItem;
import com.enterprise.ai.control.prompt.ControlPromptRegistryService.PromptVersionView;
import com.enterprise.ai.control.prompt.ControlPromptRegistryService.PublishPromptCommand;
import com.enterprise.ai.control.prompt.PromptRegistryFixture;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class InternalPromptReferenceControllerTest {

    private static final String PATH = "/internal/control/prompts/resolve";
    private static final String TEST_SECRET = "0123456789abcdef0123456789abcdef";

    @RegisterExtension
    final PromptRegistryFixture prompts = new PromptRegistryFixture();

    private ObjectMapper objectMapper;
    private ControlInternalServiceAuthVerifier authVerifier;
    private CapabilityProjectOnboardingClient capabilityProjectClient;
    private ControlPromptRegistryService promptRegistryService;
    private InternalPromptReferenceController controller;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        authVerifier = mock(ControlInternalServiceAuthVerifier.class);
        doNothing().when(authVerifier).requireRuntime(any(), any(byte[].class));
        capabilityProjectClient = mock(CapabilityProjectOnboardingClient.class);
        promptRegistryService = prompts.service(objectMapper);
        controller = new InternalPromptReferenceController(
                authVerifier, capabilityProjectClient, promptRegistryService, objectMapper);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .defaultResponseCharacterEncoding(StandardCharsets.UTF_8)
                .build();
    }

    @Test
    void independentReferencesRequireApplicationUseAndDoNotResolveByAliasOrProject() {
        var resources = mock(com.enterprise.ai.control.identity.ResourceAccessService.class);
        var registry = mock(ControlPromptRegistryService.class);
        controller = new InternalPromptReferenceController(authVerifier, capabilityProjectClient, registry, objectMapper);
        controller.setResources(resources);
        String body = """
                {"appKind":"AGENT","appId":"app-1","references":[{"key":"local","templateId":23,"label":"production"}]}
                """;
        assertThrows(ResponseStatusException.class, () -> resolveRaw(body));
        verifyNoInteractions(registry);
        when(resources.allowsUse("AGENT", "app-1", "PROMPT", "23")).thenReturn(true);
        when(registry.getIndependent(23L, null, "production"))
                .thenReturn(new ControlPromptRegistryService.IndependentVersion(23L,
                        view(null, "different-key", 7, "production", Map.of("production", 7), null, "content", null)));
        assertEquals(List.of(new ResolvedPromptSnippet("local", 7, "content")), resolveRaw(body).getBody());
        assertThrows(ResponseStatusException.class, () -> resolveRaw(body.replace("production", "latest")));
        assertThrows(ResponseStatusException.class, () -> resolveRaw("""
                {"appKind":"AGENT","appId":"app-1","references":[{"key":"local","templateId":23}]}
                """));
        assertThrows(ResponseStatusException.class, () -> resolveRaw("""
                {"appKind":"AGENT","appId":"app-1","projectId":1,"references":[{"key":"local","templateId":23,"version":7}]}
                """));
        verifyNoInteractions(capabilityProjectClient);
    }

    @Test
    void resolvesPinnedVersionAndProductionLabelInRequestOrderUsingExactRawBytes() throws Exception {
        when(capabilityProjectClient.getProjectById(123L))
                .thenReturn(Map.of("projectId", 123, "projectCode", "orders"));

        publish("orders", "ab", "v1 system", "v1 user", null, null);
        publish("orders", "ab", "Static system snippet for ab", "ignored {{ user_var }}", null, null);
        publish("orders", "cd", null, "请严格遵守订单合规规范，仅返回事实结论。", null, List.of("production"));
        publish("orders", "cd", "Newer staging system", "v2 user", null, List.of("staging"));

        String rawJson = "{  \"projectId\" : 123 , \"references\" : [ "
                + "{\"key\":\"ab\",\"version\":2}, "
                + "{\"key\":\"cd\",\"version\":null}, "
                + "{\"key\":\"cd\"} ] }";
        byte[] exactBody = rawJson.getBytes(StandardCharsets.UTF_8);

        mockMvc.perform(post(PATH)
                        .contentType("application/json")
                        .content(exactBody))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].key").value("ab"))
                .andExpect(jsonPath("$[0].version").value(2))
                .andExpect(jsonPath("$[0].content").value("Static system snippet for ab"))
                .andExpect(jsonPath("$[1].key").value("cd"))
                .andExpect(jsonPath("$[1].version").value(1))
                .andExpect(jsonPath("$[1].content").value("请严格遵守订单合规规范，仅返回事实结论。"))
                .andExpect(jsonPath("$[2].key").value("cd"))
                .andExpect(jsonPath("$[2].version").value(1))
                .andExpect(jsonPath("$[2].content").value("请严格遵守订单合规规范，仅返回事实结论。"));

        ArgumentCaptor<byte[]> bodyCaptor = ArgumentCaptor.forClass(byte[].class);
        verify(authVerifier).requireRuntime(any(), bodyCaptor.capture());
        assertArrayEquals(exactBody, bodyCaptor.getValue());
        verify(capabilityProjectClient).getProjectById(123L);
    }

    @Test
    void verifiesRealRuntimeHmacSignatureAndRejectsTamperingOrReplayBeforeLookup() throws Exception {
        TestNonceStore nonceStore = new TestNonceStore();
        ControlInternalServiceAuthVerifier realVerifier = new ControlInternalServiceAuthVerifier(
                nonceStore, TEST_SECRET, "", 300, 600, 100, 1024 * 1024);
        InternalPromptReferenceController realController = new InternalPromptReferenceController(
                realVerifier, capabilityProjectClient, promptRegistryService, objectMapper);
        MockMvc realMvc = MockMvcBuilders.standaloneSetup(realController)
                .defaultResponseCharacterEncoding(StandardCharsets.UTF_8)
                .build();

        when(capabilityProjectClient.getProjectById(123L))
                .thenReturn(Map.of("projectId", 123L, "projectCode", "orders"));
        publish("orders", "ab", "Signed static snippet", "fallback", null, List.of("production"));

        byte[] body = "{\"projectId\":123,\"references\":[{\"key\":\"ab\",\"version\":null}]}"
                .getBytes(StandardCharsets.UTF_8);

        realMvc.perform(signedPost(body, "nonce-ok", body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].key").value("ab"))
                .andExpect(jsonPath("$[0].version").value(1))
                .andExpect(jsonPath("$[0].content").value("Signed static snippet"));

        // Replaying the same nonce is rejected.
        realMvc.perform(signedPost(body, "nonce-ok", body))
                .andExpect(status().isUnauthorized());

        // Modifying a single byte after signing is rejected.
        byte[] tamperedBody = "{\"projectId\":123,\"references\":[{\"key\":\"ab\",\"version\":1}]}"
                .getBytes(StandardCharsets.UTF_8);
        realMvc.perform(signedPost(body, "nonce-tampered", tamperedBody))
                .andExpect(status().isUnauthorized());

        // Unsigned request is rejected before lookup.
        realMvc.perform(post(PATH).contentType("application/json").content(body))
                .andExpect(status().isUnauthorized());

        verify(capabilityProjectClient, times(1)).getProjectById(123L);
    }

    @Test
    void authFailureRejectsBeforeParsingProjectOrPromptLookup() {
        ControlPromptRegistryService mockedRegistry = mock(ControlPromptRegistryService.class);
        InternalPromptReferenceController guarded = new InternalPromptReferenceController(
                authVerifier, capabilityProjectClient, mockedRegistry, objectMapper);
        HttpServletRequest request = new MockHttpServletRequest("POST", PATH);
        byte[] body = "{not-json".getBytes(StandardCharsets.UTF_8);
        doThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED, "valid Runtime internal authentication is required"))
                .when(authVerifier).requireRuntime(request, body);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> guarded.resolve(request, body));

        assertEquals(401, error.getStatusCode().value());
        verify(authVerifier).requireRuntime(request, body);
        verifyNoInteractions(capabilityProjectClient, mockedRegistry);
    }

    @Test
    void rejectsClientSuppliedProjectCodeAndInvalidRequestPayloads() {
        List<String> invalidPayloads = List.of(
                "",
                "{not-json",
                "[]",
                "null",
                "{\"projectId\":123,\"projectCode\":\"orders\",\"references\":[{\"key\":\"ab\",\"version\":1}]}",
                "{\"projectId\":123,\"code\":\"orders\",\"references\":[{\"key\":\"ab\",\"version\":1}]}",
                "{\"projectId\":123,\"references\":[{\"key\":\"ab\",\"label\":\"production\"}]}",
                "{\"projectId\":0,\"references\":[{\"key\":\"ab\",\"version\":1}]}",
                "{\"projectId\":-7,\"references\":[{\"key\":\"ab\",\"version\":1}]}",
                "{\"projectId\":\"123\",\"references\":[{\"key\":\"ab\",\"version\":1}]}",
                "{\"projectId\":123.5,\"references\":[{\"key\":\"ab\",\"version\":1}]}",
                "{\"references\":[{\"key\":\"ab\",\"version\":1}]}",
                "{\"projectId\":123,\"references\":[]}",
                "{\"projectId\":123,\"references\":[null]}",
                "{\"projectId\":123,\"references\":[{\"key\":\"\",\"version\":1}]}",
                "{\"projectId\":123,\"references\":[{\"key\":\" ab\",\"version\":1}]}",
                "{\"projectId\":123,\"references\":[{\"key\":\"AB\",\"version\":1}]}",
                "{\"projectId\":123,\"references\":[{\"key\":\"a\",\"version\":1}]}",
                "{\"projectId\":123,\"references\":[{\"key\":\"ab\",\"version\":0}]}",
                "{\"projectId\":123,\"references\":[{\"key\":\"ab\",\"version\":-1}]}",
                "{\"projectId\":123,\"references\":[{\"key\":\"ab\",\"version\":\"1\"}]}",
                "{\"projectId\":123,\"references\":[{\"key\":\"ab\",\"version\":1.5}]}",
                "{\"projectId\":123,\"references\":[{\"key\":\"ab\",\"version\":true}]}",
                "{\"projectId\":123,\"references\":[{\"key\":\"ab\",\"version\":2147483648}]}",
                "{\"projectId\":123,\"projectId\":456,\"references\":[{\"key\":\"ab\",\"version\":1}]}",
                "{\"projectId\":123,\"references\":[{\"key\":\"ab\",\"version\":1}]} trailing"
        );

        for (String payload : invalidPayloads) {
            ResponseStatusException error = assertThrows(ResponseStatusException.class,
                    () -> resolveRaw(payload),
                    "Expected 400 for payload: " + payload);
            assertEquals(400, error.getStatusCode().value(), "Payload: " + payload);
        }
        verifyNoInteractions(capabilityProjectClient);
    }

    @Test
    void enforcesReferenceCountBoundsOneToSixtyFour() throws Exception {
        when(capabilityProjectClient.getProjectById(123L))
                .thenReturn(Map.of("projectId", 123, "projectCode", "orders"));
        publish("orders", "ab", "Static text", "fallback", null, List.of("production"));

        List<Map<String, Object>> sixtyFour = new ArrayList<>();
        for (int i = 0; i < 64; i++) {
            sixtyFour.add(Map.of("key", "ab", "version", 1));
        }
        byte[] okPayload = objectMapper.writeValueAsBytes(Map.of("projectId", 123L, "references", sixtyFour));
        ResponseEntity<List<ResolvedPromptSnippet>> response = controller.resolve(
                new MockHttpServletRequest("POST", PATH), okPayload);
        assertEquals(200, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals(64, response.getBody().size());

        List<Map<String, Object>> sixtyFive = new ArrayList<>(sixtyFour);
        sixtyFive.add(Map.of("key", "ab", "version", 1));
        byte[] tooManyPayload = objectMapper.writeValueAsBytes(Map.of("projectId", 123L, "references", sixtyFive));
        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> controller.resolve(new MockHttpServletRequest("POST", PATH), tooManyPayload));
        assertEquals(400, error.getStatusCode().value());
        verify(capabilityProjectClient).getProjectById(123L);
    }

    @Test
    void enforcesProjectIsolationAndSanitizesProjectLookupErrors() {
        when(capabilityProjectClient.getProjectById(10L))
                .thenReturn(Map.of("projectId", 10, "projectCode", "alpha"));
        when(capabilityProjectClient.getProjectById(20L))
                .thenReturn(Map.of("projectId", 20, "projectCode", "beta"));
        publish("beta", "secret.prompt", "TOP_SECRET_BETA_PROMPT", "fallback", null, List.of("production"));

        ResponseStatusException crossProject = assertThrows(ResponseStatusException.class,
                () -> resolveRaw("{\"projectId\":10,\"references\":[{\"key\":\"secret.prompt\",\"version\":null}]}"));
        assertEquals(404, crossProject.getStatusCode().value());
        assertSanitized(crossProject, "beta", "secret.prompt", "TOP_SECRET_BETA_PROMPT");

        // Mismatched projectId returned by capability is rejected.
        when(capabilityProjectClient.getProjectById(30L))
                .thenReturn(Map.of("projectId", 999, "projectCode", "alpha"));
        ResponseStatusException mismatch = assertThrows(ResponseStatusException.class,
                () -> resolveRaw("{\"projectId\":30,\"references\":[{\"key\":\"ab\",\"version\":1}]}"));
        assertEquals(403, mismatch.getStatusCode().value());
        assertSanitized(mismatch, "999", "alpha");

        for (var malformed : List.of(Map.<String, Object>of("id", 30, "projectCode", "alpha"),
                Map.<String, Object>of("projectCode", "alpha"),
                Map.<String, Object>of("projectId", "30", "projectCode", "alpha"),
                Map.<String, Object>of("projectId", 30.5, "projectCode", "alpha"),
                Map.<String, Object>of("projectId", java.math.BigInteger.ONE.shiftLeft(64).add(java.math.BigInteger.valueOf(30)), "projectCode", "alpha"))) {
            when(capabilityProjectClient.getProjectById(30L)).thenReturn(malformed);
            ResponseStatusException refused = assertThrows(ResponseStatusException.class,
                    () -> resolveRaw("{\"projectId\":30,\"references\":[{\"key\":\"ab\",\"version\":1}]}"));
            assertEquals(503, refused.getStatusCode().value());
            assertSanitized(refused, "alpha");
        }

        // Capability 404 / 500 errors must not leak internal URLs or upstream bodies.
        FeignException notFoundFeign = mock(FeignException.class);
        when(notFoundFeign.status()).thenReturn(404);
        when(notFoundFeign.getMessage()).thenReturn("http://capability-internal:18605/internal/capability/projects/by-id/404");
        when(capabilityProjectClient.getProjectById(404L)).thenThrow(notFoundFeign);
        ResponseStatusException missingProject = assertThrows(ResponseStatusException.class,
                () -> resolveRaw("{\"projectId\":404,\"references\":[{\"key\":\"ab\",\"version\":1}]}"));
        assertEquals(404, missingProject.getStatusCode().value());
        assertSanitized(missingProject, "capability-internal", "18605", "404");

        FeignException serverErrorFeign = mock(FeignException.class);
        when(serverErrorFeign.status()).thenReturn(500);
        when(serverErrorFeign.getMessage()).thenReturn("SQLIntegrityConstraintViolationException internal_db_secret");
        when(capabilityProjectClient.getProjectById(500L)).thenThrow(serverErrorFeign);
        ResponseStatusException unavailable = assertThrows(ResponseStatusException.class,
                () -> resolveRaw("{\"projectId\":500,\"references\":[{\"key\":\"ab\",\"version\":1}]}"));
        assertEquals(503, unavailable.getStatusCode().value());
        assertSanitized(unavailable, "SQLIntegrity", "internal_db_secret");

        // Defense-in-depth: mismatched projectCode returned from registry service is rejected.
        ControlPromptRegistryService mockedRegistry = mock(ControlPromptRegistryService.class);
        InternalPromptReferenceController isolatedController = new InternalPromptReferenceController(
                authVerifier, capabilityProjectClient, mockedRegistry, objectMapper);
        when(mockedRegistry.getPrompt("alpha", "ab", 1, null))
                .thenReturn(view("beta", "ab", 1, null, Map.of(), "stolen", "fallback", null));
        ResponseStatusException ownershipMismatch = assertThrows(ResponseStatusException.class,
                () -> isolatedController.resolve(new MockHttpServletRequest("POST", PATH),
                        "{\"projectId\":10,\"references\":[{\"key\":\"ab\",\"version\":1}]}"
                                .getBytes(StandardCharsets.UTF_8)));
        assertEquals(403, ownershipMismatch.getStatusCode().value());
        assertSanitized(ownershipMismatch, "beta", "stolen");
    }

    @Test
    void rejectsNullVersionWithoutProductionLabelAndNeverFallsBackToLatest() {
        when(capabilityProjectClient.getProjectById(123L))
                .thenReturn(Map.of("projectId", 123, "projectCode", "orders"));
        publish("orders", "no.prod", "v1 system", "v1 user", null, null);
        publish("orders", "no.prod", "v2 staging system", "v2 user", null, List.of("staging"));

        ResponseStatusException missingProduction = assertThrows(ResponseStatusException.class,
                () -> resolveRaw("{\"projectId\":123,\"references\":[{\"key\":\"no.prod\",\"version\":null}]}"));
        assertEquals(404, missingProduction.getStatusCode().value());
        assertSanitized(missingProduction, "no.prod", "v2 staging system");

        // Explicit pinned version still resolves when production label is absent.
        ResponseEntity<List<ResolvedPromptSnippet>> pinned = resolveRaw(
                "{\"projectId\":123,\"references\":[{\"key\":\"no.prod\",\"version\":2}]}");
        assertEquals(200, pinned.getStatusCode().value());
        assertEquals(List.of(new ResolvedPromptSnippet("no.prod", 2, "v2 staging system")), pinned.getBody());

        // Defense-in-depth: if registry ever returned latest instead of production, controller rejects.
        ControlPromptRegistryService mockedRegistry = mock(ControlPromptRegistryService.class);
        InternalPromptReferenceController strictController = new InternalPromptReferenceController(
                authVerifier, capabilityProjectClient, mockedRegistry, objectMapper);
        when(mockedRegistry.getPrompt("orders", "no.prod", null, "production"))
                .thenReturn(view("orders", "no.prod", 2, "latest", Map.of("staging", 2), "latest", "user", null));
        ResponseStatusException fallbackRejected = assertThrows(ResponseStatusException.class,
                () -> strictController.resolve(new MockHttpServletRequest("POST", PATH),
                        "{\"projectId\":123,\"references\":[{\"key\":\"no.prod\",\"version\":null}]}"
                                .getBytes(StandardCharsets.UTF_8)));
        assertEquals(404, fallbackRejected.getStatusCode().value());
    }

    @Test
    void enforcesStaticSnippetRulesAndSizeLimitsWithoutLeakingTemplateContent() throws Exception {
        when(capabilityProjectClient.getProjectById(123L))
                .thenReturn(Map.of("projectId", 123, "projectCode", "orders"));

        // 1. Non-empty messagesTemplate is rejected even if systemTemplate is non-empty.
        publish("orders", "chat.messages", "Static sys", "Static user",
                List.of(new PromptMessageItem("user", "Hello")), List.of("production"));
        ResponseStatusException messagesRejected = assertThrows(ResponseStatusException.class,
                () -> resolveRaw("{\"projectId\":123,\"references\":[{\"key\":\"chat.messages\",\"version\":null}]}"));
        assertEquals(400, messagesRejected.getStatusCode().value());
        assertSanitized(messagesRejected, "Static sys", "Hello");

        // 2. Blank systemTemplate falls back to userTemplate; single braces JSON is allowed.
        publish("orders", "blank.sys", "   \n\t ", "Return JSON: {\"ok\": true}", null, List.of("production"));
        ResponseEntity<List<ResolvedPromptSnippet>> userFallback = resolveRaw(
                "{\"projectId\":123,\"references\":[{\"key\":\"blank.sys\",\"version\":null}]}");
        assertEquals(List.of(new ResolvedPromptSnippet("blank.sys", 1, "Return JSON: {\"ok\": true}")),
                userFallback.getBody());

        // 3. Empty/blank snippet (both systemTemplate and userTemplate blank) is rejected.
        ControlPromptRegistryService mockedRegistry = mock(ControlPromptRegistryService.class);
        InternalPromptReferenceController emptyCheckController = new InternalPromptReferenceController(
                authVerifier, capabilityProjectClient, mockedRegistry, objectMapper);
        when(mockedRegistry.getPrompt("orders", "empty.snippet", 1, null))
                .thenReturn(view("orders", "empty.snippet", 1, null, Map.of(), "   ", "\t\n", List.of()));
        ResponseStatusException emptyRejected = assertThrows(ResponseStatusException.class,
                () -> emptyCheckController.resolve(new MockHttpServletRequest("POST", PATH),
                        "{\"projectId\":123,\"references\":[{\"key\":\"empty.snippet\",\"version\":1}]}"
                                .getBytes(StandardCharsets.UTF_8)));
        assertEquals(400, emptyRejected.getStatusCode().value());

        // 4. Mustache/Jinja tokens {{ and {% are rejected without echoing snippet text.
        publish("orders", "tpl.mustache", "Secret rule {{ customer_name }}", "static", null, List.of("production"));
        ResponseStatusException mustacheRejected = assertThrows(ResponseStatusException.class,
                () -> resolveRaw("{\"projectId\":123,\"references\":[{\"key\":\"tpl.mustache\",\"version\":null}]}"));
        assertEquals(400, mustacheRejected.getStatusCode().value());
        assertSanitized(mustacheRejected, "Secret rule", "customer_name");

        publish("orders", "tpl.jinja", null, "{% if admin %}SECRET_ADMIN_TEXT{% endif %}", null, List.of("production"));
        ResponseStatusException jinjaRejected = assertThrows(ResponseStatusException.class,
                () -> resolveRaw("{\"projectId\":123,\"references\":[{\"key\":\"tpl.jinja\",\"version\":null}]}"));
        assertEquals(400, jinjaRejected.getStatusCode().value());
        assertSanitized(jinjaRejected, "SECRET_ADMIN_TEXT");

        // 5. Single snippet max 32768 chars, cumulative max 131072 chars.
        String exactSingleMax = "a".repeat(32_768);
        String overSingleMax = "b".repeat(32_769);
        publish("orders", "max.single", exactSingleMax, "fallback", null, List.of("production"));
        publish("orders", "over.single", overSingleMax, "fallback", null, List.of("production"));
        publish("orders", "one.char", "x", "fallback", null, List.of("production"));

        ResponseEntity<List<ResolvedPromptSnippet>> exactSingleResp = resolveRaw(
                "{\"projectId\":123,\"references\":[{\"key\":\"max.single\",\"version\":null}]}");
        assertEquals(1, exactSingleResp.getBody().size());
        assertEquals(32_768, exactSingleResp.getBody().get(0).content().length());

        ResponseStatusException overSingleErr = assertThrows(ResponseStatusException.class,
                () -> resolveRaw("{\"projectId\":123,\"references\":[{\"key\":\"over.single\",\"version\":null}]}"));
        assertEquals(400, overSingleErr.getStatusCode().value());

        // 4 * 32768 = 131072 is allowed.
        String exactTotalPayload = "{\"projectId\":123,\"references\":["
                + "{\"key\":\"max.single\",\"version\":1},"
                + "{\"key\":\"max.single\",\"version\":1},"
                + "{\"key\":\"max.single\",\"version\":1},"
                + "{\"key\":\"max.single\",\"version\":1}]}";
        ResponseEntity<List<ResolvedPromptSnippet>> exactTotalResp = resolveRaw(exactTotalPayload);
        assertEquals(4, exactTotalResp.getBody().size());

        // 4 * 32768 + 1 = 131073 is rejected atomically.
        String overTotalPayload = "{\"projectId\":123,\"references\":["
                + "{\"key\":\"max.single\",\"version\":1},"
                + "{\"key\":\"max.single\",\"version\":1},"
                + "{\"key\":\"max.single\",\"version\":1},"
                + "{\"key\":\"max.single\",\"version\":1},"
                + "{\"key\":\"one.char\",\"version\":1}]}";
        ResponseStatusException overTotalErr = assertThrows(ResponseStatusException.class,
                () -> resolveRaw(overTotalPayload));
        assertEquals(400, overTotalErr.getStatusCode().value());

        // Partial batch failure (valid first item + missing second item) rejects entire request.
        ResponseStatusException partialMissing = assertThrows(ResponseStatusException.class,
                () -> resolveRaw("{\"projectId\":123,\"references\":["
                        + "{\"key\":\"one.char\",\"version\":1},"
                        + "{\"key\":\"missing.key\",\"version\":1}]}"));
        assertEquals(404, partialMissing.getStatusCode().value());
        assertSanitized(partialMissing, "missing.key", "orders");
    }

    @Test
    void routePolicyClassifiesInternalPromptsResolveAsIndependentProtocol() {
        assertEquals(
                PlatformConsoleRoutePolicy.CredentialDomain.INDEPENDENT_PROTOCOL,
                PlatformConsoleRoutePolicy.credentialDomainFor(PATH));
        verify(capabilityProjectClient, never()).getProjectById(any());
    }

    private ResponseEntity<List<ResolvedPromptSnippet>> resolveRaw(String json) {
        return controller.resolve(
                new MockHttpServletRequest("POST", PATH),
                json.getBytes(StandardCharsets.UTF_8));
    }

    private void publish(
            String projectCode,
            String promptKey,
            String systemTemplate,
            String userTemplate,
            List<PromptMessageItem> messagesTemplate,
            List<String> labels) {
        promptRegistryService.publishVersion(new PublishPromptCommand(
                123L,
                projectCode,
                promptKey,
                promptKey,
                null,
                systemTemplate,
                userTemplate,
                messagesTemplate,
                null,
                null,
                null,
                null,
                "test",
                labels), "tester");
    }

    private static PromptVersionView view(
            String projectCode,
            String promptKey,
            int version,
            String resolvedLabel,
            Map<String, Integer> labels,
            String systemTemplate,
            String userTemplate,
            List<PromptMessageItem> messagesTemplate) {
        return new PromptVersionView(
                projectCode,
                promptKey,
                promptKey,
                version,
                resolvedLabel,
                labels,
                systemTemplate,
                userTemplate,
                messagesTemplate,
                null,
                null,
                null,
                null,
                null,
                "digest",
                "tester",
                "2026-01-01T00:00:00Z");
    }

    private static void assertSanitized(ResponseStatusException error, String... forbiddenFragments) {
        String reason = error.getReason() == null ? "" : error.getReason();
        for (String fragment : forbiddenFragments) {
            assertFalse(reason.contains(fragment),
                    "Error reason leaked sensitive fragment '" + fragment + "': " + reason);
        }
    }

    private static MockHttpServletRequestBuilder signedPost(byte[] signedBody, String nonce, byte[] sentBody) {
        String timestamp = String.valueOf(System.currentTimeMillis());
        String digest = InternalServiceHmac.bodySha256Hex(signedBody);
        String source = InternalServiceAuthHeaders.IDENTITY_SOURCE_RUNTIME_UNTRUSTED;
        String canonical = InternalServiceHmac.canonical(
                "POST", PATH, InternalServiceAuthHeaders.CALLER_RUNTIME,
                source, "default", "", timestamp, nonce, digest);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(InternalServiceAuthHeaders.CALLER, InternalServiceAuthHeaders.CALLER_RUNTIME);
        headers.put(InternalServiceAuthHeaders.TIMESTAMP, timestamp);
        headers.put(InternalServiceAuthHeaders.NONCE, nonce);
        headers.put(InternalServiceAuthHeaders.IDENTITY_SOURCE, source);
        headers.put(InternalServiceAuthHeaders.IDENTITY_TENANT_ID, "default");
        headers.put(InternalServiceAuthHeaders.IDENTITY_USER_ID, "");
        headers.put(InternalServiceAuthHeaders.BODY_SHA256, digest);
        headers.put(InternalServiceAuthHeaders.SIGNATURE, InternalServiceHmac.sign(TEST_SECRET, canonical));

        MockHttpServletRequestBuilder builder = post(PATH)
                .contentType("application/json")
                .content(sentBody);
        headers.forEach(builder::header);
        return builder;
    }

    private static final class TestNonceStore implements ControlInternalAuthNonceStore {
        private final ConcurrentHashMap<String, Long> entries = new ConcurrentHashMap<>();

        @Override
        public boolean tryConsume(
                String caller,
                String nonce,
                long nowMillis,
                long ttlSeconds,
                int maxEntries) {
            entries.entrySet().removeIf(entry -> entry.getValue() <= nowMillis);
            if (entries.size() >= maxEntries) {
                return false;
            }
            return entries.putIfAbsent(caller + ":" + nonce, nowMillis + ttlSeconds * 1000L) == null;
        }
    }
}
