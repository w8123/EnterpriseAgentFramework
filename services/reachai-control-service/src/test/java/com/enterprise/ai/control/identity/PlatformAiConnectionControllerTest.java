package com.enterprise.ai.control.identity;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PlatformAiConnectionControllerTest {
    @Test void reviewPairingRequiresAnInteractiveSessionAndCsrfProof() throws Exception {
        var pairing = mock(PlatformAiReviewSessionService.class);
        var bearer = mock(PlatformBearerAuthService.class);
        var actor = PlatformAiReviewSessionPersistenceTest.actor(42);
        var delegated = new PlatformAuthenticatedSession(actor.user(), "pai_19", actor.expiresAt(), null, null, null);
        when(bearer.resolveSessionToken("console")).thenReturn(Optional.of(actor));
        when(bearer.resolveBearerSession("Bearer simulated-delegate")).thenReturn(Optional.of(delegated));
        when(pairing.issue(actor, 19)).thenReturn(new PlatformAiReviewSessionService.Pairing(
                "rpc_fixture", LocalDateTime.now().plusMinutes(2)));
        var mvc = MockMvcBuilders.standaloneSetup(new PlatformAiConnectionController(mock(PlatformAiConnectionService.class),
                new PlatformRequestAuthorization(mock(PlatformAuthorizationService.class)), pairing))
                .addInterceptors(new PlatformConsoleAuthInterceptor(bearer,
                        new PlatformSessionCookieService(new PlatformAuthProperties()))).build();
        var cookie = new Cookie(PlatformSessionCookieService.SESSION_COOKIE_NAME, "console");
        var url = "/api/me/ai-connections/19/review-session";
        var csrf = PlatformConsoleAuthInterceptor.CSRF_HEADER;
        mvc.perform(post(url)).andExpect(status().isUnauthorized());
        mvc.perform(post(url).cookie(cookie)).andExpect(status().isForbidden());
        mvc.perform(delete(url).cookie(cookie)).andExpect(status().isForbidden());
        mvc.perform(post(url).header("Authorization", "Bearer simulated-delegate")).andExpect(status().isForbidden());
        mvc.perform(delete(url).header("Authorization", "Bearer simulated-delegate")).andExpect(status().isForbidden());
        org.mockito.Mockito.verifyNoInteractions(pairing);
        mvc.perform(post(url).cookie(cookie).header(csrf, actor.sessionId()))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("rpc_fixture")).andExpect(jsonPath("$.expiresAt").exists())
                .andExpect(jsonPath("$.ttlSeconds").isNumber()).andExpect(jsonPath("$.token").doesNotExist());
        mvc.perform(delete(url).cookie(cookie).header(csrf, actor.sessionId()))
                .andExpect(status().isNoContent()).andExpect(header().string("Cache-Control", "no-store"));
        verify(pairing).revoke(actor, 19L);
    }

    @Test
    void connectionCreationRequiresTheOwnersLoginAndCsrfProof() throws Exception {
        PlatformAiConnectionService connections = mock(PlatformAiConnectionService.class);
        PlatformBearerAuthService bearer = mock(PlatformBearerAuthService.class);
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(7L);
        PlatformAuthenticatedSession actor = new PlatformAuthenticatedSession(PlatformPrincipal.fromUser(user),
                "pls_7", LocalDateTime.now().plusHours(1), List.of(), List.of(), List.of());
        when(bearer.resolveSessionToken("browser-session")).thenReturn(Optional.of(actor));
        PlatformAiConnectionService.ConnectionView view = new PlatformAiConnectionService.ConnectionView(
                19L, "Codex", "CODEX", "rpi_hint", "ACTIVE", null, null, null, null, false);
        when(connections.create(eq(actor), any())).thenReturn(
                new PlatformAiConnectionService.CreatedConnection(view, "rpi_once"));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new PlatformAiConnectionController(connections,
                        new PlatformRequestAuthorization(mock(PlatformAuthorizationService.class)), mock(PlatformAiReviewSessionService.class)))
                .addInterceptors(new PlatformConsoleAuthInterceptor(bearer,
                        new PlatformSessionCookieService(new PlatformAuthProperties())))
                .build();
        Cookie cookie = new Cookie(PlatformSessionCookieService.SESSION_COOKIE_NAME, "browser-session");
        String json = "{\"label\":\"Codex\",\"toolKind\":\"CODEX\",\"ttlDays\":1}";

        mvc.perform(get("/api/me/ai-connections")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/me/ai-connections").cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isForbidden());
        verify(connections, never()).create(any(), any());
        mvc.perform(post("/api/me/ai-connections").cookie(cookie)
                        .header(PlatformConsoleAuthInterceptor.CSRF_HEADER, "pls_7")
                        .contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.connection.id").value(19))
                .andExpect(jsonPath("$.token").value("rpi_once"));
        verify(connections).create(eq(actor), any());
    }

    @Test
    void enableUpdateAndDeleteRequireLoginAndCsrfProof() throws Exception {
        PlatformAiConnectionService connections = mock(PlatformAiConnectionService.class);
        PlatformBearerAuthService bearer = mock(PlatformBearerAuthService.class);
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(7L);
        PlatformAuthenticatedSession actor = new PlatformAuthenticatedSession(PlatformPrincipal.fromUser(user),
                "pls_7", LocalDateTime.now().plusHours(1), List.of(), List.of(), List.of());
        when(bearer.resolveSessionToken("browser-session")).thenReturn(Optional.of(actor));
        PlatformAiConnectionService.ConnectionView view = new PlatformAiConnectionService.ConnectionView(
                19L, "已续期 Codex", "CODEX", "rpi_hint", "ACTIVE", null, null, null, null, false);
        when(connections.enable(actor, 19L)).thenReturn(view);
        when(connections.update(eq(actor), eq(19L), any())).thenReturn(view);
        when(connections.syncPermissions(actor, 19L)).thenReturn(view);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new PlatformAiConnectionController(connections,
                        new PlatformRequestAuthorization(mock(PlatformAuthorizationService.class)), mock(PlatformAiReviewSessionService.class)))
                .addInterceptors(new PlatformConsoleAuthInterceptor(bearer,
                        new PlatformSessionCookieService(new PlatformAuthProperties())))
                .build();
        Cookie cookie = new Cookie(PlatformSessionCookieService.SESSION_COOKIE_NAME, "browser-session");
        String updateJson = "{\"label\":\"已续期 Codex\",\"ttlDays\":30}";

        mvc.perform(post("/api/me/ai-connections/19/enable").cookie(cookie))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/me/ai-connections/19/sync-permissions").cookie(cookie))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/me/ai-connections/19").cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON).content(updateJson))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/me/ai-connections/19").cookie(cookie))
                .andExpect(status().isForbidden());

        mvc.perform(post("/api/me/ai-connections/19/enable").cookie(cookie)
                        .header(PlatformConsoleAuthInterceptor.CSRF_HEADER, "pls_7"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        mvc.perform(post("/api/me/ai-connections/19/sync-permissions").cookie(cookie)
                        .header(PlatformConsoleAuthInterceptor.CSRF_HEADER, "pls_7"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.permissionsOutdated").value(false));
        mvc.perform(put("/api/me/ai-connections/19").cookie(cookie)
                        .header(PlatformConsoleAuthInterceptor.CSRF_HEADER, "pls_7")
                        .contentType(MediaType.APPLICATION_JSON).content(updateJson))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.label").value("已续期 Codex"));
        mvc.perform(delete("/api/me/ai-connections/19").cookie(cookie)
                        .header(PlatformConsoleAuthInterceptor.CSRF_HEADER, "pls_7"))
                .andExpect(status().isNoContent())
                .andExpect(header().string("Cache-Control", "no-store"));
        verify(connections).enable(actor, 19L);
        verify(connections).syncPermissions(actor, 19L);
        verify(connections).update(eq(actor), eq(19L), eq(new PlatformAiConnectionService.UpdateConnection("已续期 Codex", 30)));
        verify(connections).delete(actor, 19L);
    }
}
