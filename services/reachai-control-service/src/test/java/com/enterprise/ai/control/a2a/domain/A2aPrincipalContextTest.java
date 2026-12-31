package com.enterprise.ai.control.a2a.domain;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class A2aPrincipalContextTest {

    @Test
    void createsImmutableServerAttestedPrincipalScope() {
        Set<String> sourceScopes = new HashSet<>(Set.of("a2a:message:send"));
        A2aPrincipalContext context = new A2aPrincipalContext(
                7L,
                "partner-order-agent",
                A2aPrincipalType.REMOTE_AGENT,
                "tenant-a",
                A2aAuthenticationMethod.API_KEY,
                A2aTrustLevel.TRUSTED,
                sourceScopes);

        sourceScopes.add("a2a:tasks:get");

        assertTrue(context.scopes().contains("a2a:message:send"));
        assertFalse(context.scopes().contains("a2a:tasks:get"));
        assertThrows(UnsupportedOperationException.class,
                () -> context.scopes().add("a2a:tasks:cancel"));
    }

    @Test
    void rejectsSyntheticOrIncompletePrincipalIdentity() {
        A2aDomainException exception = assertThrows(A2aDomainException.class,
                () -> new A2aPrincipalContext(
                        0,
                        "from-message-metadata",
                        A2aPrincipalType.REMOTE_AGENT,
                        "",
                        A2aAuthenticationMethod.ANONYMOUS,
                        A2aTrustLevel.UNTRUSTED,
                        Set.of()));

        assertEquals("A2A_PRINCIPAL_INVALID", exception.code());
    }
}
