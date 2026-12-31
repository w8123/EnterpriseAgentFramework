package com.enterprise.ai.runtime.runops;

import com.enterprise.ai.common.agent.BusinessWriteContract;
import com.enterprise.ai.common.agent.BusinessWriteContract.MarketCondition;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.runtime.execution.market.RuntimeMarketConditions;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeBusinessMarketConditionControllerTest {
    private final RuntimeMarketConditions market = mock(RuntimeMarketConditions.class);
    private final ObjectMapper json = new ObjectMapper();
    private final RuntimeBusinessMarketConditionController controller = new RuntimeBusinessMarketConditionController(market,json);
    private final String pin = "a".repeat(64);
    private final MarketCondition read = new MarketCondition("bot","7",12,"data.amount",pin);

    private MockHttpServletRequest signed(String user) {
        var request = new MockHttpServletRequest();
        request.setAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR,new VerifiedInternalServiceAuth(
                InternalServiceAuthHeaders.CALLER_CONTROL,BusinessWriteContract.MARKET_SOURCE,"default",user));
        return request;
    }

    @Test void reviewCannotTriggerAProviderAndReadRequiresTheExactEvidence() throws Exception {
        var admin = signed(BusinessWriteContract.MARKET_REVIEW);
        var owner = signed("platform-user:7");
        var review = json.writeValueAsBytes(new MarketCondition("bot","7",12,"data.amount",null));
        var body = json.writeValueAsBytes(read);
        when(market.pin("bot","7",12,"data.amount")).thenReturn(pin);
        assertNull(controller.pin(admin,review).value());
        assertThrows(ResponseStatusException.class,() -> controller.observe(admin,body));
        assertThrows(ResponseStatusException.class,() -> controller.observe(owner,review));
        assertThrows(ResponseStatusException.class,() -> controller.pin(owner,review));
        verify(market,never()).read(any(),any(),anyLong(),any(),any());
        when(market.read("bot","7",12,"data.amount",pin)).thenReturn(
                new RuntimeMarketConditions.Observation(BigDecimal.TEN,pin),
                new RuntimeMarketConditions.Observation(BigDecimal.TEN,"f".repeat(64)));
        assertEquals(BigDecimal.TEN,controller.observe(owner,body).value());
        assertThrows(ResponseStatusException.class,() -> controller.observe(owner,body));
    }

    @Test void unsignedOrExtraDataNeverReachesTheMarket() throws Exception {
        var owner = signed("platform-user:7");
        var raw = json.writeValueAsString(read);
        assertThrows(ResponseStatusException.class,
                () -> controller.observe(new MockHttpServletRequest(),json.writeValueAsBytes(read)));
        for (var body : List.of(raw + " {}",raw.replaceFirst("\\{","{\"arguments\":{},"),
                raw.replaceFirst("\\{","{\"connectionId\":99,"),raw.replace("12","\"12\""))) {
            assertThrows(ResponseStatusException.class,() -> controller.observe(owner,body.getBytes(StandardCharsets.UTF_8)));
        }
        owner.setQueryString("secret=test");
        assertThrows(ResponseStatusException.class,() -> controller.observe(owner,json.writeValueAsBytes(read)));
        verifyNoInteractions(market);
    }
}
