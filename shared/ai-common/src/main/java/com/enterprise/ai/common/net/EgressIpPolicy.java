package com.enterprise.ai.common.net;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Set;

/**
 * Shared byte-level SSRF egress policy across Runtime, Capability, and Control.
 *
 * <p>Always-denied addresses (cloud metadata, CGNAT 100.64.0.0/10 including Alibaba Cloud
 * 100.100.100.200, link-local, unspecified, multicast, AWS IPv6 IMDS fd00:ec2::/32, and
 * IPv4-mapped/NAT64/6to4 encodings thereof) can never be opened by any allowlist.</p>
 */
public final class EgressIpPolicy {

    private static final Set<String> METADATA_HOSTS = Set.of(
            "metadata.google.internal",
            "metadata",
            "169.254.169.254",
            "100.100.100.200",
            "metadata.azure.com",
            "metadata.tencentyun.com");

    /** Default ReachAI platform service ports (including sandbox-worker 18608) that must never be reached by SSRF egress. */
    private static final Set<Integer> REACHAI_INTERNAL_PORTS = Set.of(
            18601, 18602, 18603, 18604, 18605, 18608, 18609);

    private EgressIpPolicy() {
    }

    public static boolean isMetadataHost(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        String normalized = stripBrackets(host.trim().toLowerCase(Locale.ROOT));
        return METADATA_HOSTS.contains(normalized) || normalized.startsWith("169.254.");
    }

    public static boolean isAlwaysDeniedHostLiteral(String host) {
        if (host == null || host.isBlank()) {
            return true;
        }
        String normalized = stripBrackets(host.trim().toLowerCase(Locale.ROOT));
        if (isMetadataHost(normalized) || "0.0.0.0".equals(normalized) || "::".equals(normalized)) {
            return true;
        }
        if (normalized.matches("^\\d{1,3}(\\.\\d{1,3}){3}$") || normalized.contains(":")) {
            try {
                return isAlwaysDeniedAddress(InetAddress.getByName(normalized));
            } catch (UnknownHostException ignored) {
                return false;
            }
        }
        return false;
    }

    public static boolean isAlwaysDeniedAddress(InetAddress address) {
        if (address == null || address.isAnyLocalAddress()
                || address.isLinkLocalAddress() || address.isMulticastAddress()) {
            return true;
        }
        byte[] raw = address.getAddress();
        if (raw == null) {
            return true;
        }
        if (raw.length == 4) {
            return isAlwaysDeniedIpv4(raw[0] & 0xff, raw[1] & 0xff, raw[2] & 0xff, raw[3] & 0xff);
        }
        if (raw.length == 16) {
            return isAlwaysDeniedIpv6(raw);
        }
        return true;
    }

    public static boolean isPrivateOrLoopback(InetAddress address) {
        if (address == null) {
            return true;
        }
        if (address.isLoopbackAddress() || address.isSiteLocalAddress()) {
            return true;
        }
        byte[] raw = address.getAddress();
        if (raw == null) {
            return true;
        }
        if (raw.length == 4) {
            return isPrivateOrLoopbackIpv4(raw[0] & 0xff, raw[1] & 0xff);
        }
        if (raw.length == 16) {
            int b0 = raw[0] & 0xff;
            int b1 = raw[1] & 0xff;
            // fc00::/7 unique local addresses
            if ((b0 & 0xfe) == 0xfc) {
                return true;
            }
            // ::1 loopback
            if (isAllZero(raw, 0, 15) && (raw[15] & 0xff) == 1) {
                return true;
            }
            InetAddress embedded = unwrapEmbeddedIpv4(raw);
            if (embedded != null) {
                return isPrivateOrLoopback(embedded);
            }
            // 2002::/16 6to4
            if (b0 == 0x20 && b1 == 0x02) {
                return isPrivateOrLoopbackIpv4(raw[2] & 0xff, raw[3] & 0xff);
            }
        }
        return false;
    }

