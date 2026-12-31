package com.enterprise.ai.reach.spring;

import com.enterprise.ai.reach.sdk.agent.ReachAgent;
import com.enterprise.ai.reach.sdk.annotation.ReachCapability;
import com.enterprise.ai.reach.sdk.annotation.ReachParam;
import com.enterprise.ai.reach.sdk.annotation.ReachSideEffectLevel;
import com.enterprise.ai.reach.sdk.auth.ReachAiProjectRequestHeaders;
import com.enterprise.ai.reach.sdk.auth.ReachAiProjectRequestSigner;
import com.enterprise.ai.reach.sdk.workflow.ReachWorkflow;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.util.StreamUtils;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import static org.junit.jupiter.api.Assertions.*;

class ReachOrderApplicationStartupTest {
    private static final String PROJECT = "orders";
    private static final String PATH = "/api/registry/projects/orders/";
    private final ObjectMapper json = new ObjectMapper();

    @Test void bootsOrderServiceAndSignsSeparateWorkflowAndAgentDeclarationsAcrossRestarts() throws Exception {
        final List<Request> received = Collections.synchronizedList(new ArrayList<Request>());
        final java.util.concurrent.Semaphore registered = new java.util.concurrent.Semaphore(0);
        HttpServer registry = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        registry.createContext("/", exchange -> {
            byte[] body = StreamUtils.copyToByteArray(exchange.getRequestBody());
            received.add(new Request(exchange.getRequestURI().getPath(), exchange.getRequestHeaders(), body));
            String result = "{}";
            if (exchange.getRequestURI().getPath().equals(PATH + "capabilities/sync")) {
                JsonNode scan = json.readTree(body);
                result = ReachAiRegistryClientTest.receipt(PROJECT, scan.path("capabilities").size(), scan.path("httpApis").size());
            }
            byte[] response = result.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            try { exchange.getResponseBody().write(response); } finally { exchange.close(); }
            if (exchange.getRequestURI().getPath().endsWith("/agents/sync")) registered.release();
        });
        registry.start();
        try {
            for (int revision : new int[]{2, 2, 1}) {
                try (ConfigurableApplicationContext context = new SpringApplicationBuilder(OrdersConfiguration.class)
                        .web(WebApplicationType.NONE).bannerMode(Banner.Mode.OFF).registerShutdownHook(false)
                        .run("--spring.config.name=isolated-orders-test", "--reachai.project.code=" + PROJECT,
                                "--reachai.registry.url=http://127.0.0.1:" + registry.getAddress().getPort(),
                                "--reachai.registry.app-key=test-orders", "--reachai.registry.app-secret=test-secret",
                                "--reachai.capability.scan-mode=ANNOTATED_ONLY", "--orders.revision=" + revision)) {
                    assertTrue(registered.tryAcquire(10, java.util.concurrent.TimeUnit.SECONDS));
                    assertFalse(context.getBean(RefundService.class).called);
                }
            }
        } finally {
            registry.stop(0);
        }
        List<Request> definitions = received.stream().filter(r -> r.path.endsWith("/agents/sync")
                || r.path.endsWith("/agent-graphs/sync")).collect(Collectors.toList());
        assertEquals(6, definitions.size());
        assertTrue(received.stream().anyMatch(r -> r.path.equals("/api/registry/projects/register")));
        for (int launch = 0; launch < 3; launch++) {
            Request workflow = definitions.get(launch * 2);
            Request agent = definitions.get(launch * 2 + 1);
            assertEquals(PATH + "agent-graphs/sync", workflow.path);
            assertEquals(PATH + "agents/sync", agent.path);
            JsonNode graphBatch = verified(workflow);
            JsonNode agentBatch = verified(agent);
            assertFalse(graphBatch.has("agents"));
            assertFalse(agentBatch.has("graphs"));
            assertEquals("refund-quote", graphBatch.at("/graphs/0/code").asText());
            JsonNode step = graphBatch.at("/graphs/0/graphSpec/nodes/0");
            assertEquals("orders.quote", step.at("/ref/name").asText());
            assertEquals("string", step.at("/inputSchema/properties/orderId/type").asText());
            assertEquals("string", step.at("/outputSchema/type").asText());
            assertEquals("after-sales", agentBatch.at("/agents/0/code").asText());
            assertEquals("先核对订单", agentBatch.at("/agents/0/instructions").asText());
            assertEquals("refund-quote", agentBatch.at("/agents/0/workflows/0").asText());
            assertEquals("1.2.0", agentBatch.at("/agents/0/skills/orders~1response").asText());
            assertEquals(launch == 2 ? 1 : 2, agentBatch.at("/agents/0/revision").asInt());
            assertEquals(launch == 2 ? 1 : 2, graphBatch.at("/graphs/0/sourceRevision").asInt());
        }
        assertNotEquals(verified(definitions.get(1)).get("syncId"), verified(definitions.get(3)).get("syncId"));
        assertEquals(verified(definitions.get(1)).get("agents"), verified(definitions.get(3)).get("agents"));
        assertEquals(verified(definitions.get(0)).get("graphs"), verified(definitions.get(2)).get("graphs"));
        List<Request> scans = received.stream().filter(r -> r.path.equals(PATH + "capabilities/sync")).collect(Collectors.toList());
        assertEquals(3, scans.size());
        JsonNode method = json.readTree(scans.get(0).body).at("/capabilities/0");
        assertEquals("orders.quote", method.path("name").asText());
        assertEquals("READ", method.path("sideEffect").asText());
        assertTrue(method.at("/metadata/businessIdentityRequired").asBoolean());
    }

