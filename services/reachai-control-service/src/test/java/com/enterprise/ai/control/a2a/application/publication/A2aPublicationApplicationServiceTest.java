package com.enterprise.ai.control.a2a.application.publication;

import com.enterprise.ai.control.a2a.application.port.A2aAgentCardGenerator;
import com.enterprise.ai.control.a2a.application.port.A2aLocalAgentCatalog;
import com.enterprise.ai.control.a2a.application.port.A2aPublicationRepository;
import com.enterprise.ai.control.a2a.application.port.A2aTrustProfileRepository;
import com.enterprise.ai.control.a2a.domain.A2aAuthenticationMethod;
import com.enterprise.ai.control.a2a.domain.A2aDirection;
import com.enterprise.ai.control.a2a.domain.A2aTrustLevel;
import com.enterprise.ai.control.a2a.domain.publication.A2aAgentCardSnapshot;
import com.enterprise.ai.control.a2a.domain.publication.A2aProtocolSkill;
import com.enterprise.ai.control.a2a.domain.publication.A2aPublication;
import com.enterprise.ai.control.a2a.domain.publication.A2aPublicationRevision;
import com.enterprise.ai.control.a2a.domain.publication.A2aPublicationRevisionStatus;
import com.enterprise.ai.control.a2a.domain.publication.A2aPublicationStatus;
import com.enterprise.ai.control.a2a.domain.trust.A2aAuthorizationPolicy;
import com.enterprise.ai.control.a2a.domain.trust.A2aDataPolicy;
import com.enterprise.ai.control.a2a.domain.trust.A2aDelegatedIdentityPolicy;
import com.enterprise.ai.control.a2a.domain.trust.A2aEnvironment;
import com.enterprise.ai.control.a2a.domain.trust.A2aPersonalMemoryPolicy;
import com.enterprise.ai.control.a2a.domain.trust.A2aTrustProfile;
import com.enterprise.ai.control.a2a.domain.trust.A2aTrustProfileStatus;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import com.enterprise.ai.control.a2a.domain.A2aDomainException;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class A2aPublicationApplicationServiceTest {

    @org.junit.jupiter.api.Test
    void managementListsHonorTheAdvertisedWindow() {
        var repository = mock(A2aPublicationRepository.class);
        when(repository.findPage(null, null, 200, 0)).thenReturn(new A2aPublicationRepository.Page(List.of(), 0));
        var service = new A2aPublicationApplicationService(repository, mock(A2aTrustProfileRepository.class),
                mock(A2aLocalAgentCatalog.class), mock(A2aAgentCardGenerator.class),
                new A2aPublishedCapabilityPolicy(), Clock.systemUTC());
        assertEquals(200, service.list(null, null, 200, 0).limit());
        assertEquals(200, service.list(null, null, 201, -1).limit());
    }

    @ParameterizedTest
    @CsvSource({"READY,NOT_RUN,OK", "READY,PASSED,OK", "DRAFT,NOT_RUN,A2A_REVISION_NOT_READY",
            "READY,FAILED,A2A_PRODUCTION_CONFORMANCE_FAILED"})
    void productionRequiresPreflightButAllowsUntestedRevisions(A2aPublicationRevisionStatus status,
                                                               String conformance, String result) {
        A2aPublicationRepository repository = mock(A2aPublicationRepository.class);
        A2aTrustProfileRepository trustProfiles = mock(A2aTrustProfileRepository.class);
        A2aLocalAgentCatalog localAgents = mock(A2aLocalAgentCatalog.class);
        var cardGenerator = new com.enterprise.ai.control.a2a.infrastructure.transport.httpjson.DeterministicA2aAgentCardGenerator(
                new com.fasterxml.jackson.databind.ObjectMapper());
        Clock clock = Clock.fixed(Instant.parse("2026-11-01T08:00:00Z"), ZoneOffset.UTC);

        A2aPublicationApplicationService service = new A2aPublicationApplicationService(
                repository, trustProfiles, localAgents, cardGenerator,
                new A2aPublishedCapabilityPolicy(), clock);

        A2aTrustProfile profile = new A2aTrustProfile(
                10L, "prod-inbound", "生产对外策略", null,
                A2aDirection.INBOUND, A2aEnvironment.PRODUCTION, A2aTrustLevel.TRUSTED,
                Set.of(A2aAuthenticationMethod.API_KEY), Set.of("a2a:message:send"),
                new A2aAuthorizationPolicy(Set.of("*"), Set.of("*"), Set.of("*"),
                        Set.of("message:send", "tasks:get"), Set.of("*")),
                new A2aDataPolicy(Set.of("INTERNAL"), true, false, false, 30),
                A2aDelegatedIdentityPolicy.DENY, A2aPersonalMemoryPolicy.DISABLED,
                60, 10, 1_048_576, 10_485_760, 120_000, false,
                A2aTrustProfileStatus.ACTIVE, 1, "admin", "admin", null, null);

        A2aProtocolSkill skill = new A2aProtocolSkill(
                "review_order", "审核订单", "审核企业订单", List.of("order"),
                List.of(), List.of("text/plain"), List.of("text/plain"));

        A2aAgentCardSnapshot snapshot = cardGenerator.generate(new A2aAgentCardGenerator.Source(
                "订单审核", "处理企业订单审核", "1.0.0", null, null, null, null, "https://agent.example.com",
                "/a2a/v1", false, false, false, List.of("text/plain"), List.of("text/plain"), List.of(skill)), profile);
        org.junit.jupiter.api.Assertions.assertTrue(snapshot.securityRequirementsJson().contains("a2a:message:send"));
        AtomicReference<A2aPublication> storedPub = new AtomicReference<>(new A2aPublication(
                1L, "order-reviewer", "agent-1", 100L, "erp",
                A2aEnvironment.PRODUCTION, "", "agent.example.com", 10L, null,
                A2aPublicationStatus.READY, 1, null, null, "admin", "admin", null, null));
        AtomicReference<A2aPublicationRevision> storedRev = new AtomicReference<>(new A2aPublicationRevision(
                5L, 1L, 1, 99L, "1.0.0", "订单审核", "处理企业订单审核",
                null, null, null, null, "https://agent.example.com",
                "/a2a/v1", "HTTP+JSON", "1.0", false, false, false,
                List.of("text/plain"), List.of("text/plain"), List.of(skill),
                snapshot, "NOT_CONFIGURED", conformance,
                status, "admin", null, null));

        when(trustProfiles.findActiveById(10L)).thenReturn(Optional.of(profile));
        when(repository.findById(1L)).thenAnswer(invocation -> Optional.of(storedPub.get()));
        when(repository.findRevision(1L, 5L)).thenAnswer(invocation -> Optional.of(storedRev.get()));
        when(repository.findRevisions(1L)).thenAnswer(invocation -> List.of(storedRev.get()));
        when(repository.save(any())).thenAnswer(invocation -> {
            A2aPublication saved = invocation.getArgument(0);
            storedPub.set(saved);
            return saved;
        });
        when(repository.saveRevision(any())).thenAnswer(invocation -> {
            A2aPublicationRevision saved = invocation.getArgument(0);
            storedRev.set(saved);
            return saved;
        });

        if (!"OK".equals(result)) {
            assertEquals(result, assertThrows(A2aDomainException.class, () -> service.publish(1L, 5L, "admin")).code());
            assertEquals(A2aPublicationStatus.READY, storedPub.get().status());
            assertEquals(status, storedRev.get().status());
            return;
        }
        A2aPublicationContracts.DetailView published = service.publish(1L, 5L, "admin");

        assertEquals(conformance, published.revisions().get(0).conformanceStatus());
        assertEquals("PUBLISHED", published.publication().status());
        assertEquals(5L, published.publication().currentRevisionId());
        assertEquals("PUBLISHED", published.revisions().get(0).status());
    }
}
