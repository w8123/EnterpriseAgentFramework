package com.enterprise.ai.document;

import com.enterprise.ai.common.document.DocumentWire;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import static com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class DocumentCommandControllerTest {
    private final DocumentWorkspaceService service = mock(DocumentWorkspaceService.class);
    private final String secret = UUID.randomUUID().toString();
    private final String payload = "{\"projectCode\":\"_personal\",\"command\":{\"action\":\"LIST\"}}";
    private MockMvc mvc;

    @BeforeEach void setUp() {
        var jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1"));
        jdbc.execute("CREATE TABLE document_internal_auth_nonce(nonce VARCHAR(128) PRIMARY KEY, caller VARCHAR(96), created_at TIMESTAMP)");
        mvc = MockMvcBuilders.standaloneSetup(new DocumentCommandController(service, jdbc, secret, "")).build();
    }

    private MockHttpServletRequestBuilder signed(String member, long when, String nonce) {
        String ts = Long.toString(when);
        String hash = InternalServiceHmac.bodySha256Hex(payload.getBytes(StandardCharsets.UTF_8));
        String canonical = InternalServiceHmac.canonical("POST", DocumentWire.PATH,CALLER_CONTROL,"PLATFORM","default",member,ts,nonce,hash);
        return post(DocumentWire.PATH).contentType(MediaType.APPLICATION_JSON).content(payload)
                .header(CALLER,CALLER_CONTROL).header(IDENTITY_USER_ID,member).header(IDENTITY_TENANT_ID,"default")
                .header(IDENTITY_SOURCE,"PLATFORM").header(TIMESTAMP,ts).header(NONCE,nonce)
                .header(BODY_SHA256,hash).header(SIGNATURE,InternalServiceHmac.sign(secret,canonical));
    }

    @Test void consumesTheSignedNonceOnceAndUsesTheAttestedUser() throws Exception {
        String nonce = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        when(service.execute(eq("PLATFORM"),eq("default"),eq("u"),eq("_personal"),any(JsonNode.class))).thenReturn(Map.of("documents",java.util.List.of()));
        mvc.perform(signed("u",now,nonce)).andExpect(status().isOk()).andExpect(jsonPath("$.documents").isArray());
        mvc.perform(signed("u",now,nonce)).andExpect(status().isForbidden());
        verify(service,times(1)).execute(eq("PLATFORM"),eq("default"),eq("u"),eq("_personal"),any());
    }

    @Test void rejectsChangedBytesExpiredAndUntrustedRequests() throws Exception {
        long now=System.currentTimeMillis();
        String nonce=UUID.randomUUID().toString();
        mvc.perform(signed("u",now,nonce).content(payload+" ")).andExpect(status().isForbidden());
        mvc.perform(signed("u",now-120000,nonce)).andExpect(status().isForbidden());
        mvc.perform(signed("u",now,nonce).header(IDENTITY_USER_ID,"other")).andExpect(status().isForbidden());
        mvc.perform(post(DocumentWire.PATH).contentType(MediaType.APPLICATION_JSON).content(payload)).andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }
}
