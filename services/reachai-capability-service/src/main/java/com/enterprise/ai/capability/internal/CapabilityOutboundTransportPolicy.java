package com.enterprise.ai.capability.internal;

import com.enterprise.ai.common.internalauth.InternalTransportSecurityPolicy;
import com.enterprise.ai.common.net.EgressIpPolicy;
import org.apache.hc.client5.http.DnsResolver;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;

/**
 * Guards both configured platform hops and dynamic business Capability URLs.
 * Dynamic endpoints are checked immediately before network I/O.
 */
@Component
public class CapabilityOutboundTransportPolicy {

    private final InternalTransportSecurityPolicy policy;

    public CapabilityOutboundTransportPolicy(
            @Value("${reachai.internal.transport-mode:DEVELOPMENT_PLAINTEXT}") String mode,
            @Value("${services.runtime-service.url}") String runtimeUrl,
            @Value("${services.model-service.url}") String modelUrl,
            Environment environment) {
        boolean production = InternalTransportSecurityPolicy.isProduction(environment.getActiveProfiles())
                || InternalTransportSecurityPolicy.isProduction(environment.getDefaultProfiles());
        this.policy = new InternalTransportSecurityPolicy(production, mode);
        policy.requireBaseUrl(runtimeUrl, "services.runtime-service.url");
        policy.requireBaseUrl(modelUrl, "services.model-service.url");
    }

    public void requireAllowed(String url) {
        policy.requireRequestUrl(url, "Capability endpoint URL");
        URI endpoint = URI.create(url);
        if (EgressIpPolicy.isAlwaysDeniedHostLiteral(endpoint.getHost())
                || EgressIpPolicy.isReachAiInternalPort(endpoint)) {
            throw new IllegalStateException("Prohibited Capability endpoint");
        }
    }

    // Registered SDKs may run on enterprise LANs. Validate the actual address set at connect time.
    static DnsResolver endpointDns(URI endpoint) {
        String expected = endpoint.getHost();
        if (expected.startsWith("[") && expected.endsWith("]")) expected = expected.substring(1, expected.length() - 1);
        String host = expected;
        return new DnsResolver() {
            @Override
            public InetAddress[] resolve(String requested) throws UnknownHostException {
                InetAddress[] addresses = InetAddress.getAllByName(resolveCanonicalHostname(requested));
                for (InetAddress address : addresses) {
                    if (EgressIpPolicy.isAlwaysDeniedAddress(address)) {
                        throw new UnknownHostException("Prohibited Capability address");
                    }
                }
                return addresses;
            }

            @Override
            public String resolveCanonicalHostname(String requested) throws UnknownHostException {
                if (!host.equalsIgnoreCase(requested) || EgressIpPolicy.isMetadataHost(requested)) {
                    throw new UnknownHostException("Unexpected Capability host");
                }
                return host;
            }
        };
    }
}
