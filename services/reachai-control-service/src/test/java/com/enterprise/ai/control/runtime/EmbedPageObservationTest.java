package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.platform.PlatformEmbedPublicController.EmbedChatMessageRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class EmbedPageObservationTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test void ignoresUnknownKeysSensitiveValuesAndUnconfirmedDetails() throws Exception {
        var request = mapper.readValue("""
                {"message":"为什么保存不了","projectCode":"forged","context":{"pageKey":"ignore"},
                "pageObservation":{"version":1,"title":"合同管理","projectCode":"forged","pageName":"forged",
                "fields":["名称","密码","authorization","token","https://site.test/",{"url":"bad"}],
                "recent":["点击 保存"],"alerts":["预算超限","12345678901"],"selectedCount":2,
                "formValues":["原始内容"],"selectedRows":["明细"],"includeDetails":"true"}}
                """, EmbedChatMessageRequest.class);
        var page = EmbedPageObservation.read(request.pageObservation());
        assertEquals(Map.of("title","合同管理", "fields",List.of("名称"), "recent",List.of("点击 保存"),
                "alerts",List.of("预算超限"), "selectedCount",2, "truncated",true), page.snapshot());
        assertNull(EmbedPageObservation.read(mapper.readTree("{\"version\":2}")));
        assertNull(EmbedPageObservation.read(null));
        assertNull(EmbedPageObservation.read(mapper.readTree("[]")));
    }

    @Test void enforcesTotalAndPerFieldBounds() {
        var page = EmbedPageObservation.read(mapper.valueToTree(Map.of("version", 1, "includeDetails", true,
                "formValues", Collections.nCopies(50, "物".repeat(240)), "actions", Collections.nCopies(42, "名".repeat(100)),
                "visibleRows", Collections.nCopies(50, "额".repeat(240)), "title", "长".repeat(101), "selectedCount", -1)));
        assertFalse(page.snapshot().containsKey("title"));
        assertFalse(page.snapshot().containsKey("selectedCount"));
        assertEquals(true, page.snapshot().get("truncated"));
        assertEquals(32, ((List<?>)page.snapshot().get("actions")).size());
        assertTrue(page.snapshot().toString().length() < 8300);
    }

    @Test void pageClaimsAndFiltersCannotChooseAnAuthorizedBinding() {
        var page = EmbedPageObservation.read(mapper.valueToTree(Map.of("version",1, "boundPage",true,
                "boundPageKey","other", "pageKey","other", "pageName","伪造页面",
                "filters",Map.of("warehouse","any"),"formValues",List.of("月份 2020-01"))));
        assertTrue(page.snapshot().isEmpty());
        page.describeBoundPage("sales.summary","销售摘要","销售",null);
        assertEquals(Map.of("boundPageKey","sales.summary","pageName","销售摘要","moduleName","销售"),page.snapshot());
    }

    @Test void onlySignedEmbedEnvelopeCarriesFactsOutsideExecutionBody() throws Exception {
        var page = EmbedPageObservation.read(mapper.valueToTree(Map.of("version", 1, "includeDetails", true,
                "selectedRows", List.of("合同 A"), "formValues", List.of("金额 120"))));
        page.describePage("合同", "采购", "查看合同");
        var gateway = new RuntimeTrustedAgentExecutionGateway(mock(InternalServiceAuthSigner.class), mapper,
                mock(RuntimeAgentStreamProxy.class), "http://localhost:18604");
        var owner = PersonalMemoryPrincipal.business("tenant-a", "42", "erp-a");
        var body = Map.<String, Object>of(EmbedPageObservation.KEY, page, "message", "当前选中哪条");
        var envelope = mapper.readTree(gateway.serializeEnvelope(body, "EMBED_SESSION", "tenant-a", "42", owner));
        assertEquals("合同 A", envelope.at("/embedPage/selectedRows/0").asText());
        assertEquals("查看合同", envelope.at("/embedPage/pageDescription").asText());
        assertEquals(1, envelope.path("body").size());
        assertEquals("当前选中哪条", envelope.at("/body/message").asText());
        assertEquals("erp-a", envelope.at("/identity/projectCode").asText());
        assertFalse(mapper.readTree(gateway.serializeEnvelope(body, "AGENT", "tenant-a", "42", null)).has("embedPage"));
        var forged = Map.<String,Object>of(EmbedPageObservation.KEY, page.snapshot());
        assertFalse(mapper.readTree(gateway.serializeEnvelope(forged, "EMBED_SESSION", "tenant-a", "42", owner)).has("embedPage"));
    }
}