    public static boolean isLoopbackAddress(InetAddress address) {
        if (address == null) {
            return false;
        }
        if (address.isLoopbackAddress()) {
            return true;
        }
        byte[] raw = address.getAddress();
        if (raw != null && raw.length == 4) {
            return (raw[0] & 0xff) == 127;
        }
        if (raw != null && raw.length == 16) {
            if (isAllZero(raw, 0, 15) && (raw[15] & 0xff) == 1) {
                return true;
            }
            InetAddress embedded = unwrapEmbeddedIpv4(raw);
            if (embedded != null) {
                return isLoopbackAddress(embedded);
            }
        }
        return false;
    }

    /** Blocks loopback egress to ReachAI's own platform service ports even if localhost/127.0.0.1 is allowlisted. */
    public static boolean isDeniedLoopbackPlatformPort(URI uri, InetAddress address) {
        return uri != null && isLoopbackAddress(address) && isReachAiInternalPort(effectivePort(uri));
    }

    /** Blocks private or loopback egress to ReachAI's own platform service ports regardless of host/IP form. */
    public static boolean isDeniedPrivateOrLoopbackPlatformPort(URI uri, InetAddress address) {
        return uri != null && isPrivateOrLoopback(address) && isReachAiInternalPort(effectivePort(uri));
    }

    public static boolean isReachAiInternalPort(URI uri) {
        return uri != null && isReachAiInternalPort(effectivePort(uri));
    }

    public static boolean isReachAiInternalPort(int port) {
        return REACHAI_INTERNAL_PORTS.contains(port);
    }

    public static Set<Integer> reachAiInternalPorts() {
        return REACHAI_INTERNAL_PORTS;
    }

    /**
     * Scoped intranet egress allowlist rule shared between Runtime and Capability.
     *
     * <p>Canonical wire/env format: {@code host[:port][@projectCode]}. {@code port == 0} allows any
     * non-ReachAI port on the host; empty {@code projectCode} applies globally across all projects.</p>
     */
    public record EgressAllowRule(String host, int port, String projectCode) {
        public EgressAllowRule {
            host = host == null ? "" : stripBrackets(host.trim().toLowerCase(Locale.ROOT));
            if (port < 0 || port > 65535) {
                throw new IllegalArgumentException("Invalid egress port: " + port);
            }
            projectCode = projectCode == null ? "" : projectCode.trim();
        }

