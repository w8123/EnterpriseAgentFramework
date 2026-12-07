package com.enterprise.ai.control.platform;

import com.enterprise.ai.common.net.EgressIpPolicy;
import com.enterprise.ai.control.mcp.infrastructure.McpHubProperties;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.util.StringUtils;

import java.net.InetAddress;
import java.util.Locale;

/** The ReachAI origin employees' browsers and AI tools reach: the configured one, else the request's. */
public final class PlatformPublicOrigin {

    private PlatformPublicOrigin() {
    }

    public static String resolve(McpHubProperties properties, HttpServletRequest request) {
        if (StringUtils.hasText(properties.getPublicBaseUrl())) {
            String configured = properties.getPublicBaseUrl().trim();
            return configured.endsWith("/") ? configured.substring(0, configured.length() - 1) : configured;
        }
        boolean fromTrustedProxy = isFromTrustedProxy(request);
        String scheme = fromTrustedProxy ? safeScheme(firstHeader(request, "X-Forwarded-Proto")) : null;
        if (!StringUtils.hasText(scheme)) {
            scheme = safeScheme(request.getScheme());
        }
        if (!StringUtils.hasText(scheme)) {
            scheme = "http";
        }
        String host = fromTrustedProxy ? safeHost(firstHeader(request, "X-Forwarded-Host")) : null;
        if (!StringUtils.hasText(host)) {
            host = safeHost(firstHeader(request, HttpHeaders.HOST));
        }
        if (!StringUtils.hasText(host)) {
            host = request.getServerName() + ":" + request.getServerPort();
        }
        return scheme + "://" + host;
    }

    private static boolean isFromTrustedProxy(HttpServletRequest request) {
        if (request == null || !StringUtils.hasText(request.getRemoteAddr())) {
            return false;
        }
        try {
            return EgressIpPolicy.isPrivateOrLoopback(InetAddress.getByName(request.getRemoteAddr().trim()));
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String safeScheme(String value) {
        if (!StringUtils.hasText(value)) return null;
        String lower = value.trim().toLowerCase(Locale.ROOT);
        return ("http".equals(lower) || "https".equals(lower)) ? lower : null;
    }

    private static String safeHost(String value) {
        if (!StringUtils.hasText(value)) return null;
        String trimmed = value.trim();
        if (trimmed.length() > 255 || trimmed.chars().anyMatch(ch -> ch <= 0x20 || ch == '/' || ch == '@' || ch == '\\')) {
            return null;
        }
        return trimmed;
    }

    private static String firstHeader(HttpServletRequest request, String name) {
        String value = request.getHeader(name);
        return StringUtils.hasText(value) ? value.split(",")[0].trim() : null;
    }
}
