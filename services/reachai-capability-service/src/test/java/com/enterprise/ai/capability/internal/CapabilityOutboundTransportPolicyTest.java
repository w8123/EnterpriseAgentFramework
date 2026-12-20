package com.enterprise.ai.capability.internal;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CapabilityOutboundTransportPolicyTest {

    @Test
    void productionDirectTlsAlsoProtectsDynamicBusinessEndpoints() {
        MockEnvironment production = new MockEnvironment();
        production.setActiveProfiles("prod");
        CapabilityOutboundTransportPolicy policy = new CapabilityOutboundTransportPolicy(
                "DIRECT_TLS",
                "https://runtime.internal",
                "https://model.internal",
                production);

        assertDoesNotThrow(() -> policy.requireAllowed(
                "https://orders.example/reachai/capabilities/order.memory.resolve/invoke"));
        assertThrows(IllegalStateException.class, () -> policy.requireAllowed(
                "http://orders.example/reachai/capabilities/order.memory.resolve/invoke"));
    }

    @Test
    void rejectsMetadataAndPlatformPortsWhileAllowingRegisteredBusinessNetworks() {
        var policy = new CapabilityOutboundTransportPolicy("DEVELOPMENT_PLAINTEXT",
                "http://runtime:18604", "http://model:18601", new MockEnvironment());
        assertDoesNotThrow(() -> policy.requireAllowed("http://192.168.1.20:8080/sdk"));
        assertThrows(IllegalStateException.class, () -> policy.requireAllowed("http://metadata.google.internal/"));
        assertThrows(IllegalStateException.class, () -> policy.requireAllowed("http://127.0.0.1:18604/service"));
        var resolver = CapabilityOutboundTransportPolicy.endpointDns(java.net.URI.create("https://orders.example"));
        assertThrows(java.net.UnknownHostException.class, () -> resolver.resolve("other.example"));
    }

    @Test
    void productionDoesNotAllowImplicitPlaintextMode() {
        MockEnvironment production = new MockEnvironment();
        production.setActiveProfiles("production");

        assertThrows(IllegalStateException.class, () -> new CapabilityOutboundTransportPolicy(
                "",
                "http://runtime:18604",
                "http://model:18601",
                production));
    }
}
