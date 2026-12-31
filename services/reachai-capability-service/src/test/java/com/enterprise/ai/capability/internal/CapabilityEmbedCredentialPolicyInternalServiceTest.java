package com.enterprise.ai.capability.internal;

import com.enterprise.ai.agent.registry.RegistryCredentialEntity;
import com.enterprise.ai.agent.registry.RegistryCredentialMapper;
import com.enterprise.ai.agent.registry.RegistrySecurityService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CapabilityEmbedCredentialPolicyInternalServiceTest {

    @Test
    void verifiesRegistrySignatureAndEmbedPolicyForTokenExchange() throws Exception {
        RegistryCredentialMapper credentialMapper = mock(RegistryCredentialMapper.class);
        RegistrySecurityService registrySecurityService = mock(RegistrySecurityService.class);
        ObjectMapper objectMapper = new ObjectMapper();
        CapabilityEmbedCredentialPolicyInternalService service =
                new CapabilityEmbedCredentialPolicyInternalService(credentialMapper, objectMapper, registrySecurityService);
        RegistryCredentialEntity credential = credential(
                "bzjs12",
                "app-bzjs12",
                objectMapper.writeValueAsString(List.of("http://localhost:5173")),
                objectMapper.writeValueAsString(List.of("orders-bot")),
                900);
        when(registrySecurityService.verifyRequired(
                "bzjs12",
                new RegistrySecurityService.RegistrySignatureHeaders(
                        "app-bzjs12",
                        "1700000000000",
                        "nonce-1",
                        "signature-1"))).thenReturn(credential);

        CapabilityEmbedCredentialPolicyInternalService.EmbedTokenExchangeVerificationView view =
                service.verifyTokenExchange(
                        "app-bzjs12",
                        "1700000000000",
                        "nonce-1",
                        "signature-1",
                        new CapabilityEmbedCredentialPolicyInternalService.EmbedTokenExchangeVerificationRequest(
                                "bzjs12",
                                "orders-bot",
                                "http://localhost:5173"));

        assertEquals("bzjs12", view.projectCode());
        assertEquals("app-bzjs12", view.appKey());
        assertEquals(900, view.tokenTtlSeconds());
    }

    @Test
    void rejectsOriginOutsideEmbedPolicy() throws Exception {
        RegistrySecurityService registrySecurityService = mock(RegistrySecurityService.class);
        ObjectMapper objectMapper = new ObjectMapper();
        CapabilityEmbedCredentialPolicyInternalService service =
                new CapabilityEmbedCredentialPolicyInternalService(
                        mock(RegistryCredentialMapper.class),
                        objectMapper,
                        registrySecurityService);
        RegistryCredentialEntity credential = credential(
                "bzjs12",
                "app-bzjs12",
                objectMapper.writeValueAsString(List.of("https://*.example.com")),
                objectMapper.writeValueAsString(List.of("orders-bot")),
                900);
        when(registrySecurityService.verifyRequired(
                "bzjs12",
                new RegistrySecurityService.RegistrySignatureHeaders(
                        "app-bzjs12",
                        "1700000000000",
                        "nonce-1",
                        "signature-1"))).thenReturn(credential);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.verifyTokenExchange(
                "app-bzjs12",
                "1700000000000",
                "nonce-1",
                "signature-1",
                new CapabilityEmbedCredentialPolicyInternalService.EmbedTokenExchangeVerificationRequest(
                        "bzjs12",
                        "orders-bot",
                        "http://localhost:5173")));

        assertEquals("embed origin is not allowed: http://localhost:5173", ex.getMessage());
    }

    @ParameterizedTest
    @CsvSource({
            "agent-1, orders-bot, FORBIDDEN",
            "orders-bot, agent-1, FORBIDDEN",
            "agent-1, agent-1, OK",
            "orders-bot, orders-bot, OK",
            "other, orders-bot, FORBIDDEN"
    })
    void exchangeRequiresTheExactAllowedIdentifier(String allowed, String requested, HttpStatus expected) {
        var security = mock(RegistrySecurityService.class);
        var controller = new CapabilityEmbedCredentialPolicyInternalController(
                new CapabilityEmbedCredentialPolicyInternalService(mock(RegistryCredentialMapper.class),
                        new ObjectMapper(), security));
        when(security.verifyRequired("erp", new RegistrySecurityService.RegistrySignatureHeaders(
                "key", "1", "nonce", "signature"))).thenReturn(
                credential("erp", "key", "[]", "[\"" + allowed + "\"]", 600));

        var response = controller.verifyTokenExchange("key", null, "1", null, "nonce", null, "signature", null,
                new CapabilityEmbedCredentialPolicyInternalController.EmbedTokenExchangeVerificationRequest(
                        "erp", requested, "http://localhost"));
        assertEquals(expected, response.getStatusCode());
    }

    @Test
    void derivesAllowedOriginFromProjectBusinessPageUrlWhenCredentialOriginsEmpty() {
        RegistryCredentialMapper credentialMapper = mock(RegistryCredentialMapper.class);
        RegistrySecurityService registrySecurityService = mock(RegistrySecurityService.class);
        com.enterprise.ai.agent.capability.catalog.scan.ScanProjectMapper scanProjectMapper =
                mock(com.enterprise.ai.agent.capability.catalog.scan.ScanProjectMapper.class);
        CapabilityEmbedCredentialPolicyInternalService service =
                new CapabilityEmbedCredentialPolicyInternalService(credentialMapper, new ObjectMapper(), registrySecurityService);
        service.setScanProjectMapper(scanProjectMapper);

        RegistryCredentialEntity entity = credential("newbee2", "app-nb2", "[]", "[]", 600);
        entity.setId(5L);
        entity.setProjectId(12L);
        com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity project =
                new com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity();
        project.setId(12L);
        project.setProjectCode("newbee2");
        project.setBusinessPageUrl("https://mall.example.com/admin/#/dashboard");
        when(scanProjectMapper.selectById(12L)).thenReturn(project);
        when(credentialMapper.selectList(org.mockito.ArgumentMatchers.any())).thenReturn(List.of(entity));
        when(registrySecurityService.verifyRequired("newbee2",
                new RegistrySecurityService.RegistrySignatureHeaders("app-nb2", "1700000000000", "n1", "s1")))
                .thenReturn(entity);

        var policies = service.listPolicies("newbee2", "ACTIVE", 20);
        assertEquals("[\"https://mall.example.com\"]", policies.get(0).allowedOriginsJson());

        var verified = service.verifyTokenExchange(
                "app-nb2", "1700000000000", "n1", "s1",
                new CapabilityEmbedCredentialPolicyInternalService.EmbedTokenExchangeVerificationRequest(
                        "newbee2", "mall-assistant", "https://mall.example.com"));
        assertEquals("newbee2", verified.projectCode());
    }

    private RegistryCredentialEntity credential(String projectCode,
                                                String appKey,
                                                String allowedOriginsJson,
                                                String allowedAgentIdsJson,
                                                Integer ttlSeconds) {
        RegistryCredentialEntity entity = new RegistryCredentialEntity();
        entity.setProjectCode(projectCode);
        entity.setAppKey(appKey);
        entity.setAllowedOriginsJson(allowedOriginsJson);
        entity.setAllowedAgentIdsJson(allowedAgentIdsJson);
        entity.setTokenTtlSeconds(ttlSeconds);
        entity.setStatus("ACTIVE");
        return entity;
    }
}
