package com.enterprise.ai.reach.spring;

import com.enterprise.ai.reach.sdk.annotation.ReachCapability;
import com.enterprise.ai.reach.sdk.annotation.ReachParam;
import com.enterprise.ai.reach.sdk.capability.ReachCapabilityDescriptor;
import com.enterprise.ai.reach.sdk.capability.ReachHttpApiDescriptor;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReachAiRegistryClientTest {

    private ReachAiRegistryProperties projectProperties(String serviceCode) {
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        properties.getRegistry().setUrl("https://reachai.example.com");
        properties.getRegistry().setAppKey("demo-key");
        properties.getRegistry().setAppSecret("demo-secret");
        properties.getProject().setCode("demo");
        properties.getProject().setBaseUrl("https://biz.example.com");
        properties.getProject().setContextPath("/quality");
        properties.getProject().setServiceCode(serviceCode);
        return properties;
    }

    @Test
    void omittedAndBlankServiceCodesUseSingleServiceInventory() throws Exception {
        ObjectMapper json = new ObjectMapper();
        for (String code : Arrays.asList(null, " \t ")) {
            RecordingTransport transport = new RecordingTransport();
            ReachHttpApiDescriptor api = new ReachHttpApiDescriptor();
            api.setSourceKey("mvc:abc");
            var scanner = new ReachCapabilityBeanScanner(new Object[0]) {
                @Override public ScanResult scanResult() {
                    return new ScanResult(List.of(), List.of(api));
                }
            };
            ReachAiRegistryClient client = new ReachAiRegistryClient(projectProperties(code), scanner, transport);
            client.registerAndSync();
            client.scanAndSyncCapabilities();

            Map<?, ?> register = transport.requests.get(0).body;
            Map<?, ?> heartbeat = transport.requests.get(1).body;
            Map<?, ?> sync = transport.requests.get(2).body;
            String expectedRegister = """
                    {"projectCode":"demo","name":"demo","environment":"default","owner":"","visibility":"PRIVATE",\
                    "baseUrl":"https://biz.example.com","contextPath":"/quality"}""";
            String expectedHeartbeat = """
                    {"instanceId":"%s","baseUrl":"https://biz.example.com","host":"%s","sdkVersion":"%s",\
                    "metadata":{"runtimePlacement":"CAPABILITY_HOST","sdkLanguage":"java","runtimeTypes":["SPRING_BOOT2_CAPABILITY_HOST"],\
                    "supportsGraph":false,"supportsTools":true,"supportsWorkflow":false}}"""
                    .formatted(heartbeat.get("instanceId"), heartbeat.get("host"), heartbeat.get("sdkVersion"));
            String expectedSync = """
                    {"syncId":"%s","source":"SDK","capabilities":[],"httpApis":[{"sourceKey":"mvc:abc",\
                    "sourceLocation":null,"businessGroups":[],"httpMethod":null,"contextPath":"/quality","endpointPath":null,\
                    "consumes":[],"produces":[],"mappingConditions":[],"parameters":[],"requestBody":null,"responses":[],\
                    "authenticationState":"UNKNOWN","authenticationSchemes":[],"requiredHeaderNames":[],"sideEffect":null}]}"""
                    .formatted(sync.get("syncId"));
            assertArrayEquals(expectedRegister.getBytes(StandardCharsets.UTF_8), json.writeValueAsBytes(register));
            assertArrayEquals(expectedHeartbeat.getBytes(StandardCharsets.UTF_8), json.writeValueAsBytes(heartbeat));
            assertArrayEquals(expectedSync.getBytes(StandardCharsets.UTF_8), json.writeValueAsBytes(sync));
            assertTrue(heartbeat.get("instanceId").toString().matches("[^:]+:[0-9a-f-]{36}"));
        }
    }

    @Test
    void serviceCodePartitionsRegistrationHeartbeatAndMvcWithoutChangingMethodFingerprints() throws Exception {
        RecordingTransport transport = new RecordingTransport();
        ReachCapabilityBeanScanner scanner = new ReachCapabilityBeanScanner(new Object[]{new AnnotatedController()});
        ReachAiRegistryClient client = new ReachAiRegistryClient(projectProperties(" Quality-Service "), scanner, transport);
        client.registerAndSync();
        client.scanAndSyncCapabilitiesFromPlatformCallback();
        assertEquals(Map.of("serviceCode", "quality-service"), transport.requests.get(0).body.get("metadata"));
        Map<?, ?> heartbeat = transport.requests.get(1).body;
        String instanceId = heartbeat.get("instanceId").toString();
        assertTrue(instanceId.matches("quality-service:.+:[0-9a-f-]{36}"));
        assertTrue(instanceId.length() <= 128);
        Map<?, ?> metadata = (Map<?, ?>) heartbeat.get("metadata");
        assertEquals("quality-service", metadata.get("serviceCode"));
        assertEquals("java", metadata.get("sdkLanguage"));
        assertEquals("/quality", metadata.get("contextPath"));
        Map<?, ?> sync = transport.requests.get(2).body;
        assertEquals("quality-service", sync.get("serviceCode"));
        Map<?, ?> api = findHttpApi((List<?>) sync.get("httpApis"), "/users/current");
        assertTrue(api.get("sourceKey").toString().matches("mvc@quality-service:[a-f0-9]{64}"));

        ReachAiRegistryClient legacy = new ReachAiRegistryClient(projectProperties(null), scanner, new RecordingTransport());
        ObjectMapper json = new ObjectMapper();
        assertArrayEquals(json.writeValueAsBytes(legacy.capabilityRegistrations(scanner.scan())),
                json.writeValueAsBytes(sync.get("capabilities")));
        assertFalse(((Map<?, ?>) findCapability((List<?>) sync.get("capabilities"), "team.current-user")
                .get("metadata")).containsKey("serviceCode"));
    }

    @Test
    void configuredInstanceIdWinsAndMvcKeysArePartitionedOnce() {
        ReachAiRegistryProperties properties = projectProperties("svc_1");
        properties.getProject().setInstanceId(" custom-id ");
        properties.getProject().setContextPath(null);
        ReachAiRegistryClient client = new ReachAiRegistryClient(properties, null, new RecordingTransport());
        assertEquals("custom-id", client.heartbeatBody().get("instanceId"));
        assertEquals("", ((Map<?, ?>) client.heartbeatBody().get("metadata")).get("contextPath"));
        ReachHttpApiDescriptor api = new ReachHttpApiDescriptor();
        assertThrows(IllegalStateException.class, () -> client.httpApiRegistrations(List.of(api)));
        for (String key : List.of("abc", "mvc:abc", "mvc@svc_1:abc")) {
            api.setSourceKey(key);
            assertEquals("mvc@svc_1:abc", client.httpApiRegistrations(List.of(api)).get(0).get("sourceKey"));
        }
    }

    @Test
    void invalidServiceCodesBlockRegistration() {
        for (String code : List.of("bad/code", "-bad", "a".repeat(65))) {
            RecordingTransport transport = new RecordingTransport();
            ReachAiRegistryClient client = new ReachAiRegistryClient(projectProperties(code), null, transport);
            assertFalse(client.isConfigured());
            assertEquals(List.of("reachai.project.service-code must match [a-z0-9][a-z0-9._-]{0,63}"),
                    client.configurationProblems());
            client.registerAndSync();
            assertTrue(transport.requests.isEmpty());
        }
    }

    @Test
    void duplicateCapabilitiesDoNotSendAnAmbiguousOrPartialInventory() {
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        properties.getRegistry().setUrl("https://reachai.example.com");
        properties.getRegistry().setAppKey("demo-key");
        properties.getRegistry().setAppSecret("demo-secret");
        properties.getProject().setCode("demo");
        properties.getProject().setBaseUrl("https://biz.example.com");
        RecordingTransport transport = new RecordingTransport();
        ReachAiRegistryClient client = new ReachAiRegistryClient(properties,
                new ReachCapabilityBeanScanner(new Object[]{new ContractCapability(), new ContractCapability()}),
                transport);

        assertThrows(IllegalStateException.class, client::scanAndSyncCapabilities);
        assertTrue(transport.requests.isEmpty());
    }

    @Test
    void registerAndSyncPostsProjectThenHeartbeatWithReachAiHeaders() {
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        properties.getRegistry().setUrl("https://reachai.example.com/");
        properties.getRegistry().setAppKey("demo-key");
        properties.getRegistry().setAppSecret("demo-secret");
        properties.getProject().setCode("demo");
        properties.getProject().setName("Demo Project");
        properties.getProject().setBaseUrl("https://biz.example.com");
        properties.getEmbed().setAllowedOrigins(Arrays.asList("http://localhost:9200"));
        properties.getEmbed().setAllowedAgentIds(Arrays.asList("team-archive-assistant"));
        properties.getEmbed().setTokenTtlSeconds(1800);

        RecordingTransport transport = new RecordingTransport();
        ReachAiRegistryClient client = new ReachAiRegistryClient(
                properties,
                new ReachCapabilityBeanScanner(new Object[]{new ContractCapability()}),
                transport);

        client.registerAndSync();

        assertEquals(2, transport.requests.size());
        RecordingTransport.Request register = transport.requests.get(0);
        assertEquals("POST", register.method);
        assertEquals("https://reachai.example.com/api/registry/projects/register", register.url);
        assertEquals("demo-key", register.headers.get("X-ReachAI-App-Key"));
        assertFalse(register.body.containsKey("appKey"));
        assertFalse(register.body.containsKey("appSecret"));
        assertNotNull(register.headers.get("X-ReachAI-Timestamp"));
        assertNotNull(register.headers.get("X-ReachAI-Nonce"));
        assertNotNull(register.headers.get("X-ReachAI-Signature"));
        assertEquals(4, register.headers.size());
        assertEquals("demo", register.body.get("projectCode"));
        assertEquals("Demo Project", register.body.get("name"));
        assertEquals(Arrays.asList("http://localhost:9200"), register.body.get("allowedOrigins"));
        assertEquals(Arrays.asList("team-archive-assistant"), register.body.get("allowedAgentIds"));
        assertEquals(1800, register.body.get("tokenTtlSeconds"));

        RecordingTransport.Request heartbeat = transport.requests.get(1);
        assertEquals("POST", heartbeat.method);
        assertEquals("https://reachai.example.com/api/registry/projects/demo/instances/heartbeat", heartbeat.url);
        assertNotNull(heartbeat.body.get("instanceId"));
        Map<?, ?> metadata = (Map<?, ?>) heartbeat.body.get("metadata");
        assertEquals("CAPABILITY_HOST", metadata.get("runtimePlacement"));
        assertEquals(Boolean.TRUE, metadata.get("supportsTools"));
        assertNull(metadata.get("capabilityCount"));
    }

    @Test
    void registerAndSyncDoesNothingWhenRegistrySecretIsMissing() {
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        properties.getRegistry().setUrl("https://reachai.example.com");
        properties.getRegistry().setAppKey("demo-key");
        properties.getProject().setCode("demo");

        RecordingTransport transport = new RecordingTransport();
        ReachAiRegistryClient client = new ReachAiRegistryClient(
                properties,
                new ReachCapabilityBeanScanner(new Object[]{new ContractCapability()}),
                transport);

        client.registerAndSync();

        assertEquals(0, transport.requests.size());
    }

    @Test
    void enrollmentTokenRegistersOnceThenPersistsAndReusesGeneratedCredential() throws Exception {
        Path store = Files.createTempDirectory("reachai-registry-test").resolve("credential.properties");
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        properties.getRegistry().setUrl("https://reachai.example.com");
        properties.getRegistry().setEnrollmentToken("ren_once");
        properties.getRegistry().setCredentialStorePath(store.toString());
        properties.getProject().setCode("orders");
        properties.getProject().setName("Orders");
        properties.getProject().setBaseUrl("https://orders.example.com");
        EnrollmentTransport transport = new EnrollmentTransport();

        ReachAiRegistryClient client = new ReachAiRegistryClient(
                properties, new ReachCapabilityBeanScanner(new Object[0]), transport);
        client.registerAndSync();

        assertEquals(2, transport.requests.size());
        RecordingTransport.Request registration = transport.requests.get(0);
        assertEquals("ren_once", registration.headers.get(ReachAiRegistryClient.ENROLLMENT_TOKEN_HEADER));
        assertEquals(1, registration.headers.size());
        assertFalse(registration.body.containsKey("appKey"));
        assertFalse(registration.body.containsKey("appSecret"));
        RecordingTransport.Request heartbeat = transport.requests.get(1);
        assertEquals("rak_generated", heartbeat.headers.get("X-ReachAI-App-Key"));
        assertNotNull(heartbeat.headers.get("X-ReachAI-Signature"));
        assertEquals("rak_generated", properties.getRegistry().getAppKey());
        assertEquals("ras_generated", properties.getRegistry().getAppSecret());

        ReachAiRegistryProperties restartProperties = new ReachAiRegistryProperties();
        restartProperties.getRegistry().setUrl("https://reachai.example.com");
        restartProperties.getRegistry().setCredentialStorePath(store.toString());
        restartProperties.getProject().setCode("orders");
        restartProperties.getProject().setBaseUrl("https://orders.example.com");
        RecordingTransport restartTransport = new RecordingTransport();
        ReachAiRegistryClient restarted = new ReachAiRegistryClient(
                restartProperties, new ReachCapabilityBeanScanner(new Object[0]), restartTransport);

        assertEquals("rak_generated", restartProperties.getRegistry().getAppKey());
        assertEquals("ras_generated", restartProperties.getRegistry().getAppSecret());
        restarted.registerAndSync();
        assertEquals("rak_generated", restartTransport.requests.get(0).headers.get("X-ReachAI-App-Key"));
    }

    @Test
    void registerAndSyncDoesNotScanOrSyncCapabilitiesByDefault() {
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        properties.getRegistry().setUrl("https://reachai.example.com");
        properties.getRegistry().setAppKey("demo-key");
        properties.getRegistry().setAppSecret("demo-secret");
        properties.getProject().setCode("demo");
        properties.getProject().setBaseUrl("https://biz.example.com");

        CountingScanner scanner = new CountingScanner();
        RecordingTransport transport = new RecordingTransport();
        ReachAiRegistryClient client = new ReachAiRegistryClient(properties, scanner, transport);

        client.registerAndSync();

        assertEquals(2, transport.requests.size());
        assertEquals(0, scanner.scanCalls);
        RecordingTransport.Request heartbeat = transport.requests.get(1);
        Map<?, ?> metadata = (Map<?, ?>) heartbeat.body.get("metadata");
        assertNull(metadata.get("capabilityCount"));
    }

    @Test
    void disabledAndMissingScannersDoNotSendAnEmptyInventory() {
        ReachAiRegistryProperties properties = projectProperties("quality");
        RecordingTransport transport = new RecordingTransport();
        properties.getCapability().setScanBeans(false);
        ReachAiRegistryClient client = new ReachAiRegistryClient(properties,
                new ReachCapabilityBeanScanner(null, properties), transport);
        assertThrows(ReachAiRegistryClient.ScanDisabledException.class, client::scanAndSyncCapabilities);
        assertThrows(ReachAiRegistryClient.ScanDisabledException.class, client::scanAndSyncCapabilitiesFromPlatformCallback);
        properties.getCapability().setScanBeans(true);
        ReachAiRegistryClient missing = new ReachAiRegistryClient(properties, null, transport);
        assertThrows(ReachAiRegistryClient.ScanDisabledException.class, missing::scanAndSyncCapabilities);
        assertTrue(transport.requests.isEmpty());
        ReachAiRegistryClient empty = new ReachAiRegistryClient(properties,
                new ReachCapabilityBeanScanner(new Object[0]), transport);
        empty.scanAndSyncCapabilitiesFromPlatformCallback();
        assertEquals(1, transport.requests.size());
        assertEquals(List.of(), transport.requests.get(0).body.get("capabilities"));
        assertEquals(List.of(), transport.requests.get(0).body.get("httpApis"));
    }

    @Test
    void incompleteScannerOutputNeverWithdrawsExistingMethods() {
        var transport = new RecordingTransport();
        var scanner = new ReachCapabilityBeanScanner(new Object[0]) {
            @Override public ScanResult scanResult() {
                return new ScanResult(List.of(new ReachCapabilityDescriptor()), List.of());
            }
        };
        var client = new ReachAiRegistryClient(projectProperties("quality"), scanner, transport);
        assertThrows(IllegalStateException.class, client::scanAndSyncCapabilitiesFromPlatformCallback);
        assertTrue(transport.requests.isEmpty());
    }

    @Test
    void scanAndSyncCapabilitiesScansBeansAndPostsToRegistry() {
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        properties.getRegistry().setUrl("https://reachai.example.com");
        properties.getRegistry().setAppKey("demo-key");
        properties.getRegistry().setAppSecret("demo-secret");
        properties.getProject().setCode("demo");
        properties.getProject().setBaseUrl("https://biz.example.com");

        CountingScanner scanner = new CountingScanner();
        RecordingTransport transport = new RecordingTransport();
        ReachAiRegistryClient client = new ReachAiRegistryClient(properties, scanner, transport);

        ReachAiRegistryClient.ManualCapabilitySyncResponse response = client.scanAndSyncCapabilities();

        assertEquals(1, scanner.scanCalls);
        assertEquals(1, response.getCapabilityCount());
        assertEquals(0, response.getHttpApiCount());
        assertEquals(1, transport.requests.size());
        RecordingTransport.Request sync = transport.requests.get(0);
        assertEquals("POST", sync.method);
        assertEquals("https://reachai.example.com/api/registry/projects/demo/capabilities/sync", sync.url);
        assertEquals("SDK", sync.body.get("source"));
        assertFalse(sync.body.containsKey("apply"));
        List<?> capabilities = (List<?>) sync.body.get("capabilities");
        assertEquals(1, capabilities.size());
        assertEquals(Collections.emptyList(), sync.body.get("httpApis"));
        Map<?, ?> metadata = (Map<?, ?>) ((Map<?, ?>) capabilities.get(0)).get("metadata");
        assertEquals("BUSINESS_METHOD", metadata.get("assetType"));
        assertEquals(Boolean.TRUE, metadata.get("declared"));
        assertEquals("ReachCapability", metadata.get("source"));
        assertEquals("/reachai/capabilities/contract.query/invoke", ((Map<?, ?>) capabilities.get(0)).get("endpointPath"));
    }

    @Test
    void callbackScanMarksTheSnapshotSourceSeparatelyFromStartupSync() {
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        properties.getRegistry().setUrl("https://reachai.example.com");
        properties.getRegistry().setAppKey("demo-key");
        properties.getRegistry().setAppSecret("demo-secret");
        properties.getProject().setCode("demo");

        RecordingTransport transport = new RecordingTransport();
        ReachAiRegistryClient client = new ReachAiRegistryClient(
                properties, new CountingScanner(), transport);

        client.scanAndSyncCapabilitiesFromPlatformCallback();

        assertEquals("SDK_CALLBACK", transport.requests.get(0).body.get("source"));
    }

    @Test
    void registerAndSyncDoesNotBreakApplicationStartupWhenRegistryIsUnavailable() {
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        properties.getRegistry().setUrl("https://reachai.example.com");
        properties.getRegistry().setAppKey("demo-key");
        properties.getRegistry().setAppSecret("demo-secret");
        properties.getProject().setCode("demo");

        ReachAiRegistryClient client = new ReachAiRegistryClient(
                properties,
                new ReachCapabilityBeanScanner(new Object[]{new ContractCapability()}),
                new FailingTransport());

        assertDoesNotThrow(client::registerAndSync);
        assertDoesNotThrow(client::markOffline);
    }

    @Test
    void markOfflinePostsInstanceIdWithSignedHeadersAndResetsConfirmation() {
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        properties.getRegistry().setUrl("https://reachai.example.com/");
        properties.getRegistry().setAppKey("demo-key");
        properties.getRegistry().setAppSecret("demo-secret");
        properties.getProject().setCode("demo");
        properties.getProject().setInstanceId("inst-java-1");

        RecordingTransport transport = new RecordingTransport();
        ReachAiRegistryClient client = new ReachAiRegistryClient(
                properties,
                new ReachCapabilityBeanScanner(new Object[0]),
                transport);

        client.registerAndSync();
        assertTrue(client.registrationConfirmed());

        client.markOffline();

        assertFalse(client.registrationConfirmed());
        assertEquals(3, transport.requests.size());
        RecordingTransport.Request offline = transport.requests.get(2);
        assertEquals("POST", offline.method);
        assertEquals("https://reachai.example.com/api/registry/projects/demo/instances/offline", offline.url);
        assertEquals("demo-key", offline.headers.get("X-ReachAI-App-Key"));
        assertNotNull(offline.headers.get("X-ReachAI-Signature"));
        assertEquals("inst-java-1", offline.body.get("instanceId"));
    }

    @Test
    void scanAndSyncCapabilitiesPlacesPlainSpringMvcControllerEndpointsInHttpApisOnly() {
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        properties.getRegistry().setUrl("https://reachai.example.com");
        properties.getRegistry().setAppKey("demo-key");
        properties.getRegistry().setAppSecret("demo-secret");
        properties.getProject().setCode("demo");
        properties.getProject().setBaseUrl("https://biz.example.com");

        RecordingTransport transport = new RecordingTransport();
        ReachAiRegistryClient client = new ReachAiRegistryClient(
                properties,
                new ReachCapabilityBeanScanner(new Object[]{new PlainController()}),
                transport);

        client.scanAndSyncCapabilities();

        RecordingTransport.Request sync = transport.requests.get(0);
        List<?> capabilities = (List<?>) sync.body.get("capabilities");
        assertEquals(0, capabilities.size());
        List<?> httpApis = (List<?>) sync.body.get("httpApis");
        assertEquals(2, httpApis.size());

        Map<?, ?> getItem = findHttpApi(httpApis, "/plain/getStatus");
        assertEquals("GET", getItem.get("httpMethod"));
        assertEquals("/plain/getStatus", getItem.get("endpointPath"));
        assertEquals("UNKNOWN", getItem.get("authenticationState"));
        assertTrue(((String) getItem.get("sourceKey")).startsWith("mvc:"));

        Map<?, ?> postItem = findHttpApi(httpApis, "/plain/create");
        assertEquals("POST", postItem.get("httpMethod"));
        assertEquals("/plain/create", postItem.get("endpointPath"));
        Map<?, ?> requestBody = (Map<?, ?>) postItem.get("requestBody");
        assertEquals("BODY", requestBody.get("location"));
    }

    @Test
    void dualDeclarationReportsBusinessMethodAndMvcOperationInSeparateArrays() {
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        properties.getRegistry().setUrl("https://reachai.example.com");
        properties.getRegistry().setAppKey("demo-key");
        properties.getRegistry().setAppSecret("demo-secret");
        properties.getProject().setCode("demo");
        properties.getProject().setBaseUrl("https://biz.example.com");

        RecordingTransport transport = new RecordingTransport();
        ReachAiRegistryClient client = new ReachAiRegistryClient(
                properties,
                new ReachCapabilityBeanScanner(new Object[]{new AnnotatedController()}),
                transport);

        client.scanAndSyncCapabilities();

        List<?> capabilities = (List<?>) transport.requests.get(0).body.get("capabilities");
        assertEquals(1, capabilities.size());
        Map<?, ?> capability = findCapability(capabilities, "team.current-user");
        assertEquals(
                "/reachai/capabilities/team.current-user/invoke",
                capability.get("endpointPath"));
        Map<?, ?> metadata = (Map<?, ?>) capability.get("metadata");
        assertEquals(Boolean.TRUE, metadata.get("declared"));
        assertEquals("ReachCapability", metadata.get("source"));
        assertEquals("BUSINESS_METHOD", metadata.get("assetType"));
        assertEquals(Boolean.TRUE, metadata.get("businessIdentityRequired"));
        List<?> httpApis = (List<?>) transport.requests.get(0).body.get("httpApis");
        assertEquals(1, httpApis.size());
        assertEquals("GET", findHttpApi(httpApis, "/users/current").get("httpMethod"));
    }

    @Test
    void heartbeatReportsOnlyLocallyServedVersionedRoutesAndKeepsReplicasDistinct() {
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        ReachCapabilityInvoker invoker = new ReachCapabilityInvoker(new Object[]{new VersionedCapability(), new ContractCapability()});
        ReachAiRegistryClient first = new ReachAiRegistryClient(properties, null, new RecordingTransport(), invoker);
        ReachAiRegistryClient second = new ReachAiRegistryClient(properties, null, new RecordingTransport(), null);
        Map<?, ?> metadata = (Map<?, ?>) first.heartbeatBody().get("metadata");
        assertEquals(Collections.singletonMap("contract.quote", "policy-v2"), metadata.get("methodRevisions"));
        assertTrue(invoker.servesRevision("contract.quote", "policy-v2"));
        assertFalse(invoker.servesRevision("contract.quote", "policy-v1"));
        assertEquals(first.heartbeatBody().get("instanceId"), first.heartbeatBody().get("instanceId"));
        assertFalse(first.heartbeatBody().get("instanceId").equals(second.heartbeatBody().get("instanceId")));
        assertFalse(((Map<?, ?>) second.heartbeatBody().get("metadata")).containsKey("methodRevisions"));

        properties.getProject().setInstanceId("replica-a");
        ReachCapabilityInvoker invalid = new ReachCapabilityInvoker(new Object[]{new VersionedCapability(), new VersionedCapability()});
        Map<String, Object> failed = new ReachAiRegistryClient(properties, null, new RecordingTransport(), invalid).heartbeatBody();
        assertEquals("replica-a", failed.get("instanceId"));
        assertFalse(((Map<?, ?>) failed.get("metadata")).containsKey("methodRevisions"));
    }

    static class VersionedCapability {
        @ReachCapability(name = "contract.quote", title = "Quote", implementationRevision = "policy-v2")
        public String quote() { return "ok"; }
    }

    static class ContractCapability {
        @ReachCapability(name = "contract.query", title = "Query contract")
        public String query(@ReachParam(description = "Contract number", required = true) String contractNo) {
            return contractNo;
        }
    }

    private Map<?, ?> findCapability(List<?> capabilities, String name) {
        for (Object item : capabilities) {
            Map<?, ?> map = (Map<?, ?>) item;
            if (name.equals(map.get("name"))) {
                return map;
            }
        }
        throw new AssertionError("capability not found: " + name);
    }

    private Map<?, ?> findHttpApi(List<?> httpApis, String endpointPath) {
        for (Object item : httpApis) {
            Map<?, ?> map = (Map<?, ?>) item;
            if (endpointPath.equals(map.get("endpointPath"))) {
                return map;
            }
        }
        throw new AssertionError("HTTP API not found: " + endpointPath);
    }

    static class CountingScanner extends ReachCapabilityBeanScanner {
        private int scanCalls;

        CountingScanner() {
            super(new Object[0]);
        }

        @Override
        public ScanResult scanResult() {
            scanCalls++;
            ReachCapabilityDescriptor descriptor = new ReachCapabilityDescriptor();
            descriptor.setName("contract.query");
            descriptor.setTitle("Query contract");
            descriptor.setReturnType("java.lang.String");
            return new ScanResult(Collections.singletonList(descriptor), Collections.emptyList());
        }
    }

    @RestController
    @RequestMapping("/plain")
    static class PlainController {
        @GetMapping("/getStatus")
        public String getStatus(@RequestParam(required = false) String keyword) {
            return "ok";
        }

        @PostMapping("/create")
        public String create(@RequestBody String payload) {
            return payload;
        }
    }

    @RestController
    @RequestMapping("/users")
    static class AnnotatedController {
        @GetMapping("/current")
        @ReachCapability(name = "team.current-user", title = "Current user", businessIdentityRequired = true)
        public String currentUser() {
            return "user-001";
        }
    }

    static String receipt(String project, int methods, int http) {
        return "{\"projectId\":42,\"projectCode\":\"" + project + "\",\"syncId\":\"older-snapshot\","
                + "\"received\":" + methods + ",\"httpApis\":{\"supported\":true,\"received\":" + http
                + ",\"observed\":" + http + "}}";
    }

    @Test
    void verifiesSnapshotIdentityAndBothInventoryCountsIncludingExplicitEmptyHttpOnEveryPath() {
        String valid = receipt("demo", 1, 0);
        for (String invalid : Arrays.asList(null, "", "{}", "not-json-private", valid + " {}",
                receipt("other", 1, 0), receipt("demo", 0, 0), receipt("demo", 1, 1),
                valid.replace("older-snapshot", " "), valid.replace("older-snapshot", "a".repeat(65)),
                valid.replace("42", "0"), valid.replace("42", "1.5"),
                valid.replace("\"received\":1", "\"received\":\"1\""),
                valid.replace("\"received\":1", "\"received\":4294967297"),
                valid.replace("\"observed\":0", "\"observed\":1"),
                valid.replace("\"supported\":true", "\"supported\":false"),
                valid.replace("\"projectId\"", "\"received\":0,\"projectId\""),
                valid.replace("\"projectId\"", "\"code\":200,\"projectId\""),
                valid.replace("\"projectId\"", "\"success\":false,\"projectId\""))) {
            var client = new ReachAiRegistryClient(projectProperties("quality"), new CountingScanner(),
                    (method, url, headers, body) -> invalid);
            var failure = assertThrows(IllegalStateException.class, client::scanAndSyncCapabilities);
            assertTrue(failure.getCause() instanceof java.net.ProtocolException);
            assertFalse(failure.getMessage().contains("private"));
            assertThrows(IllegalStateException.class, client::scanAndSyncCapabilitiesFromPlatformCallback);
        }
        var client = new ReachAiRegistryClient(projectProperties(null), new CountingScanner(),
                (method, url, headers, body) -> valid);
        assertEquals(valid, client.scanAndSyncCapabilities().getRegistryResponse());
    }

    @Test
    void startupRetriesUnconfirmedReceiptsWithHeartbeatBackoffUntilAValidReceiptArrives() {
        var properties = projectProperties("quality");
        properties.getCapability().setScanBeans(true);
        properties.getCapability().setSyncOnStartup(true);
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        var registry = new ReachAiRegistryClient(properties, new CountingScanner(),
                (method, url, headers, body) -> attempts.incrementAndGet() < 3 ? "{}" : receipt("demo", 1, 0));
        var jobs = new ReachAiDefinitionRegistration(properties, null);
        jobs.start(Collections.emptyList(), Collections.emptyList(), registry);
        jobs.afterHeartbeat();
        jobs.afterHeartbeat();
        assertEquals(2, attempts.get());
        jobs.afterHeartbeat();
        assertEquals(2, attempts.get(), "second failure skips the next heartbeat");
        jobs.afterHeartbeat();
        assertEquals(3, attempts.get());
        for (int i = 0; i < 8; i++) jobs.afterHeartbeat();
        assertEquals(3, attempts.get(), "verified receipt removes the startup job");
    }

    static class RecordingTransport implements ReachAiRegistryTransport {
        protected final List<Request> requests = new ArrayList<Request>();

        @Override
        public String exchange(String method, String url, Map<String, String> headers, Object body) {
            requests.add(new Request(method, url, headers, body));
            if (url.endsWith("/capabilities/sync")) {
                var request = (Map<?, ?>) body;
                return receipt("demo", ((List<?>) request.get("capabilities")).size(),
                        ((List<?>) request.get("httpApis")).size());
            }
            return "{}";
        }

        static class Request {
            private final String method;
            private final String url;
            private final Map<String, String> headers;
            private final Map<?, ?> body;

            Request(String method, String url, Map<String, String> headers, Object body) {
                this.method = method;
                this.url = url;
                this.headers = headers;
                this.body = (Map<?, ?>) body;
            }
        }
    }

    static class FailingTransport implements ReachAiRegistryTransport {
        @Override
        public String exchange(String method, String url, Map<String, String> headers, Object body) {
            throw new IllegalStateException("registry unavailable");
        }
    }

    static class EnrollmentTransport extends RecordingTransport {
        @Override
        public String exchange(String method, String url, Map<String, String> headers, Object body) {
            super.exchange(method, url, headers, body);
            return url.endsWith("/api/registry/projects/register")
                    ? "{\"projectCode\":\"orders\",\"appKey\":\"rak_generated\",\"appSecret\":\"ras_generated\"}"
                    : "{}";
        }
    }
}
