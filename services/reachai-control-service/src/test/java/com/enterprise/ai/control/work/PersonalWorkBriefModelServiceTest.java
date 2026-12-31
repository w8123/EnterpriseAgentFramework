package com.enterprise.ai.control.work;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.client.model.ControlModelCatalogClient;
import com.enterprise.ai.control.client.model.ControlModelChatClient;
import com.enterprise.ai.control.client.model.ControlModelChatClient.ChatRequest;
import com.enterprise.ai.control.client.model.ControlModelChatClient.ChatResponse;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.work.PersonalWorkBriefModelService.Option;
import com.enterprise.ai.control.work.PersonalWorkBriefModelService.Suggestion;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PersonalWorkBriefModelServiceTest {
    private static final String ID = "selected-llm";
    private static Map<String, Object> independent(Map<String, Object> fields) {
        var model = new java.util.HashMap<>(fields);
        model.put("projectCode", null);
        return model;
    }
    private static final Map<String, Object> MODEL = independent(Map.of("id", ID, "name", "可用模型", "modelType", "LLM",
            "status", "ACTIVE", "connection", Map.of("baseUrl", "internal-setting")));
    private static final Map<String, Object> PROJECT = Map.of("id", ID, "modelType", "LLM", "status", "ACTIVE",
            "projectCode", "private-workspace");
    private static final Map<String, Object> SWITCH = independent(Map.of("id", ID, "modelType", "LLM", "status", "ACTIVE",
            "defaultOptions", Map.of("fallbackInstanceIds", List.of("another-instance"))));
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final ResourceAccessService resources = mock(ResourceAccessService.class);
    private final ControlModelCatalogClient catalog = mock(ControlModelCatalogClient.class);
    private final ControlModelChatClient chat = mock(ControlModelChatClient.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final PlatformAuthenticatedSession viewer = actor(33);
    private PersonalWorkBriefModelService service;

    private static PlatformAuthenticatedSession actor(long user) {
        return new PlatformAuthenticatedSession(new PlatformPrincipal(user, "secret-user", "private-name"),
                "private-session", LocalDateTime.now().plusHours(1), List.of(), List.of(), List.of());
    }

    private static ResponseEntity<Map<String, Object>> data(Object data) {
        return ResponseEntity.ok(Map.of("code", 200, "data", data));
    }

    private static ApiResult<ChatResponse> reply(String text) {
        return ApiResult.ok(new ChatResponse(text, "private-model", "private-provider"));
    }

    private static void fallback(Suggestion result) {
        assertFalse(result.generated());
        assertNotNull(result.reason());
        assertFalse(result.reason().contains("private"));
        assertNull(result.advice());
        assertTrue(result.order().isEmpty());
    }

    @BeforeEach void start() {
        service = new PersonalWorkBriefModelService(resources, catalog, chat, mapper, now::get, 3000);
        when(resources.allows(any(), eq("MODEL"), eq(ID), eq("USE"))).thenReturn(true);
        when(catalog.get(ID)).thenReturn(data(MODEL));
    }

    @AfterEach void close() { service.close(); }

    @Test void pickerUsesBulkGrantsAndOnlyReturnsTheTwoAllowedDisplayFields() throws Exception {
        when(resources.allowedIds(viewer, "MODEL", "USE")).thenReturn(Set.of(ID, "archived", "embed"));
        when(catalog.list(null, "LLM", null)).thenReturn(data(List.of(
                PROJECT, SWITCH,
                Map.of("id", "archived", "modelType", "LLM", "status", "DISABLED"),
                Map.of("id", "embed", "modelType", "EMBEDDING", "status", "ACTIVE"),
                Map.of("id", "not-authorized", "modelType", "LLM", "status", "ACTIVE"), MODEL)));
        List<Option> choices = service.options(viewer);
        assertEquals(List.of(new Option(ID, "可用模型")), choices);
        assertFalse(mapper.writeValueAsString(choices).contains("internal-setting"));
        verify(catalog, never()).get(anyString());
        verifyNoInteractions(chat);
    }

    @Test void missingOwnerOrStatusCodeNeverAuthorizesModelUse() {
        when(catalog.get(ID)).thenReturn(data(Map.of("id", ID, "modelType", "LLM", "status", "ACTIVE")))
                .thenReturn(ResponseEntity.ok(Map.of("data", MODEL)));
        fallback(service.suggest(viewer, ID, 1, 0, 0, 0));
        fallback(service.suggest(actor(34), ID, 1, 0, 0, 0));
        verify(catalog, times(2)).get(ID);
        verifyNoInteractions(chat);
    }

    @Test void noGrantOrNoDataMakesNoInferenceAndRevealsNoCatalog() {
        assertTrue(service.options(viewer).isEmpty());
        when(resources.allows(viewer, "MODEL", ID, "USE")).thenReturn(false);
        fallback(service.suggest(viewer, ID, 1, 0, 0, 0));
        fallback(service.suggest(actor(1), "../bad", 1, 0, 0, 0));
        fallback(service.suggest(actor(2), ID, 0, 0, 0, 0));
        fallback(service.suggest(actor(3), ID, -1, 3, 1, 0));
        verifyNoInteractions(catalog, chat);
    }

    @Test void rechecksExactModelAndLiveGrantAtDispatch() {
        when(catalog.get(ID)).thenReturn(data(PROJECT), data(SWITCH),
                data(Map.of("id", "substitution", "status", "ACTIVE", "modelType", "LLM")), data(MODEL));
        for (int i = 1; i <= 3; i++) fallback(service.suggest(actor(i), ID, 1, 0, 0, 0));
        when(resources.allows(viewer, "MODEL", ID, "USE")).thenReturn(true, false);
        fallback(service.suggest(viewer, ID, 1, 0, 0, 0));
        verifyNoInteractions(chat);
    }

    @Test void onlyCountsAndStaticInstructionsGoOutAndOnlyLocalPhrasesComeBack() throws Exception {
        when(chat.chat(any())).thenReturn(reply("[\"TRIAGE\",\"PROGRESS\",\"GROUP\",\"OUTCOME\"]"));
        var out = service.suggest(viewer, ID, 7, 15, 1, 4);
        assertTrue(out.generated());
        assertNull(out.reason());
        assertEquals(List.of("todo", "follow", "report", "done"), out.order());
        for (String part : List.of("7 项待办", "1 项跟进", "15 份未读", "4 项已结束")) assertTrue(out.advice().contains(part));
        var capture = ArgumentCaptor.forClass(ChatRequest.class);
        verify(chat).chat(capture.capture());
        var request = capture.getValue();
        assertEquals(ID, request.modelInstanceId());
        assertEquals(Map.of("max_tokens", 256), request.options());
        assertEquals(2, request.messages().size());
        String wire = mapper.writeValueAsString(request);
        for (String excluded : List.of("private", "secret-user", "internal-setting", "可用模型", "tools", "projectCode")) {
            assertFalse(wire.contains(excluded));
        }
        assertTrue(wire.contains("todo=7") && wire.contains("report=15") && wire.contains("done=4"));
    }

    @Test void rejectsInventedIdsFreeTextRepeatedCategoriesMissingFactsAndReorderedTodos() {
        long user = 0;
        for (String raw : List.of("private advice", "[\"CHECK\",\"RESULTS\"] trailing",
                "[\"CHECK\",\"private data\"]", "[\"CHECK\",\"CHECK\"]", "[\"CHECK\"]",
                "[\"RESULTS\",\"CHECK\"]", "[\"CHECK\",\"PROGRESS\"]", "[\"TRIAGE\",\"RESULTS\"]",
                "[\"CHECK\",42]", "x".repeat(513))) {
            when(chat.chat(any())).thenReturn(reply(raw));
            fallback(service.suggest(actor(++user), ID, 1, 3, 0, 0));
        }
        when(chat.chat(any())).thenReturn(ApiResult.fail("private provider error"));
        fallback(service.suggest(actor(++user), ID, 1, 3, 0, 0));
        when(chat.chat(any())).thenThrow(new IllegalStateException("private upstream error"));
        fallback(service.suggest(actor(++user), ID, 1, 3, 0, 0));
    }

    @Test void limitsByUserAcrossSessionsAndSkipsEmptyCategories() {
        when(chat.chat(any())).thenReturn(reply("[\"REVIEW\"]"));
        var first = service.suggest(viewer, ID, 0, 0, 0, 8);
        assertEquals(List.of("done"), first.order());
        now.addAndGet(29_999);
        fallback(service.suggest(actor(33), ID, 0, 0, 0, 8));
        assertTrue(service.suggest(actor(34), ID, 0, 0, 0, 8).generated());
        now.incrementAndGet();
        assertTrue(service.suggest(viewer, ID, 0, 0, 0, 8).generated());
        verify(chat, times(3)).chat(any());
    }

    @Test void shedsExcessConcurrentWorkWithoutQueueingOrLeakingProviderDetails() throws Exception {
        CountDownLatch entered = new CountDownLatch(4), finish = new CountDownLatch(1);
        when(chat.chat(any())).thenAnswer(invocation -> {
            entered.countDown();
            finish.await(4, TimeUnit.SECONDS);
            return reply("[\"CHECK\"]");
        });
        var callers = Executors.newFixedThreadPool(4);
        try {
            for (int n = 1; n <= 4; n++) {
                var actor = actor(n);
                callers.submit(() -> service.suggest(actor, ID, 1, 0, 0, 0));
            }
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            var fifth = service.suggest(actor(5), ID, 1, 0, 0, 0);
            fallback(fifth);
            assertTrue(fifth.reason().contains("其他简报"));
            verify(chat, times(4)).chat(any());
        } finally {
            finish.countDown();
            callers.shutdown();
            assertTrue(callers.awaitTermination(3, TimeUnit.SECONDS));
        }
    }

    @Test void timeoutReturnsFallbackAndInterruptsBlockedCall() throws Exception {
        service.close();
        service = new PersonalWorkBriefModelService(resources, catalog, chat, mapper, now::get, 350);
        CountDownLatch interrupted = new CountDownLatch(1);
        when(chat.chat(any())).thenAnswer(invocation -> {
            try { new CountDownLatch(1).await(3, TimeUnit.SECONDS); }
            catch (InterruptedException expected) { interrupted.countDown(); }
            return reply("[\"CHECK\"]");
        });
        var out = service.suggest(viewer, ID, 1, 0, 0, 0);
        fallback(out);
        assertTrue(out.reason().contains("超时"));
        assertTrue(interrupted.await(1, TimeUnit.SECONDS));
        fallback(service.suggest(viewer, ID, 1, 0, 0, 0));
        verify(chat, times(1)).chat(any());
    }
}