    @Test void retriesOnlyUnregisteredCollectionsWhenProjectConnectivityReturns() {
        ReachAiAgentGraphClient client = org.mockito.Mockito.mock(ReachAiAgentGraphClient.class);
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        properties.getProject().setCode(PROJECT);
        OrdersConfiguration config = new OrdersConfiguration();
        ReachWorkflow<String, String> workflow = config.refundQuote(new RefundService(), 2);
        List<com.enterprise.ai.reach.sdk.graph.ReachAgentGraph> graphs = Collections.singletonList(workflow);
        List<ReachAgent> agents = Collections.singletonList(config.afterSales(workflow, 2));
        org.mockito.Mockito.when(client.sync(graphs)).thenReturn("{}");
        org.mockito.Mockito.when(client.syncAgents(agents)).thenThrow(new IllegalStateException(
                "retry", new ReachAiRegistryHttpException(503))).thenReturn("{}");
        ReachAiDefinitionRegistration registration = new ReachAiDefinitionRegistration(properties, client);
        ReachAiRegistryClient registry = org.mockito.Mockito.mock(ReachAiRegistryClient.class);
        registration.start(graphs, agents, registry);
        org.mockito.Mockito.verifyNoInteractions(client);
        registration.afterHeartbeat();
        registration.afterHeartbeat();
        registration.afterHeartbeat();
        org.mockito.Mockito.verify(client).sync(graphs);
        org.mockito.Mockito.verify(client, org.mockito.Mockito.times(2)).syncAgents(agents);

        org.mockito.Mockito.reset(client);
        org.mockito.Mockito.when(client.syncAgents(agents)).thenThrow(new IllegalStateException(
                "invalid source", new ReachAiRegistryHttpException(409)));
        org.mockito.Mockito.when(registry.registrationConfirmed()).thenReturn(true);
        registration.start(Collections.emptyList(), agents, registry);
        registration.afterHeartbeat();
        org.mockito.Mockito.verify(client).syncAgents(agents);
    }

