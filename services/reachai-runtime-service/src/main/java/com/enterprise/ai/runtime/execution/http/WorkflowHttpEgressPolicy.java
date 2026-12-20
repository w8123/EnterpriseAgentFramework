package com.enterprise.ai.runtime.execution.http;

import com.enterprise.ai.common.net.EgressIpPolicy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Centralized HTTP egress policy for Workflow HTTP_REQUEST nodes.
 * Production defaults deny loopback, link-local, multicast, metadata and private ranges
 * unless explicitly allowlisted.
 *
 * <p>DNS is resolved exactly once per validation call; callers must reuse the returned addresses
 * for connection pinning and must not call {@code InetAddress.getAllByName} again.</p>
 */
@Component
public class WorkflowHttpEgressPolicy {

    public static final String ERROR_SCHEME = "RUNTIME_HTTP_EGRESS_SCHEME_DENIED";
    public static final String ERROR_HOST = "RUNTIME_HTTP_EGRESS_HOST_DENIED";
    public static final String ERROR_DNS = "RUNTIME_HTTP_EGRESS_DNS_DENIED";
    public static final String ERROR_REDIRECT = "RUNTIME_HTTP_EGRESS_REDIRECT_DENIED";

    private final boolean allowPrivateNetworks;
    private final Set<String> hostAllowlist;
    private final java.util.List<EgressIpPolicy.EgressAllowRule> envRules;
    private final int maxRedirects;
    private final WorkflowDnsResolver dnsResolver;

    @Autowired
    public WorkflowHttpEgressPolicy(
            @Value("${reachai.runtime.http.egress.allow-private-networks:false}") boolean allowPrivateNetworks,
            @Value("${reachai.runtime.http.egress.host-allowlist:}") String hostAllowlist,
            @Value("${reachai.runtime.http.egress.max-redirects:3}") int maxRedirects,
            @Autowired(required = false) WorkflowDnsResolver dnsResolver) {
        this.allowPrivateNetworks = allowPrivateNetworks;
        this.hostAllowlist = parseAllowlist(hostAllowlist);
        this.envRules = parseRules(this.hostAllowlist);
        this.maxRedirects = Math.max(0, Math.min(maxRedirects, 10));
        this.dnsResolver = dnsResolver == null ? new JdkWorkflowDnsResolver() : dnsResolver;
    }

    /** Scoped allowlist rules configured from the console, read on every check so a change applies at once. */
    private java.util.function.Supplier<java.util.List<EgressIpPolicy.EgressAllowRule>> consoleRules = java.util.List::of;

    @Autowired(required = false)
    public void setConsoleAllowlist(RuntimeHttpEgressHostService hosts) {
        if (hosts != null) this.consoleRules = hosts::rules;
    }

    void setConsoleAllowlist(java.util.function.Supplier<Set<String>> hosts) {
        this.consoleRules = hosts == null ? java.util.List::of : () -> parseRules(hosts.get());
    }

    public boolean allowsPrivateNetworks() {
        return allowPrivateNetworks;
    }

    public Set<String> environmentAllowlist() {
        return java.util.Collections.unmodifiableSet(hostAllowlist);
    }

    public static WorkflowHttpEgressPolicy permissiveForTests() {
        return new WorkflowHttpEgressPolicy(true, "localhost,127.0.0.1", 3, new JdkWorkflowDnsResolver());
    }

    public static WorkflowHttpEgressPolicy permissiveForTests(WorkflowDnsResolver dnsResolver) {
        return new WorkflowHttpEgressPolicy(true, "localhost,127.0.0.1", 3, dnsResolver);
    }

    public static WorkflowHttpEgressPolicy productionDefault() {
        return new WorkflowHttpEgressPolicy(false, "", 3, new JdkWorkflowDnsResolver());
    }

    public int maxRedirects() {
        return maxRedirects;
    }

    public WorkflowDnsResolver dnsResolver() {
        return dnsResolver;
    }

    public ResolvedHost validateUri(String rawUri) {
        return validateUri(rawUri, null, false);
    }

    public ResolvedHost validateUri(String rawUri, String projectCode) {
        return validateUri(rawUri, projectCode, false);
    }

    public ResolvedHost validateRedirectTarget(String rawUri) {
        return validateUri(rawUri, null, true);
    }

    public ResolvedHost validateRedirectTarget(String rawUri, String projectCode) {
        return validateUri(rawUri, projectCode, true);
    }

