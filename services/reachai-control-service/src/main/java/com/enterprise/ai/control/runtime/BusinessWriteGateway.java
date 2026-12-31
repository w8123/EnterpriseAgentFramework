package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.agent.BusinessWriteContract;
import com.enterprise.ai.common.agent.BusinessWriteContract.Command;
import com.enterprise.ai.common.agent.BusinessWriteContract.Reply;
import com.enterprise.ai.common.agent.BusinessWriteContract.MarketCondition;
import com.enterprise.ai.common.agent.BusinessWriteContract.MarketEvidence;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity.Target;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.core.JsonParser;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** One signed POST per operation, no redirect or retry. A missing reply is never proof of failure. */
@Component
public class BusinessWriteGateway {
    private final ObjectMapper json;
    private final InternalServiceAuthSigner signer;
    private final String runtime;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public BusinessWriteGateway(ObjectMapper json, InternalServiceAuthSigner signer,
                                @Value("${services.runtime-service.url:http://localhost:18604}") String runtime) {
        this.json = json;
        this.signer = signer;
        this.runtime = runtime.replaceAll("/+$", "");
    }

    public Reply preflight(Target target, Command command) {
        return send(BusinessWriteContract.CHECK, target, command, 20);
    }

    public Reply execute(Target target, Command command) {
        return send(BusinessWriteContract.EXECUTE, target, command, 125);
    }

    private Reply send(String path, Target target, Command command, int seconds) {
        var response = post(path, BusinessWriteContract.SOURCE, target.tenant(),
                target.account().externalUserId(), command, seconds);
        try {
            return json.readValue(response, Reply.class);
        } catch (java.io.IOException invalid) {
            throw new IllegalStateException("无法核实业务系统的处理结果");
        }
    }

    String pinMarket(MarketCondition command) {
        if (command.expectedVersion() != null) throw new IllegalArgumentException();
        return market(command, BusinessWriteContract.MARKET_PIN, BusinessWriteContract.MARKET_REVIEW).version();
    }

    MarketEvidence readMarket(long user, MarketCondition command) {
        if (user <= 0 || command.expectedVersion() == null) throw new IllegalArgumentException();
        return market(command, BusinessWriteContract.MARKET_READ, "platform-user:" + user);
    }

    private MarketEvidence market(MarketCondition command, String path, String actor) {
        var bytes = post(path,BusinessWriteContract.MARKET_SOURCE,"default",actor,command,30);
        try {
            var row = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).readTree(bytes);
            if (!row.isObject() || row.size() != (row.has("value") ? 2 : 1)
                    || !row.path("version").isTextual() || (command.expectedVersion() == null ? row.hasNonNull("value")
                    : !row.path("value").isNumber() || !command.expectedVersion().equals(row.path("version").textValue())))
                throw new IllegalArgumentException();
            return new MarketEvidence(row.get("version").textValue(),
                    command.expectedVersion() == null ? null : row.get("value").decimalValue());
        } catch (java.io.IOException | RuntimeException invalid) {
            throw new IllegalStateException("无法验证市场条件");
        }
    }

    private byte[] post(String path, String source, String tenant, String actor, Object command, int seconds) {
        try {
            var bytes = json.writeValueAsBytes(command);
            var signed = signer.sign("POST", path, source, tenant, actor, bytes);
            var request = HttpRequest.newBuilder(URI.create(runtime + path)).timeout(Duration.ofSeconds(seconds))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(bytes));
            signed.forEach(request::header);
            var response = http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() == 200 && response.body().length <= 8192)
                return response.body();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (java.io.IOException unavailable) {
            // No resubmission. The request may have reached the business system.
        }
        throw new IllegalStateException("无法核实业务系统的处理结果");
    }
}
