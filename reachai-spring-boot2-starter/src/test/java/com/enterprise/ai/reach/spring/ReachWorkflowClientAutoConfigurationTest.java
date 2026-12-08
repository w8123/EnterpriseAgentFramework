package com.enterprise.ai.reach.spring;

import com.enterprise.ai.reach.sdk.client.ReachAiClient;
import com.enterprise.ai.reach.sdk.client.ReachAiClientConfig;
import com.enterprise.ai.reach.sdk.client.ReachWorkflowClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReachWorkflowClientAutoConfigurationTest {

    @Test
    void autoConfiguresReachAiClientAndLoadsPersistedEnrollmentCredentials(@TempDir Path tempDir) throws Exception {
        Path storePath = tempDir.resolve("demo.properties");
        Files.write(storePath,
                ("projectCode=demo\nappKey=enrolled-key\nappSecret=enrolled-secret\n").getBytes(StandardCharsets.UTF_8));
        RecordingTransport transport = new RecordingTransport();
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ReachAiRegistryAutoConfiguration.class))
                .withBean(ReachAiRegistryTransport.class, () -> transport)
                .withPropertyValues(
                        "reachai.registry.enabled=false",
                        "reachai.registry.url=https://reachai.example.com",
                        "reachai.registry.credential-store-path=" + storePath.toAbsolutePath(),
                        "reachai.project.code=demo")
                .run(context -> {
                    ReachAiClient client = context.getBean(ReachAiClient.class);
                    assertNotNull(client);
                    assertSame(context.getBean(ReachWorkflowClient.class), client.workflows());
                    ReachWorkflowClient.WorkflowExecutionResult res = client.runWorkflow(
                            "refund-flow", Collections.<String, Object>singletonMap("orderId", "ORD-9"));
                    assertTrue(res.isSuccess());
                    assertEquals("enrolled-key", transport.calls.get(0).headers.get("X-ReachAI-App-Key"));
                });
    }

    @Test
    void autoConfiguresReachWorkflowClientAndPreservesNullBodyOnGet() {
        RecordingTransport transport = new RecordingTransport();
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ReachAiRegistryAutoConfiguration.class))
                .withBean(ReachAiRegistryTransport.class, () -> transport)
                .withPropertyValues(
                        "reachai.registry.enabled=false",
                        "reachai.registry.url=https://reachai.example.com",
                        "reachai.registry.app-key=demo-key",
                        "reachai.registry.app-secret=demo-secret",
                        "reachai.project.code=demo")
                .run(context -> {
                    ReachWorkflowClient client = context.getBean(ReachWorkflowClient.class);
                    assertNotNull(client);

                    ReachWorkflowClient.WorkflowExecutionResult runResult = client.run(
                            "refund-flow", Collections.<String, Object>singletonMap("orderId", "ORD-1"));
                    assertTrue(runResult.isSuccess());
                    assertEquals("exec-101", runResult.getExecutionId());

                    ReachWorkflowClient.WorkflowExecutionResult status = client.getExecution("exec-101");
                    assertEquals("COMPLETED", status.getStatus());

                    assertEquals(2, transport.calls.size());
                    assertEquals("POST", transport.calls.get(0).method);
                    assertEquals("https://reachai.example.com/api/project-workflows/demo/run", transport.calls.get(0).url);
                    assertNotNull(transport.calls.get(0).body);
                    assertTrue(transport.calls.get(0).headers.containsKey("X-ReachAI-Signature"));

                    assertEquals("GET", transport.calls.get(1).method);
                    assertEquals("https://reachai.example.com/api/project-workflows/demo/executions/exec-101",
                            transport.calls.get(1).url);
                    assertNull(transport.calls.get(1).body, "GET must pass null body so HttpURLConnection stays GET");
                });
    }

    @Test
    void respectsCustomReachWorkflowClientBean() {
        ReachWorkflowClient custom = new ReachWorkflowClient(ReachAiClientConfig.builder()
                .endpoint("https://custom.example.com")
                .projectCode("custom")
                .appKey("k")
                .appSecret("s")
                .build());
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ReachAiRegistryAutoConfiguration.class))
                .withBean(ReachAiRegistryTransport.class, () -> (m, u, h, b) -> "{}")
                .withBean(ReachWorkflowClient.class, () -> custom)
                .withPropertyValues(
                        "reachai.registry.enabled=false",
                        "reachai.registry.url=https://reachai.example.com",
                        "reachai.registry.app-key=demo-key",
                        "reachai.registry.app-secret=demo-secret",
                        "reachai.project.code=demo")
                .run(context -> assertSame(custom, context.getBean(ReachWorkflowClient.class)));
    }

    static class RecordingTransport implements ReachAiRegistryTransport {
        final List<Call> calls = new ArrayList<Call>();

        @Override
        public String exchange(String method, String url, Map<String, String> headers, Object body) {
            calls.add(new Call(method, url, headers, body));
            return "{\"code\":200,\"data\":{\"executionId\":\"exec-101\",\"status\":\"COMPLETED\",\"success\":true,\"waiting\":false,\"answer\":\"ok\"}}";
        }
    }

    static class Call {
        final String method;
        final String url;
        final Map<String, String> headers;
        final Object body;

        Call(String method, String url, Map<String, String> headers, Object body) {
            this.method = method;
            this.url = url;
            this.headers = headers;
            this.body = body;
        }
    }
}
