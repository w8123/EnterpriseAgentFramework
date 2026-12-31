package com.enterprise.ai.bizindex.controller;

import com.enterprise.ai.bizindex.service.BizIndexFixture;
import com.enterprise.ai.bizindex.template.BizSchema;
import com.enterprise.ai.common.exception.GlobalExceptionHandler;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.internalauth.KnowledgeInternalAuthFilter;
import com.enterprise.ai.internalauth.KnowledgeInternalNonceStore;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class BizIndexSignedHttpTest extends BizIndexFixture {
    private static final String SECRET = "business-index-only-internal-http-fixture";
    private static final String ROUTE = KnowledgeInternalAuthFilter.PROJECT_INGRESS_PREFIX
            + "/orders/biz-index/" + CODE + "/";

    @Test
    void signedProjectAndConsoleHaveDistinctSearchResponsesAndStrictDecimalSemantics() throws Exception {
        var nonces = mock(KnowledgeInternalNonceStore.class);
        when(nonces.tryConsume(any(), any(), any())).thenReturn(true);
        var mvc = MockMvcBuilders.standaloneSetup(new BizIndexProjectIngressController(ingest, service, search),
                        new BizIndexSearchController(search), new BizIndexController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .addFilters(new KnowledgeInternalAuthFilter(SECRET, "", 300, 1_048_576, 10_485_760, nonces,
                new com.fasterxml.jackson.databind.ObjectMapper(), new org.springframework.mock.env.MockEnvironment())).build();
        String console = KnowledgeInternalAuthFilter.BIZ_INDEX_CONSOLE_PREFIX;
        mvc.perform(signed(console, BizSchema.json(request()), true)).andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        String insert = """
                {"projectId":10,"bizId":"A","revision":1,"bizType":"order","sourceVersion":"v12",
                 "fields":{"title":"中文","price":9999999999999999.123456789012}}
                """;
        mvc.perform(signed(ROUTE + "upsert", insert, false).content("{}")).andExpect(status().isUnauthorized());
        mvc.perform(signed(ROUTE + "upsert", insert.replace(":10,", ":11,"), false)).andExpect(status().isForbidden());
        mvc.perform(signed(ROUTE + "upsert", insert, false)).andExpect(jsonPath("$.data.accepted").value(1));
        when(embeddings.embedBatch(anyString(), anyList())).thenReturn(List.of(List.of(1f, 0f)));
        worker.tick();
        mvc.perform(signed(ROUTE + "status", BizSchema.json(Map.of("projectId", 10, "bizIds", List.of("A"))), false))
                .andExpect(jsonPath("$.data.items[0].status").value("READY"));
        String query = """
                {"projectId":10,"mode":"EXACT","query":"中文","scoreThreshold":0.1,
                 "conditions":[{"field":"price","op":"EQ","value":9999999999999999.123456789012}]}
                """;
        mvc.perform(signed(ROUTE + "search", query, false)).andExpect(jsonPath("$.data.results[0].bizId").value("A"))
                .andExpect(jsonPath("$.data.results[0].sourceVersion").value("v12"))
                .andExpect(jsonPath("$.data.results[0].bizType").doesNotExist())
                .andExpect(jsonPath("$.data.results[0].matchContent").doesNotExist())
                .andExpect(jsonPath("$.data.results[0].metadata").doesNotExist());
        mvc.perform(signed(ROUTE + "search", query.replace("789012", "789011"), false))
                .andExpect(jsonPath("$.data.results").isEmpty());
        mvc.perform(signed(console + "/" + CODE + "/search", query, true))
                .andExpect(jsonPath("$.data.results[0].sourceVersion").value("v12"))
                .andExpect(jsonPath("$.data.results[0].bizType").value("order"))
                .andExpect(jsonPath("$.data.results[0].matchContent").value("订单：中文"));
    }

    private static MockHttpServletRequestBuilder signed(String path, String body, boolean console) {
        String timestamp = Long.toString(System.currentTimeMillis());
        String nonce = UUID.randomUUID().toString();
        String digest = InternalServiceHmac.bodySha256Hex(body.getBytes(StandardCharsets.UTF_8));
        String caller = InternalServiceAuthHeaders.CALLER_CONTROL;
        String source = console ? InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION
                : InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL;
        String identity = console ? TENANT : PROJECT.code();
        String actor = console ? "7" : "credential:1";
        String canonical = InternalServiceHmac.canonical("POST", path, caller, source, identity,
                actor, timestamp, nonce, digest);
        return post(path).contentType("application/json").content(body)
                .header(InternalServiceAuthHeaders.CALLER, caller)
                .header(InternalServiceAuthHeaders.IDENTITY_SOURCE, source)
                .header(InternalServiceAuthHeaders.IDENTITY_TENANT_ID, identity)
                .header(InternalServiceAuthHeaders.IDENTITY_USER_ID, actor)
                .header(InternalServiceAuthHeaders.TIMESTAMP, timestamp)
                .header(InternalServiceAuthHeaders.NONCE, nonce)
                .header(InternalServiceAuthHeaders.BODY_SHA256, digest)
                .header(InternalServiceAuthHeaders.SIGNATURE, InternalServiceHmac.sign(SECRET, canonical));
    }
}
