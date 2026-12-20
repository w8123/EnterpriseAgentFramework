package com.enterprise.ai.reach.spring.testsupport;

import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationClaims;
import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationToken;
import com.enterprise.ai.reach.sdk.capability.ReachCapabilityRevision;
import com.enterprise.ai.reach.spring.ReachAiRegistryProperties;
import com.enterprise.ai.reach.spring.ReachAiSecurityContextBridge;
import com.enterprise.ai.reach.spring.ReachCapabilityEndpoint;
import com.enterprise.ai.reach.spring.ReachCapabilityInvocationVerifier;
import com.enterprise.ai.reach.spring.ReachCapabilityInvoker;
import org.springframework.context.ApplicationContext;

import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Test-source fixture for a signed callback through the application's real capabilities and identity bridges. */
public final class SignedCapabilityFixture {
    private final String projectCode;
    private final String secret = UUID.randomUUID().toString();
    private final ReachCapabilityEndpoint endpoint;

    public SignedCapabilityFixture(ApplicationContext context, String projectCode) {
        this.projectCode = projectCode;
        ReachAiRegistryProperties config = new ReachAiRegistryProperties();
        config.getProject().setCode(projectCode);
        config.getRegistry().setAppKey("ci-test-key");
        config.getRegistry().setAppSecret(secret);
        endpoint = new ReachCapabilityEndpoint(new ReachCapabilityInvoker(context),
                new ReachCapabilityInvocationVerifier(config),
                context.getBeanProvider(ReachAiSecurityContextBridge.class).orderedStream().collect(Collectors.toList()));
    }

    /** Pass a fresh claims builder per call. Omit both user IDs to exercise an application-only identity. */
    public Object invoke(String method, String revision, ReachAiInvocationClaims.Builder identity, Map<String, Object> arguments) {
        ReachAiInvocationClaims claims = identity.projectCode(projectCode).appKey("ci-test-key")
                .capabilityName(ReachCapabilityRevision.subject(method, revision)).build();
        String token = ReachAiInvocationToken.sign(secret, claims, System.currentTimeMillis(), 60);
        return endpoint.invokeRevision(method, revision, token, arguments);
    }
}
