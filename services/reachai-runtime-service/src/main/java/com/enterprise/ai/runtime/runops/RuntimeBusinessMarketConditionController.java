package com.enterprise.ai.runtime.runops;

import com.enterprise.ai.common.agent.BusinessWriteContract;
import com.enterprise.ai.common.agent.BusinessWriteContract.MarketCondition;
import com.enterprise.ai.common.agent.BusinessWriteContract.MarketEvidence;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.runtime.execution.market.RuntimeMarketConditions;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** A separate signed purpose prevents a release preview from invoking an external connection. */
@RestController
@RequiredArgsConstructor
public class RuntimeBusinessMarketConditionController {
    private final RuntimeMarketConditions market;
    private final ObjectMapper json;

    @PostMapping(BusinessWriteContract.MARKET_PIN)
    public MarketEvidence pin(HttpServletRequest request, @RequestBody byte[] body) {
        var q = read(request,body,true);
        try {
            return new MarketEvidence(market.pin(q.agentId(),q.agentVersion(),q.connectionId(),q.resultPath()),null);
        } catch (RuntimeException unavailable) { throw denied(); }
    }

    @PostMapping(BusinessWriteContract.MARKET_READ)
    public MarketEvidence observe(HttpServletRequest request, @RequestBody byte[] body) {
        var q = read(request,body,false);
        try {
            var result = market.read(q.agentId(),q.agentVersion(),q.connectionId(),q.resultPath(),q.expectedVersion());
            if (!q.expectedVersion().equals(result.version()) || result.value() == null) throw denied();
            return new MarketEvidence(result.version(),result.value());
        } catch (RuntimeException unavailable) { throw denied(); }
    }

    private MarketCondition read(HttpServletRequest request, byte[] body, boolean pin) {
        if (!(request.getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR) instanceof VerifiedInternalServiceAuth auth)
                || !InternalServiceAuthHeaders.CALLER_CONTROL.equals(auth.caller())
                || !BusinessWriteContract.MARKET_SOURCE.equals(auth.identitySource())
                || !"default".equals(auth.identityTenantId()) || auth.identityUserId() == null
                || !(pin ? BusinessWriteContract.MARKET_REVIEW.equals(auth.identityUserId())
                        : auth.identityUserId().matches("platform-user:[1-9][0-9]{0,18}"))
                || request.getQueryString() != null || body == null || body.length > 2048) throw denied();
        try {
            var root = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).readTree(body);
            if (!root.isObject() || !root.path("agentId").isTextual() || !root.path("agentVersion").isTextual()
                    || !root.path("connectionId").isIntegralNumber() || !root.path("connectionId").canConvertToLong()
                    || !root.path("resultPath").isTextual()
                    || (pin ? root.hasNonNull("expectedVersion") : !root.path("expectedVersion").isTextual())
                    || root.size() != (root.has("expectedVersion") ? 5 : 4)) throw denied();
            return new MarketCondition(root.get("agentId").textValue(),root.get("agentVersion").textValue(),
                    root.get("connectionId").longValue(),root.get("resultPath").textValue(),
                    root.path("expectedVersion").textValue());
        } catch (java.io.IOException | RuntimeException invalid) { throw denied(); }
    }

    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN,"无法核实已绑定的市场条件");
    }
}
