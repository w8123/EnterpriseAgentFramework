package com.enterprise.ai.common.internalauth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Shared fail-closed path canonicalizer for internal HMAC filters across
 * Capability, Knowledge, and Runtime services.
 *
 * <p>Spring MVC strips matrix parameters ({@code ;v=1}), decodes percent-encoded
 * path octets ({@code %69nternal}), and normalizes duplicate slashes or dot
 * segments before controller dispatch. Security gates and HMAC canonical strings
 * must operate on the same canonical path and fail closed on malformed encodings.</p>
 */
public final class InternalHttpPathCanonicalizer {

    /**
     * Sentinel returned when a request URI contains malformed percent-encoding
     * or an embedded NUL character so callers never skip authentication filters.
     */
    public static final String MALFORMED_PATH = "\u0000MALFORMED_URI";

    private InternalHttpPathCanonicalizer() {
    }

    public static boolean isMalformedPath(String canonicalPath) {
        return MALFORMED_PATH.equals(canonicalPath);
    }

    /**
     * Canonicalizes {@link HttpServletRequest#getRequestURI()}, stripping the
     * canonicalized servlet {@code contextPath} (or any matching fallback prefix)
     * after UTF-8 percent-decoding, matrix-parameter removal, and segment folding.
     */
    public static String canonicalize(HttpServletRequest request, String... fallbackContextPrefixes) {
        if (request == null) {
            return "/";
        }
        String rawUri = request.getRequestURI();
        if (rawUri == null) {
            return "/";
        }
        String rawContext = request.getContextPath();
        // Strip an exact raw context prefix first when present on a clean segment boundary,
        // while still canonicalizing encoded/matrix context variants below.
        if (rawContext != null && !rawContext.isEmpty() && rawUri.startsWith(rawContext)
                && (rawUri.length() == rawContext.length()
                || rawUri.charAt(rawContext.length()) == '/'
                || rawUri.charAt(rawContext.length()) == ';'
                || rawUri.charAt(rawContext.length()) == '\\')) {
            rawUri = rawUri.substring(rawContext.length());
            rawContext = null;
        }
        String canonical = canonicalizePath(rawUri);
        if (isMalformedPath(canonical)) {
            return MALFORMED_PATH;
        }
        if (rawContext != null && !rawContext.isEmpty()) {
            String canonicalContext = canonicalizePath(rawContext);
            if (isMalformedPath(canonicalContext)) {
                return MALFORMED_PATH;
            }
            canonical = stripPrefixIfMatched(canonical, canonicalContext);
        } else if (fallbackContextPrefixes != null) {
            for (String fallback : fallbackContextPrefixes) {
                if (fallback == null || fallback.isBlank()) {
                    continue;
                }
                String canonicalFallback = canonicalizePath(fallback);
                if (!isMalformedPath(canonicalFallback) && !"/".equals(canonicalFallback)) {
                    String stripped = stripPrefixIfMatched(canonical, canonicalFallback);
                    if (!stripped.equals(canonical)) {
                        canonical = stripped;
                        break;
                    }
                }
            }
        }
        return canonical;
    }

    /**
     * Canonicalizes a raw URL path (without scheme/authority/query).
     * Returns {@link #MALFORMED_PATH} when percent-decoding fails or yields NUL.
     */
    public static String canonicalizePath(String rawPath) {
        if (rawPath == null) {
            return null;
        }
        if (rawPath.isBlank()) {
            return "/";
        }
        String decoded;
        try {
            decoded = UriUtils.decode(rawPath, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformedEncoding) {
            return MALFORMED_PATH;
        }
        if (decoded.indexOf('\0') >= 0) {
            return MALFORMED_PATH;
        }
        String slashNormalized = decoded.replace('\\', '/');
        StringBuilder withoutMatrixParameters = new StringBuilder(slashNormalized.length());
        boolean inMatrixParameter = false;
        for (int index = 0; index < slashNormalized.length(); index++) {
            char current = slashNormalized.charAt(index);
            if (current == ';') {
                inMatrixParameter = true;
                continue;
            }
            if (current == '/') {
                inMatrixParameter = false;
                withoutMatrixParameters.append(current);
                continue;
            }
            if (!inMatrixParameter) {
                withoutMatrixParameters.append(current);
            }
        }

        Deque<String> segments = new ArrayDeque<>();
        for (String segment : withoutMatrixParameters.toString().split("/+")) {
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                if (!segments.isEmpty()) {
                    segments.removeLast();
                }
                continue;
            }
            segments.addLast(segment);
        }
        return segments.isEmpty() ? "/" : "/" + String.join("/", segments);
    }

    private static String stripPrefixIfMatched(String canonicalPath, String canonicalPrefix) {
        if (canonicalPrefix == null || "/".equals(canonicalPrefix)) {
            return canonicalPath;
        }
        if (canonicalPath.equals(canonicalPrefix)) {
            return "/";
        }
        if (canonicalPath.startsWith(canonicalPrefix + "/")) {
            return canonicalPath.substring(canonicalPrefix.length());
        }
        return canonicalPath;
    }
}
