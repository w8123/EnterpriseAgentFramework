package com.enterprise.ai.capability.internal;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;
import com.sun.net.httpserver.HttpServer;
import org.springframework.mock.env.MockEnvironment;
import static org.mockito.Mockito.RETURNS_SELF;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DefaultCapabilityHttpToolInvokerTest {

    @Test
    void neverFollowsRedirectsFromRegisteredSdkEndpoints() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger forwarded = new AtomicInteger();
        server.createContext("/sdk", exchange -> {
            exchange.getResponseHeaders().set("Location", "/other");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/other", exchange -> {
            forwarded.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            var policy = new CapabilityOutboundTransportPolicy("DEVELOPMENT_PLAINTEXT",
                    "http://runtime:18604", new MockEnvironment());
            var invoker = new DefaultCapabilityHttpToolInvoker(new RestTemplateBuilder(), policy, new ObjectMapper());
            var result = invoker.invoke(new CapabilityHttpToolInvocation("GET",
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/sdk", Map.of(), Map.of()));
            assertEquals(302, result.get("statusCode"));
            assertEquals(0, forwarded.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void appliesDeadlineAndPropagatesIdempotencyAndTraceContext() {
        RestTemplateBuilder builder = mock(RestTemplateBuilder.class, RETURNS_SELF);
        RestTemplate restTemplate = mock(RestTemplate.class);
        CapabilityOutboundTransportPolicy policy = mock(CapabilityOutboundTransportPolicy.class);
        when(builder.connectTimeout(any(Duration.class))).thenReturn(builder);
        when(builder.readTimeout(any(Duration.class))).thenReturn(builder);
        when(builder.build()).thenReturn(restTemplate);
        when(restTemplate.exchange(eq(URI.create("https://orders.example/query")), eq(HttpMethod.POST),
                any(HttpEntity.class), eq(byte[].class)))
                .thenReturn(json("{\"ok\":true}"));
        long deadline = System.currentTimeMillis() + 30_000L;
        CapabilityHttpToolInvocation invocation = new CapabilityHttpToolInvocation(
                "POST",
                "https://orders.example/query",
                Map.of("orderNo", "A001"),
                Map.of(
                        "deadlineEpochMs", deadline,
                        "idempotencyKey", "wf:inv-7",
                        "traceContext", Map.of(
                                "traceparent",
                                "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01")));

        Map<String, Object> result =
                new DefaultCapabilityHttpToolInvoker(builder, policy, new ObjectMapper()).invoke(invocation);

        assertEquals(200, result.get("statusCode"));
        assertEquals(Map.of("ok", true), result.get("body"));
        verify(policy).requireAllowed("https://orders.example/query");
        verify(builder).connectTimeout(any(Duration.class));
        verify(builder).readTimeout(any(Duration.class));
        @SuppressWarnings("rawtypes")
        ArgumentCaptor<HttpEntity> entity = ArgumentCaptor.forClass(HttpEntity.class);
        verify(restTemplate).exchange(eq(URI.create("https://orders.example/query")), eq(HttpMethod.POST),
                entity.capture(), eq(byte[].class));
        assertEquals("wf:inv-7", entity.getValue().getHeaders().getFirst("Idempotency-Key"));
        assertEquals("00-0123456789abcdef0123456789abcdef-0123456789abcdef-01",
                entity.getValue().getHeaders().getFirst("traceparent"));
    }

    @Test
    void preservesAnSdkScalarWhenMvcLabelsAnUnquotedBodyAsJson() {
        RestTemplateBuilder builder = mock(RestTemplateBuilder.class, RETURNS_SELF);
        RestTemplate restTemplate = mock(RestTemplate.class);
        CapabilityOutboundTransportPolicy policy = mock(CapabilityOutboundTransportPolicy.class);
        when(builder.build()).thenReturn(restTemplate);
        when(restTemplate.exchange(eq(URI.create("http://127.0.0.1/sdk")), eq(HttpMethod.POST),
                any(HttpEntity.class), eq(byte[].class)))
                .thenReturn(json("N-A-1024"));

        Map<String, Object> result = new DefaultCapabilityHttpToolInvoker(builder, policy, new ObjectMapper()).invoke(
                new CapabilityHttpToolInvocation("POST", "http://127.0.0.1/sdk", Map.of(),
                        Map.of("responseType", "java.lang.String")));

        assertEquals("N-A-1024", result.get("body"));
        verify(policy).requireAllowed("http://127.0.0.1/sdk");
    }

    @Test
    void rejectsTruncatedOrTrailingJsonAndUndeclaredBareText() {
        var builder = mock(RestTemplateBuilder.class, RETURNS_SELF);
        var rest = mock(RestTemplate.class);
        when(builder.build()).thenReturn(rest);
        when(rest.exchange(eq(URI.create("http://127.0.0.1/sdk")), eq(HttpMethod.POST),
                any(HttpEntity.class), eq(byte[].class)))
                .thenReturn(json("{\"token\":\"private\""), json("[1"), json("true false"), json("N-A-1024"));
        var invoker = new DefaultCapabilityHttpToolInvoker(builder, mock(CapabilityOutboundTransportPolicy.class), new ObjectMapper());
        for (String type : java.util.List.of("java.lang.String", "json", "json", "json")) {
            var error = assertThrows(CapabilityInvocationPolicyException.class, () -> invoker.invoke(
                    new CapabilityHttpToolInvocation("POST", "http://127.0.0.1/sdk", Map.of(), Map.of("responseType", type))));
            assertEquals("CAPABILITY_RESPONSE_INVALID", error.code());
            assertEquals(false, error.getMessage().contains("private"));
        }
    }

    @Test
    void decodesJsonObjectsAndScalarsOnlyWhenTheResponseIsJson() {
        RestTemplateBuilder builder = mock(RestTemplateBuilder.class, RETURNS_SELF);
        RestTemplate restTemplate = mock(RestTemplate.class);
        CapabilityOutboundTransportPolicy policy = mock(CapabilityOutboundTransportPolicy.class);
        when(builder.build()).thenReturn(restTemplate);
        when(restTemplate.exchange(eq(URI.create("http://127.0.0.1/sdk")), eq(HttpMethod.POST),
                any(HttpEntity.class), eq(byte[].class)))
                .thenReturn(json("{\"ok\":true}"), json("\"quoted\""), json("123"), json("true"),
                        response("{\"type\":\"problem\"}", MediaType.valueOf("application/problem+json")));

        assertEquals(Map.of("ok", true), invoke(builder, policy).get("body"));
        assertEquals("quoted", invoke(builder, policy).get("body"));
        assertEquals(123, invoke(builder, policy).get("body"));
        assertEquals(true, invoke(builder, policy).get("body"));
        assertEquals(Map.of("type", "problem"), invoke(builder, policy).get("body"));
    }

    @Test
    void textResponsesRemainStringsEvenWhenTheyLookLikeJsonScalarsOrObjects() {
        RestTemplateBuilder builder = mock(RestTemplateBuilder.class, RETURNS_SELF);
        RestTemplate restTemplate = mock(RestTemplate.class);
        CapabilityOutboundTransportPolicy policy = mock(CapabilityOutboundTransportPolicy.class);
        when(builder.build()).thenReturn(restTemplate);
        when(restTemplate.exchange(eq(URI.create("http://127.0.0.1/sdk")), eq(HttpMethod.POST),
                any(HttpEntity.class), eq(byte[].class)))
                .thenReturn(text("123", StandardCharsets.UTF_8), text("true", StandardCharsets.UTF_8),
                        text("{\"ok\":true}", StandardCharsets.UTF_8),
                        text("中文结果", Charset.forName("GB18030")));

        assertEquals("123", invoke(builder, policy).get("body"));
        assertEquals("true", invoke(builder, policy).get("body"));
        assertEquals("{\"ok\":true}", invoke(builder, policy).get("body"));
        assertEquals("中文结果", invoke(builder, policy).get("body"));
    }

    @Test
    void preservesNonTextNonJsonResponsesAsBytesAndTreatsEmptyResponsesAsNull() {
        RestTemplateBuilder builder = mock(RestTemplateBuilder.class, RETURNS_SELF);
        RestTemplate restTemplate = mock(RestTemplate.class);
        CapabilityOutboundTransportPolicy policy = mock(CapabilityOutboundTransportPolicy.class);
        when(builder.build()).thenReturn(restTemplate);
        byte[] binary = new byte[]{0, 1, 2, (byte) 0xff};
        when(restTemplate.exchange(eq(URI.create("http://127.0.0.1/sdk")), eq(HttpMethod.POST),
                any(HttpEntity.class), eq(byte[].class)))
                .thenReturn(ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).body(binary),
                        ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).body(new byte[0]));

        assertArrayEquals(binary, assertInstanceOf(byte[].class, invoke(builder, policy).get("body")));
        assertNull(invoke(builder, policy).get("body"));
    }

    @Test
    void rejectsAnExpiredDeadlineBeforeNetworkIo() {
        assertThrows(CapabilityInvocationPolicyException.class, () ->
                DefaultCapabilityHttpToolInvoker.remainingMillis(
                        Map.of("deadlineEpochMs", 99L), 100L));
    }

    private Map<String, Object> invoke(
            RestTemplateBuilder builder, CapabilityOutboundTransportPolicy policy) {
        return new DefaultCapabilityHttpToolInvoker(builder, policy, new ObjectMapper()).invoke(
                new CapabilityHttpToolInvocation("POST", "http://127.0.0.1/sdk", Map.of(), Map.of()));
    }

    private static ResponseEntity<byte[]> json(String response) {
        return response(response, MediaType.APPLICATION_JSON);
    }

    private static ResponseEntity<byte[]> response(String value, MediaType contentType) {
        return ResponseEntity.ok().contentType(contentType).body(value.getBytes(StandardCharsets.UTF_8));
    }

    private static ResponseEntity<byte[]> text(String response, Charset charset) {
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "plain", charset))
                .body(response.getBytes(charset));
    }
}
