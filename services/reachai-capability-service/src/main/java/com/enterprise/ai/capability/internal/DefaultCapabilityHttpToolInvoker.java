package com.enterprise.ai.capability.internal;

import lombok.RequiredArgsConstructor;
import com.enterprise.ai.common.capability.CapabilityInvocationFailureCategory;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.hc.client5.http.impl.routing.DefaultRoutePlanner;
import org.apache.hc.client5.http.impl.DefaultSchemePortResolver;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.ClientHttpRequestFactorySettings.Redirects;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.time.Duration;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

@Component
@RequiredArgsConstructor
public class DefaultCapabilityHttpToolInvoker implements CapabilityHttpToolInvoker {

    private static final Pattern SAFE_IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._:-]{1,200}");
    private static final Pattern TRACEPARENT = Pattern.compile(
            "00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}");
    private static final long MAX_OUTBOUND_TIMEOUT_MS = 600_000L;

    private final RestTemplateBuilder restTemplateBuilder;
    private final CapabilityOutboundTransportPolicy transportPolicy;
    private final ObjectMapper responseMapper;

    @Override
    public Map<String, Object> invoke(CapabilityHttpToolInvocation invocation) {
        transportPolicy.requireAllowed(invocation.url());
        URI endpoint = URI.create(invocation.url());
        var factory = ClientHttpRequestFactoryBuilder.httpComponents()
                .withConnectionManagerCustomizer(manager ->
                        manager.setDnsResolver(CapabilityOutboundTransportPolicy.endpointDns(endpoint)))
                .withHttpClientCustomizer(client -> client.disableAutomaticRetries().disableRedirectHandling()
                        .disableCookieManagement().setConnectionReuseStrategy((request, response, context) -> false)
                        .setRoutePlanner(new DefaultRoutePlanner(DefaultSchemePortResolver.INSTANCE)));
        RestTemplateBuilder requestBuilder = restTemplateBuilder.requestFactoryBuilder(factory)
                .redirects(Redirects.DONT_FOLLOW);
        Long remainingMs = remainingMillis(invocation.metadata(), System.currentTimeMillis());
        if (remainingMs != null) {
            Duration timeout = Duration.ofMillis(remainingMs);
            requestBuilder = requestBuilder
                    .connectTimeout(timeout)
                    .readTimeout(timeout);
        }
        RestTemplate restTemplate = requestBuilder.build();
        HttpMethod method = HttpMethod.valueOf(invocation.method());
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        Object configuredHeaders = invocation.metadata() == null ? null : invocation.metadata().get("headers");
        if (configuredHeaders instanceof Map<?, ?> headerMap) {
            headerMap.forEach((key, value) -> {
                if (key == null || value == null) return;
                String name = String.valueOf(key);
                if (!HttpHeaders.HOST.equalsIgnoreCase(name) && !HttpHeaders.CONTENT_LENGTH.equalsIgnoreCase(name)
                        && !HttpHeaders.TRANSFER_ENCODING.equalsIgnoreCase(name)) {
                    headers.set(name, String.valueOf(value));
                }
            });
        }
        String idempotencyKey = safeText(
                invocation.metadata() == null ? null : invocation.metadata().get("idempotencyKey"));
        if (idempotencyKey != null && SAFE_IDEMPOTENCY_KEY.matcher(idempotencyKey).matches()) {
            headers.set("Idempotency-Key", idempotencyKey);
        }
        Object rawTraceContext = invocation.metadata() == null
                ? null : invocation.metadata().get("traceContext");
        if (rawTraceContext instanceof Map<?, ?> traceContext) {
            String traceparent = safeText(traceContext.get("traceparent"));
            if (traceparent != null && TRACEPARENT.matcher(traceparent).matches()) {
                headers.set("traceparent", traceparent);
            }
        }
        Object payload = invocation.payload();
        HttpEntity<?> entity = (method == HttpMethod.GET || payload == null)
                ? new HttpEntity<>(headers)
                : new HttpEntity<>(payload, headers);
        // Some valid SDK handlers return a scalar value. Depending on Spring MVC's selected
        // message converter, that value can arrive as unquoted text despite an application/json
        // content type. Read bytes first so a scalar response remains callable instead of being
        // rejected before Capability can apply its normal result classification.
        ResponseEntity<byte[]> response = restTemplate.exchange(endpoint, method, entity, byte[].class);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("statusCode", response.getStatusCode().value());
        Object responseType = invocation.metadata() == null ? null : invocation.metadata().get("responseType");
        body.put("body", decodeResponse(response.getBody(), response.getHeaders().getContentType(),
                "java.lang.String".equals(responseType) || "string".equalsIgnoreCase(String.valueOf(responseType))));
        return body;
    }

    private Object decodeResponse(byte[] response, MediaType contentType, boolean stringResult) {
        if (response == null || response.length == 0) {
            return null;
        }
        if (isJson(contentType)) {
            try {
                return responseMapper.readerFor(Object.class)
                        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(response);
            } catch (java.io.IOException malformedJson) {
                // Spring's String converter may emit an unquoted value for an explicit String return type.
                if (stringResult && "json".equalsIgnoreCase(contentType.getSubtype())) {
                    String text = decodeText(response, contentType);
                    String stripped = text.stripLeading();
                    if (!stripped.isEmpty() && "{[\"<".indexOf(stripped.charAt(0)) < 0
                            && text.indexOf('\uFFFD') < 0 && text.chars().noneMatch(Character::isISOControl)) {
                        return text;
                    }
                }
                throw new CapabilityInvocationPolicyException("CAPABILITY_RESPONSE_INVALID",
                        CapabilityInvocationFailureCategory.RESPONSE_INVALID, "业务系统返回了无效的 JSON。");
            }
        }
        if (isText(contentType)) {
            return decodeText(response, contentType);
        }
        return response;
    }

    private static boolean isJson(MediaType contentType) {
        if (contentType == null || !"application".equalsIgnoreCase(contentType.getType())) {
            return false;
        }
        String subtype = contentType.getSubtype();
        return "json".equalsIgnoreCase(subtype)
                || subtype.toLowerCase(Locale.ROOT).endsWith("+json");
    }

    private static boolean isText(MediaType contentType) {
        return contentType != null && "text".equalsIgnoreCase(contentType.getType());
    }

    private static String decodeText(byte[] response, MediaType contentType) {
        Charset charset = contentType == null ? null : contentType.getCharset();
        return new String(response, charset == null ? StandardCharsets.UTF_8 : charset);
    }

    static Long remainingMillis(Map<String, Object> metadata, long nowEpochMs) {
        Object raw = metadata == null ? null : metadata.get("deadlineEpochMs");
        if (raw == null) return null;
        long deadline;
        try {
            deadline = raw instanceof Number number
                    ? number.longValue()
                    : Long.parseLong(String.valueOf(raw).trim());
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("Capability invocation deadline is invalid");
        }
        long remaining = deadline - nowEpochMs;
        if (remaining <= 0L) {
            throw new CapabilityInvocationPolicyException("CAPABILITY_DEADLINE_EXCEEDED",
                    CapabilityInvocationFailureCategory.TIMEOUT, "Capability invocation deadline has expired");
        }
        return Math.max(1L, Math.min(MAX_OUTBOUND_TIMEOUT_MS, remaining));
    }

    private static String safeText(Object value) {
        if (value == null) return null;
        String text = String.valueOf(value).trim();
        if (text.isEmpty() || text.indexOf('\r') >= 0 || text.indexOf('\n') >= 0) return null;
        return text;
    }
}