    private ResolvedHost validateUri(String rawUri, String projectCode, boolean redirect) {
        if (!StringUtils.hasText(rawUri)) {
            throw new WorkflowHttpEgressException(
                    redirect ? ERROR_REDIRECT : ERROR_HOST,
                    "HTTP URL is required");
        }
        URI uri;
        try {
            uri = URI.create(rawUri.trim());
        } catch (Exception ex) {
            throw new WorkflowHttpEgressException(
                    redirect ? ERROR_REDIRECT : ERROR_HOST,
                    "HTTP URL is invalid");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new WorkflowHttpEgressException(ERROR_SCHEME, "Only http/https URLs are allowed");
        }
        String host = uri.getHost();
        if (!StringUtils.hasText(host)) {
            throw new WorkflowHttpEgressException(
                    redirect ? ERROR_REDIRECT : ERROR_HOST,
                    "HTTP URL host is required");
        }
        String normalizedHost = host.trim().toLowerCase(Locale.ROOT);
        if (EgressIpPolicy.isMetadataHost(normalizedHost)) {
            throw new WorkflowHttpEgressException(
                    redirect ? ERROR_REDIRECT : ERROR_HOST,
                    "HTTP target host is denied by egress policy");
        }
        InetAddress[] addresses;
        try {
            addresses = dnsResolver.resolve(normalizedHost);
        } catch (UnknownHostException ex) {
            throw new WorkflowHttpEgressException(ERROR_DNS, "HTTP target host DNS resolution failed");
        }
        if (addresses == null || addresses.length == 0) {
            throw new WorkflowHttpEgressException(ERROR_DNS, "HTTP target host DNS resolution returned empty");
        }
        int targetPort = EgressIpPolicy.effectivePort(uri);
        boolean envAllowed = matchesAny(envRules, normalizedHost, targetPort, projectCode);
        boolean consoleAllowed = !envAllowed && matchesAny(consoleRules.get(), normalizedHost, targetPort, projectCode);
        boolean allowlisted = envAllowed || consoleAllowed;
        for (InetAddress address : addresses) {
            if (EgressIpPolicy.isAlwaysDeniedAddress(address)
                    || EgressIpPolicy.isDeniedLoopbackPlatformPort(uri, address)
                    || (!allowlisted && isDeniedAddress(address))) {
                throw new WorkflowHttpEgressException(
                        redirect ? ERROR_REDIRECT : ERROR_DNS,
                        "HTTP target address is denied by egress policy");
            }
        }
        return new ResolvedHost(uri, addresses);
    }

    private static boolean matchesAny(java.util.List<EgressIpPolicy.EgressAllowRule> rules,
                                      String host, int port, String projectCode) {
        if (rules == null || rules.isEmpty()) {
            return false;
        }
        for (EgressIpPolicy.EgressAllowRule rule : rules) {
            if (rule != null && rule.matches(host, port, projectCode)) {
                return true;
            }
        }
        return false;
    }

    private static java.util.List<EgressIpPolicy.EgressAllowRule> parseRules(Set<String> rawEntries) {
        if (rawEntries == null || rawEntries.isEmpty()) {
            return java.util.List.of();
        }
        java.util.List<EgressIpPolicy.EgressAllowRule> parsed = new java.util.ArrayList<>(rawEntries.size());
        for (String entry : rawEntries) {
            EgressIpPolicy.EgressAllowRule rule = EgressIpPolicy.EgressAllowRule.parse(entry);
            if (rule != null) {
                parsed.add(rule);
            }
        }
        return java.util.List.copyOf(parsed);
    }

    private boolean isDeniedAddress(InetAddress address) {
        if (EgressIpPolicy.isAlwaysDeniedAddress(address)) {
            return true;
        }
        if (EgressIpPolicy.isLoopbackAddress(address)) {
            return true;
        }
        return !allowPrivateNetworks && EgressIpPolicy.isPrivateOrLoopback(address);
    }

    private static Set<String> parseAllowlist(String raw) {
        Set<String> values = new LinkedHashSet<>();
        if (!StringUtils.hasText(raw)) {
            return values;
        }
        Arrays.stream(raw.split("[,\\s]+"))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .map(item -> item.toLowerCase(Locale.ROOT))
                .forEach(values::add);
        return values;
    }

    public record ResolvedHost(URI uri, InetAddress[] addresses) {
        public InetAddress primaryAddress() {
            return addresses[0];
        }
    }

    public static class WorkflowHttpEgressException extends RuntimeException {
        private final String code;

        public WorkflowHttpEgressException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