        public static EgressAllowRule parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return null;
            }
            String token = raw.trim();
            String project = "";
            int at = token.lastIndexOf('@');
            if (at >= 0) {
                project = token.substring(at + 1).trim();
                token = token.substring(0, at).trim();
            }
            if (token.isEmpty()) {
                return null;
            }
            int port = 0;
            String host = token;
            if (!token.startsWith("[")) {
                int firstColon = token.indexOf(':');
                int lastColon = token.lastIndexOf(':');
                if (firstColon > 0 && firstColon == lastColon) {
                    String portPart = token.substring(lastColon + 1).trim();
                    if (!portPart.isEmpty()) {
                        try {
                            int parsed = Integer.parseInt(portPart);
                            if (parsed < 1 || parsed > 65535) {
                                return null;
                            }
                            port = parsed;
                            host = token.substring(0, lastColon).trim();
                        } catch (NumberFormatException ignored) {
                            return null;
                        }
                    }
                }
            }
            host = stripBrackets(host.toLowerCase(Locale.ROOT));
            if (host.isEmpty()) {
                return null;
            }
            return new EgressAllowRule(host, port, project);
        }

        public String format() {
            StringBuilder out = new StringBuilder(host);
            if (port > 0) {
                out.append(':').append(port);
            }
            if (!projectCode.isEmpty()) {
                out.append('@').append(projectCode);
            }
            return out.toString();
        }

        public boolean matches(String targetHost, int targetPort, String callerProjectCode) {
            if (host.isEmpty() || targetHost == null) {
                return false;
            }
            if (!host.equals(stripBrackets(targetHost.trim().toLowerCase(Locale.ROOT)))) {
                return false;
            }
            if (port > 0 && port != targetPort) {
                return false;
            }
            if (projectCode.isEmpty()) {
                return true;
            }
            return callerProjectCode != null && !callerProjectCode.isBlank()
                    && projectCode.equalsIgnoreCase(callerProjectCode.trim());
        }
    }

    public static int effectivePort(URI uri) {
        if (uri == null) {
            return -1;
        }
        if (uri.getPort() > 0) {
            return uri.getPort();
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        return "https".equals(scheme) ? 443 : 80;
    }

    private static boolean isAlwaysDeniedIpv4(int b0, int b1, int b2, int b3) {
        // 0.0.0.0/8 ("this network")
        if (b0 == 0) {
            return true;
        }
        // 169.254.0.0/16 (link-local & AWS/GCP/Azure IMDS)
        if (b0 == 169 && b1 == 254) {
            return true;
        }
        // 100.64.0.0/10 (RFC 6598 CGNAT — includes Alibaba Cloud metadata 100.100.100.200)
        if (b0 == 100 && (b1 & 0xc0) == 64) {
            return true;
        }
        // 224.0.0.0/4 multicast and 240.0.0.0/4 reserved/broadcast
        return (b0 & 0xe0) == 224;
    }

    private static boolean isPrivateOrLoopbackIpv4(int b0, int b1) {
        if (b0 == 127 || b0 == 10) {
            return true;
        }
        if (b0 == 172 && b1 >= 16 && b1 <= 31) {
            return true;
        }
        return b0 == 192 && b1 == 168;
    }

    private static boolean isAlwaysDeniedIpv6(byte[] raw) {
        int b0 = raw[0] & 0xff;
        int b1 = raw[1] & 0xff;
        int b2 = raw[2] & 0xff;
        int b3 = raw[3] & 0xff;
        // ::/128 unspecified
        if (isAllZero(raw, 0, 16)) {
            return true;
        }
        // fe80::/10 link-local
        if (b0 == 0xfe && (b1 & 0xc0) == 0x80) {
            return true;
        }
        // ff00::/8 multicast
        if (b0 == 0xff) {
            return true;
        }
        // fd00:ec2::/32 (AWS IPv6 IMDS fd00:ec2::254)
        if (b0 == 0xfd && b1 == 0x00 && b2 == 0x0e && b3 == 0xc2) {
            return true;
        }
        InetAddress embedded = unwrapEmbeddedIpv4(raw);
        if (embedded != null) {
            return isAlwaysDeniedAddress(embedded);
        }
        // 2002::/16 6to4
        if (b0 == 0x20 && b1 == 0x02) {
            return isAlwaysDeniedIpv4(raw[2] & 0xff, raw[3] & 0xff, raw[4] & 0xff, raw[5] & 0xff);
        }
        return false;
    }

    private static InetAddress unwrapEmbeddedIpv4(byte[] raw) {
        // ::ffff:0:0/96 IPv4-mapped
        boolean mapped = isAllZero(raw, 0, 10) && (raw[10] & 0xff) == 0xff && (raw[11] & 0xff) == 0xff;
        // 64:ff9b::/96 NAT64 well-known prefix
        boolean nat64 = (raw[0] & 0xff) == 0x00 && (raw[1] & 0xff) == 0x64
                && (raw[2] & 0xff) == 0xff && (raw[3] & 0xff) == 0x9b && isAllZero(raw, 4, 12);
        if (!mapped && !nat64) {
            return null;
        }
        try {
            return InetAddress.getByAddress(new byte[]{raw[12], raw[13], raw[14], raw[15]});
        } catch (UnknownHostException impossible) {
            return null;
        }
    }

    private static boolean isAllZero(byte[] raw, int fromInclusive, int toExclusive) {
        for (int i = fromInclusive; i < toExclusive; i++) {
            if (raw[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static String stripBrackets(String host) {
        if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }
}
