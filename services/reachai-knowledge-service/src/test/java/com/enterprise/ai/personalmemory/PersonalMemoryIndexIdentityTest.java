package com.enterprise.ai.personalmemory;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PersonalMemoryIndexIdentityTest {

    @Test
    void businessAndPlatformDomainsAreIndependentAndRequired() {
        var identity = new PersonalMemoryIndexIdentity("test-personal-memory-secret", "", new org.springframework.mock.env.MockEnvironment());
        String platform = identity.hash("tenant-a", "1", "PLATFORM");
        assertThrows(IllegalArgumentException.class, () -> identity.hash("tenant-a", "1", null));
        assertThrows(IllegalArgumentException.class, () -> identity.hash("tenant-a", "1", "LEGACY"));
        String a = identity.hash("tenant-a", "1", "BUSINESS:erp-a");
        assertNotEquals(a, platform);
        assertNotEquals(a, identity.hash("tenant-a", "1", "BUSINESS:erp-b"));
        assertNotEquals(a, identity.hash("tenant-b", "1", "BUSINESS:erp-a"));
        assertThrows(IllegalArgumentException.class, () -> identity.hash("tenant-a", "1", "BUSINESS:BAD"));
    }

    @Test
    void productionRequiresIndependentStrongIdentitySecret() {
        MockEnvironment production = new MockEnvironment();
        production.setDefaultProfiles("prod");
        assertThrows(IllegalStateException.class,
                () -> new PersonalMemoryIndexIdentity("short", "weak", production));
        production.setDefaultProfiles("default");
        production.setActiveProfiles("production");
        String internal = "knowledge-internal-service-secret-32bytes";

        assertThrows(IllegalStateException.class,
                () -> new PersonalMemoryIndexIdentity("short", internal, production));
        assertThrows(IllegalStateException.class,
                () -> new PersonalMemoryIndexIdentity(internal, internal, production));

        PersonalMemoryIndexIdentity identity = new PersonalMemoryIndexIdentity(
                "personal-memory-owner-hash-secret-32bytes", internal, production);
        String tenantA = identity.hash("tenant-a", "user-1", "PLATFORM");
        assertEquals(64, tenantA.length());
        assertNotEquals(tenantA, identity.hash("tenant-b", "user-1", "PLATFORM"));
    }
}
