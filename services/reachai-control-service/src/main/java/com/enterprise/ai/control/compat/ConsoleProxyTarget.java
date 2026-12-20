package com.enterprise.ai.control.compat;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;

/** Forward only the raw path and query to the service selected by server configuration. */
final class ConsoleProxyTarget {
    private ConsoleProxyTarget() {}

    static URI from(String baseUrl, HttpServletRequest request) {
        URI base = URI.create(baseUrl);
        if (base.getHost() == null || base.getRawUserInfo() != null || base.getRawQuery() != null
                || base.getRawFragment() != null || !("http".equalsIgnoreCase(base.getScheme())
                || "https".equalsIgnoreCase(base.getScheme()))) {
            throw new IllegalStateException("Invalid console service base URL");
        }
        String path = request.getRequestURI();
        String query = request.getQueryString();
        if (path == null || !path.startsWith("/") || path.startsWith("//") || path.contains("?")
                || path.contains("#") || path.contains("\\") || (query != null && query.contains("#"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        try {
            String prefix = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
            URI target = URI.create(prefix + path + (query == null || query.isEmpty() ? "" : "?" + query));
            if (!base.getScheme().equals(target.getScheme()) || !base.getRawAuthority().equals(target.getRawAuthority())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
            for (String segment : target.getPath().split("/")) {
                if (segment.equals("..") || segment.equals(".") || segment.contains("\\")) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
                }
            }
            return target;
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
    }
}
