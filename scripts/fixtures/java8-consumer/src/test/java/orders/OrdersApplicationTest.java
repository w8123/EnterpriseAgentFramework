package orders;

import ch.qos.logback.classic.LoggerContext;
import com.enterprise.ai.reach.sdk.annotation.ReachCapability;
import com.enterprise.ai.reach.sdk.annotation.ReachParam;
import com.enterprise.ai.reach.sdk.annotation.ReachSideEffectLevel;
import com.enterprise.ai.reach.spring.ReachAiEmbedPrincipalResolver;
import com.enterprise.ai.reach.spring.ReachCapabilityInvoker;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
    }

    @Test
    void loadsDistributedStarterInTheSelectedHost() {
        assertEquals(System.getProperty("consumer.java"), System.getProperty("java.specification.version"));
        try (ConfigurableApplicationContext context = SpringApplication.run(OrdersApplication.class,
                "--server.address=127.0.0.1", "--server.port=0", "--reachai.registry.enabled=false")) {
            assertTrue(LoggerFactory.getILoggerFactory() instanceof LoggerContext);
            assertEquals(System.getProperty("reachai.sdk.version"),
                    ReachCapabilityInvoker.class.getPackage().getImplementationVersion());
            assertEquals("order-42", context.getBean(ReachCapabilityInvoker.class)
                    .invoke("orders.lookup", Collections.singletonMap("id", "42")));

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