    @Test void discoversOnlyAfterRegistrationAndRetriesTransientIntakeFailures() {
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        ReachAiRegistryClient registry = org.mockito.Mockito.mock(ReachAiRegistryClient.class);
        ReachAiDefinitionRegistration jobs = new ReachAiDefinitionRegistration(properties,
                org.mockito.Mockito.mock(ReachAiAgentGraphClient.class));
        // Existing MVC-wide projects and deployments with bean discovery disabled keep manual control.
        assertFalse(properties.getCapability().isSyncOnStartup());
        properties.getCapability().setScanMode(ReachAiRegistryProperties.ScanMode.ANNOTATED_ONLY);
        properties.getCapability().setScanBeans(false);
        jobs.start(Collections.emptyList(), Collections.emptyList(), registry);
        jobs.afterHeartbeat();
        org.mockito.Mockito.verify(registry, org.mockito.Mockito.never()).scanAndSyncCapabilities();

        properties.getCapability().setScanBeans(true);
        org.mockito.Mockito.when(registry.scanAndSyncCapabilities())
                .thenThrow(new IllegalStateException(new ReachAiRegistryHttpException(503)))
                .thenReturn(new ReachAiRegistryClient.ManualCapabilitySyncResponse("orders", 1, 0, "{}"));
        jobs.start(Collections.emptyList(), Collections.emptyList(), registry);
        org.mockito.Mockito.verify(registry, org.mockito.Mockito.never()).scanAndSyncCapabilities();
        jobs.afterHeartbeat();
        jobs.afterHeartbeat();
        jobs.afterHeartbeat();
        org.mockito.Mockito.verify(registry, org.mockito.Mockito.times(2)).scanAndSyncCapabilities();
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void reportsAgentGrantSetupWithoutLoggingTransportDetails(CapturedOutput output) {
        ReachAiAgentGraphClient client = org.mockito.Mockito.mock(ReachAiAgentGraphClient.class);
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        properties.getProject().setCode(PROJECT);
        List<ReachAgent> agents = Collections.singletonList(ReachAgent.define("after-sales")
                .instructions("Check orders").model("refund").build());
        org.mockito.Mockito.when(client.syncAgents(agents))
                .thenThrow(new IllegalStateException(new IOException("internal-url-and-secret")))
                .thenThrow(new IllegalStateException(
                        new ReachAiRegistryHttpException(403, "SDK_AGENT_MODEL_GRANT_REQUIRED")))
                .thenReturn("{}");
        ReachAiDefinitionRegistration registration = new ReachAiDefinitionRegistration(properties, client);
        ReachAiRegistryClient registry = org.mockito.Mockito.mock(ReachAiRegistryClient.class);
        org.mockito.Mockito.when(registry.registrationConfirmed()).thenReturn(true);
        ReachAgent sibling = ReachAgent.define("stock").instructions("Check stock").model("stock").build();
        registration.start(Collections.emptyList(), java.util.Arrays.asList(agents.get(0), sibling), registry);
        registration.afterHeartbeat();
        registration.afterHeartbeat();
        org.mockito.Mockito.verify(client, org.mockito.Mockito.times(2)).syncAgents(agents);
        registration.afterHeartbeat();
        registration.afterHeartbeat();
        org.mockito.Mockito.verify(client, org.mockito.Mockito.times(3)).syncAgents(agents);
        org.mockito.Mockito.verify(client).syncAgents(Collections.singletonList(sibling));
        assertTrue(output.getAll().contains("code=SDK_AGENT_MODEL_GRANT_REQUIRED"));
        assertTrue(output.getAll().contains("projects.<project>.models"));
        assertFalse(output.getAll().contains("internal-url-and-secret"));
    }

    private JsonNode verified(Request request) throws Exception {
        Headers headers = request.headers;
        String key = headers.getFirst(ReachAiProjectRequestHeaders.APP_KEY);
        assertEquals("test-orders", key);
        ReachAiProjectRequestHeaders expected = ReachAiProjectRequestSigner.sign(key, "test-secret", PROJECT, "POST",
                request.path, request.body, headers.getFirst(ReachAiProjectRequestHeaders.TIMESTAMP),
                headers.getFirst(ReachAiProjectRequestHeaders.NONCE));
        assertEquals(expected.getSignature(), headers.getFirst(ReachAiProjectRequestHeaders.SIGNATURE));
        assertEquals(expected.getBodySha256(), headers.getFirst(ReachAiProjectRequestHeaders.BODY_SHA256));
        return json.readTree(request.body);
    }

    private static final class Request {
        final String path;
        final Headers headers;
        final byte[] body;
        Request(String path, Headers headers, byte[] body) { this.path = path; this.headers = headers; this.body = body; }
    }

    @Configuration(proxyBeanMethods = false)
    @Import(ReachAiRegistryAutoConfiguration.class)
    static class OrdersConfiguration {
        @Bean RefundService refundService() { return new RefundService(); }

        @Bean ReachWorkflow<String, String> refundQuote(RefundService refunds, @Value("${orders.revision}") long revision) {
            return ReachWorkflow.define("refund-quote", String.class, String.class).revision(revision)
                    .name("退款试算").step("quote", refunds::quote).build();
        }

        @Bean ReachAgent afterSales(ReachWorkflow<String, String> refundQuote, @Value("${orders.revision}") long revision) {
            return ReachAgent.define("after-sales").revision(revision).instructions("先核对订单").model("customer-service")
                    .skill("orders/response", "1.2.0").workflow(refundQuote).build();
        }
    }

    public static class RefundService {
        private boolean called;
        @ReachCapability(name = "orders.quote", title = "退款试算", sideEffect = ReachSideEffectLevel.READ, businessIdentityRequired = true)
        public String quote(@ReachParam(name = "orderId", required = true) String id) {
            called = true;
            return id;
        }
    }
}
