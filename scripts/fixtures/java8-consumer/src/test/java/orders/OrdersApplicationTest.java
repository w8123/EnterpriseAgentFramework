package orders;

import ch.qos.logback.classic.LoggerContext;
import com.enterprise.ai.reach.sdk.annotation.ReachCapability;
import com.enterprise.ai.reach.sdk.annotation.ReachParam;
import com.enterprise.ai.reach.sdk.annotation.ReachSideEffectLevel;
import com.enterprise.ai.reach.sdk.auth.ReachAiSignatureHeaders;
import com.enterprise.ai.reach.sdk.client.ReachAiPublishedTools;
import com.enterprise.ai.reach.spring.ReachAiEmbedPrincipalResolver;
import com.enterprise.ai.reach.spring.ReachAiRegistryClient;
import com.enterprise.ai.reach.spring.ReachAiRegistryProperties;
import com.enterprise.ai.reach.spring.ReachCapabilityBeanScanner;
import com.enterprise.ai.reach.spring.ReachCapabilityInvoker;
import com.enterprise.ai.reach.spring.ReachCapabilitySyncEndpoint;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootVersion;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.SpringVersion;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrdersApplicationTest {
    @SpringBootApplication
    static class OrdersApplication {
        @Bean Orders orders() { return new Orders(); }
        @Bean ReachAiEmbedPrincipalResolver anonymous() { return agentId -> null; }
    }

    public static class Orders {
        @ReachCapability(name = "orders.lookup", sideEffect = ReachSideEffectLevel.READ)
        public String lookup(@ReachParam(name = "id") String id) { return "order-" + id; }

        @ReachCapability(name = "orders.window", sideEffect = ReachSideEffectLevel.READ)
        public LocalDateTime end(@ReachParam(name = "window") LocalDateTime[] window) { return window[1]; }
    }

    public static class Filter {
        private List<Integer> ids;
        public List<Integer> getIds() { return ids; }
        public void setIds(List<Integer> values) { ids = values; }
    }

    @RestController
    static class OrdersController {
        @GetMapping("/orders")
        public Filter orders(Filter filter) { return filter; }
    }

    private static void verifyRegistration(ConfigurableApplicationContext context) {
        // Keep all registration and signed discovery traffic in this fixture.
        ReachAiRegistryProperties props = new ReachAiRegistryProperties();
        props.getRegistry().setUrl("http://127.0.0.1");
        props.getRegistry().setAppKey(UUID.randomUUID().toString());
        props.getRegistry().setAppSecret(UUID.randomUUID().toString());
        props.getProject().setCode("orders");
        List<String> calls = new ArrayList<>();
        ReachAiRegistryClient client = new ReachAiRegistryClient(props,
                context.getBean(ReachCapabilityBeanScanner.class), (method, url, headers, body) -> {
            assertEquals("POST", method);
            assertTrue(headers.containsKey(ReachAiSignatureHeaders.HEADER_SIGNATURE));
            calls.add(URI.create(url).getPath());
            if (!url.endsWith("/capabilities/sync")) return "{}";
            Map<?, ?> inventory = (Map<?, ?>) body;
            List<?> apis = (List<?>) inventory.get("httpApis");
            assertEquals(1, apis.size());
            assertEquals("/orders", ((Map<?, ?>) apis.get(0)).get("endpointPath"));
            return "{\"projectCode\":\"orders\",\"projectId\":1,\"syncId\":\"demo\",\"received\":2,"
                    + "\"httpApis\":{\"supported\":true,\"received\":1,\"observed\":1}}";
        });
        client.registerAndSync();
        assertEquals(2, client.scanAndSyncCapabilities().getCapabilityCount());
        assertEquals(Arrays.asList("/api/registry/projects/register", "/api/registry/projects/orders/instances/heartbeat",
                "/api/registry/projects/orders/capabilities/sync"), calls);
    }

    @Test
    void loadsDistributedStarterInTheSelectedHost() {
        assertEquals(System.getProperty("consumer.java"), System.getProperty("java.specification.version"));
        assertEquals(System.getProperty("consumer.boot"), SpringBootVersion.getVersion());
        if ("2.1.7.RELEASE".equals(SpringBootVersion.getVersion())) {
            assertEquals("5.1.9.RELEASE", SpringVersion.getVersion());
            assertEquals("2.9.9", new ObjectMapper().version().toString());
        }
        assertNotNull(ReachAiPublishedTools.employee(URI.create("http://127.0.0.1"), () -> "unused"));
        try (ConfigurableApplicationContext context = SpringApplication.run(OrdersApplication.class,
                "--server.address=127.0.0.1", "--server.port=0", "--reachai.registry.enabled=false")) {
            verifyRegistration(context);
            assertTrue(LoggerFactory.getILoggerFactory() instanceof LoggerContext);
            assertEquals(System.getProperty("reachai.sdk.version"),
                    ReachCapabilityInvoker.class.getPackage().getImplementationVersion());
            assertEquals("order-42", context.getBean(ReachCapabilityInvoker.class)
                    .invoke("orders.lookup", Collections.singletonMap("id", "42")));
            assertEquals(LocalDateTime.of(2026, 4, 30, 23, 59), context.getBean(ReachCapabilityInvoker.class)
                    .invoke("orders.window", Collections.singletonMap("window",
                            Arrays.asList("2026-04-01T00:00:00", "2026-04-30T23:59:00"))));

            // Exercise the disabled path in both host versions, including response construction.
            assertEquals(409, context.getBean(ReachCapabilitySyncEndpoint.class)
                    .scanDisabled().getStatusCode().value());

            // Spring 5 must be able to link the error response compiled against Spring 6.
            String url = "http://127.0.0.1:" + context.getEnvironment().getRequiredProperty("local.server.port")
                    + "/reachai/embed/token";
            HttpClientErrorException error = assertThrows(HttpClientErrorException.class,
                    () -> new RestTemplate().postForObject(url, Collections.emptyMap(), String.class));
            assertEquals(400, error.getStatusCode().value());
            assertTrue(error.getResponseBodyAsString().contains("agentId and pageInstanceId are required"));
        }
    }
}
