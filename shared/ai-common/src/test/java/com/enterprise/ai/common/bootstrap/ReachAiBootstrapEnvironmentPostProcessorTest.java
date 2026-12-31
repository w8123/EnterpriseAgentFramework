package com.enterprise.ai.common.bootstrap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.logging.DeferredLogs;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class ReachAiBootstrapEnvironmentPostProcessorTest {

    private final ReachAiBootstrapEnvironmentPostProcessor processor =
            new ReachAiBootstrapEnvironmentPostProcessor(new DeferredLogs());

    @Test
    void serviceLaunchFindsCheckoutConfigWithoutScanningArbitraryAncestors(@TempDir Path checkout) throws Exception {
        Path service = Files.createDirectories(checkout.resolve("services/reachai-model-service"));
        Path config = Files.createFile(checkout.resolve("reachai.env"));
        assertNull(ReachAiHome.nearbyConfigFile(service));
        Files.createFile(checkout.resolve("pom.xml"));
        Files.createFile(service.resolve("pom.xml"));
        assertEquals(config, ReachAiHome.nearbyConfigFile(service));
        Path parentConfig = Files.createFile(service.getParent().resolve("reachai.env"));
        assertEquals(parentConfig, ReachAiHome.nearbyConfigFile(service));
        Path local = Files.createFile(service.resolve("reachai.env"));
        assertEquals(local, ReachAiHome.nearbyConfigFile(service));
    }

    @Test
    void configFileFillsPlaceholdersButProcessEnvironmentWins(@TempDir Path home) throws Exception {
        Path config = home.resolve("reachai.env");
        Files.writeString(config, "AI_MYSQL_PASSWORD=from-file\nAI_MYSQL_HOST=file-host\n");
        MockEnvironment environment = service("reachai-model-service", home)
                .withProperty("REACHAI_CONFIG_FILE", config.toString())
                .withProperty("spring.datasource.password", "${AI_MYSQL_PASSWORD}")
                .withProperty("db.host", "${AI_MYSQL_HOST:localhost}");
        systemEnvironment(environment, Map.of("AI_MYSQL_HOST", "env-host"));

        processor.postProcessEnvironment(environment, null);

        assertEquals("from-file", environment.getProperty("spring.datasource.password"));
        assertEquals("env-host", environment.getProperty("db.host"));
    }

    @Test
    void configFileUsesEnvironmentStyleNamesForRelaxedProperties(@TempDir Path home) throws Exception {
        Path config = home.resolve("reachai.env");
        Files.writeString(config, "EAF_EMBED_TOKEN_SECRET=from-file-embed\n");
        MockEnvironment environment = service("reachai-control-service", home)
                .withProperty("REACHAI_CONFIG_FILE", config.toString());

        processor.postProcessEnvironment(environment, null);

        assertEquals("from-file-embed", environment.getProperty("eaf.embed-token.secret"));
    }

    @Test
    void retiredAliasesNoLongerInjectRuntimeProperties(@TempDir Path home) throws Exception {
        Path config = home.resolve("reachai.env");
        Files.writeString(config, "AGENT_STREAM_HEARTBEAT_INTERVAL_MS=2500\n");
        MockEnvironment environment = service("reachai-runtime-service", home)
                .withProperty("REACHAI_CONFIG_FILE", config.toString())
                .withProperty("reachai.runtime.session-memory.max-context-messages", "40");
        systemEnvironment(environment, Map.of("RUNTIME_SESSION_MEMORY_MAX_CONTEXT_MESSAGES", "12"));
        environment.getPropertySources().addFirst(new MapPropertySource(
                StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME,
                Map.of("DEBUG_STREAM_HEARTBEAT_INTERVAL_MS", "3000")));

        processor.postProcessEnvironment(environment, null);

        assertEquals("40", environment.getProperty("reachai.runtime.session-memory.max-context-messages"));
        assertNull(environment.getProperty("reachai.runtime.agent-stream.heartbeat-interval-ms"));
        assertNull(environment.getProperty("reachai.runtime.debug-stream.heartbeat-interval-ms"));
    }

    @Test
    void managedExecutorProjectAllowlistStillResolvesItsExplicitPlaceholder(@TempDir Path home) throws Exception {
        Path config = home.resolve("reachai.env");
        Files.writeString(config, "REACHAI_MANAGED_EXECUTOR_ALLOWED_PROJECTS=file-project\n");
        MockEnvironment environment = service("reachai-runtime-service", home)
                .withProperty("REACHAI_CONFIG_FILE", config.toString())
                .withProperty("reachai.runtime.managed-executor.allowed-projects",
                        "${REACHAI_MANAGED_EXECUTOR_ALLOWED_PROJECTS:}");
        systemEnvironment(environment, Map.of("REACHAI_MANAGED_EXECUTOR_ALLOWED_PROJECTS", "project-a,project-b"));

        processor.postProcessEnvironment(environment, null);

        assertEquals("project-a,project-b", environment.getProperty("reachai.runtime.managed-executor.allowed-projects"));
    }

    @Test
    void missingInstallationSecretsNeverFallBackToSharedDevelopmentValues(@TempDir Path home) {
        for (String name : ReachAiBootstrapEnvironmentPostProcessor.SERVICES) {
            MockEnvironment environment = service(name, home)
                    .withProperty("spring.datasource.url", "jdbc:h2:mem:fixture");
            processor.postProcessEnvironment(environment, null);
            for (var secret : GeneratedSecrets.SECRETS) {
                for (String property : secret.properties()) {
                    assertNull(environment.getProperty(property), name + " " + property);
                }
            }
        }
        assertFalse(Files.exists(home.resolve(ReachAiHome.SECRETS_FILE_NAME)));
    }

    @Test
    void generatedSecretsFillEmptyPlaceholdersAndExplicitValuesWin(@TempDir Path home) throws Exception {
        GeneratedSecrets.createIfAbsent(home.resolve(ReachAiHome.SECRETS_FILE_NAME));
        Map<String, Object> generated = GeneratedSecrets.load(home.resolve(ReachAiHome.SECRETS_FILE_NAME));
        MockEnvironment environment = service("reachai-control-service", home)
                .withProperty("reachai.internal.service-secret", "")
                .withProperty("eaf.embed-token.secret", "explicit-embed");

        processor.postProcessEnvironment(environment, null);

        assertEquals(generated.get("reachai.internal.service-secret"),
                environment.getProperty("reachai.internal.service-secret"));
        assertEquals("explicit-embed", environment.getProperty("eaf.embed-token.secret"));
    }

    @Test
    void kubernetesNeverUsesGeneratedSecrets(@TempDir Path home) throws Exception {
        GeneratedSecrets.createIfAbsent(home.resolve(ReachAiHome.SECRETS_FILE_NAME));
        MockEnvironment environment = service("reachai-model-service", home)
                .withProperty("KUBERNETES_SERVICE_HOST", "10.96.0.1");

        processor.postProcessEnvironment(environment, null);

        assertNull(environment.getProperty("model.credential-secret"));
    }

    @Test
    void doesNothingWithoutASecretsFileOrMysqlDatabase(@TempDir Path home) {
        MockEnvironment environment = service("reachai-model-service", home)
                .withProperty("spring.datasource.url", "jdbc:h2:mem:test");

        processor.postProcessEnvironment(environment, null);

        assertNull(environment.getProperty("model.credential-secret"));
        assertFalse(Files.exists(home.resolve(ReachAiHome.SECRETS_FILE_NAME)));
    }

    @Test
    void explicitInMemorySchemaNeverRunsTestDdlOnTheEnvironmentDatabase() {
        var environment = new MockEnvironment()
                .withProperty("spring.datasource.url", "jdbc:h2:mem:fixture;MODE=MySQL")
                .withProperty("spring.datasource.driver-class-name", "org.h2.Driver")
                .withProperty("spring.datasource.username", "sa")
                .withProperty("spring.datasource.password", "")
                .withProperty("REACHAI_DB_TYPE", "mysql")
                .withProperty("REACHAI_DB_URL", "jdbc:mysql://127.0.0.1:1/reachai_test_unreachable")
                .withProperty("REACHAI_DB_USER", "unreachable")
                .withProperty("REACHAI_DB_PASSWORD", "unused");

        ReachAiBootstrapEnvironmentPostProcessor.configureDatabase(environment);

        assertEquals("jdbc:h2:mem:fixture;MODE=MySQL", environment.getProperty("spring.datasource.url"));
        assertEquals("org.h2.Driver", environment.getProperty("spring.datasource.driver-class-name"));
        assertEquals("sa", environment.getProperty("spring.datasource.username"));
        assertEquals("", environment.getProperty("spring.datasource.password"));
    }

    @Test
    void ignoresApplicationsThatAreNotReachAiServices(@TempDir Path home) throws Exception {
        GeneratedSecrets.createIfAbsent(home.resolve(ReachAiHome.SECRETS_FILE_NAME));
        MockEnvironment environment = service("some-test-app", home);

        processor.postProcessEnvironment(environment, null);

        assertNull(environment.getProperty("reachai.internal.service-secret"));
    }

    private static MockEnvironment service(String name, Path home) {
        Path emptyConfig = home.resolve("empty.env");
        try {
            Files.writeString(emptyConfig, "");
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
        return new MockEnvironment()
                .withProperty("spring.application.name", name)
                .withProperty("REACHAI_HOME", home.toString())
                .withProperty("REACHAI_CONFIG_FILE", emptyConfig.toString());
    }

    private static void systemEnvironment(MockEnvironment environment, Map<String, Object> values) {
        environment.getPropertySources().addFirst(new MapPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, new HashMap<>(values)));
    }
}
