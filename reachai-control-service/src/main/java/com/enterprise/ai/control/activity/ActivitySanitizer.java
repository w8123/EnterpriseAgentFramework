package com.enterprise.ai.control.activity;

import java.net.URI;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Server-side second pass over what a business system reported. SDKs already mask, but ReachAI never trusts
 * that: personal data and credentials in search words, paths, and error messages are masked here again before
 * anything is stored or passed to an LLM.
 */
public final class ActivitySanitizer {

    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern ID_CARD = Pattern.compile("(?<!\\d)\\d{17}[\\dXx](?!\\d)");
    private static final Pattern MOBILE = Pattern.compile("(?<!\\d)(1[3-9]\\d)\\d{4}(\\d{4})(?!\\d)");
    private static final Pattern LONG_NUMBER = Pattern.compile("(?<!\\d)\\d{12,}(?!\\d)");
    private static final Pattern AUTH_SCHEME_SECRET = Pattern.compile(
            "(?i)((?:proxy-)?authorization\\s*[=:：]\\s*(?:bearer|basic|token|digest)\\s+)\\S+");
    private static final Pattern BEARER_OR_BASIC_SECRET = Pattern.compile(
            "(?i)(\\b(?:bearer|basic)\\s+)[A-Za-z0-9._~+/=-]{4,}");
    private static final Pattern JSON_SECRET = Pattern.compile(
            "(?i)(\"(?:password|passwd|pwd|token|access_token|refresh_token|secret|appSecret|app_secret|apiKey|api_key|authorization|cookie|密码|口令)\"\\s*:\\s*\")[^\"]+(\")");
    private static final Pattern KV_SECRET = Pattern.compile(
            "(?i)(password|passwd|pwd|token|access_token|refresh_token|secret|appSecret|app_secret|apiKey|api_key|authorization|cookie|密码|口令)(\\s*[=:：]\\s*|\\s+)\\S+");
    private static final Pattern JWT_OR_API_KEY = Pattern.compile(
            "\\b(?:eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{5,}|sk-[A-Za-z0-9_-]{16,})\\b");
    private static final Pattern ID_SEGMENT = Pattern.compile(
            "^(\\d+|[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}|[0-9a-fA-F]{24,})$");
    private static final Pattern HIGH_ENTROPY_SEGMENT = Pattern.compile("^(?=.*[A-Za-z])(?=.*\\d)[A-Za-z0-9._-]{32,}$");
    private static final Pattern SAFE_PROMPT_PATH = Pattern.compile("^/[A-Za-z0-9_./{}-]{0,160}$");
    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");

    private ActivitySanitizer() {
    }

    public static String text(String value, int maxLength) {
        if (value == null) return null;
        String cleaned = value.codePoints()
                .map(c -> Character.isISOControl(c) ? ' ' : c)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                .toString().replaceAll("\\s+", " ").trim();
        if (cleaned.isEmpty()) return null;
        cleaned = AUTH_SCHEME_SECRET.matcher(cleaned).replaceAll("$1***");
        cleaned = BEARER_OR_BASIC_SECRET.matcher(cleaned).replaceAll("$1***");
        cleaned = JSON_SECRET.matcher(cleaned).replaceAll("$1***$2");
        cleaned = KV_SECRET.matcher(cleaned).replaceAll("$1$2***");
        cleaned = JWT_OR_API_KEY.matcher(cleaned).replaceAll("***");
        cleaned = EMAIL.matcher(cleaned).replaceAll("***@***");
        cleaned = ID_CARD.matcher(cleaned).replaceAll("******************");
        cleaned = MOBILE.matcher(cleaned).replaceAll("$1****$2");
        cleaned = LONG_NUMBER.matcher(cleaned).replaceAll("************");
        return truncate(cleaned, maxLength);
    }

    /** "post /admin-api/erp/customer/12/update" → "POST /admin-api/erp/customer/{id}/update". */
    public static String operationKey(String value) {
        String text = plain(value, 600);
        if (text == null) return null;
        String method = null;
        String path = text;
        int space = text.indexOf(' ');
        if (space > 0) {
            String candidate = text.substring(0, space).toUpperCase(Locale.ROOT);
            if (METHODS.contains(candidate)) {
                method = candidate;
                path = text.substring(space + 1).trim();
            }
        }
        path = path(path);
        if (path == null) return null;
        return truncate(method == null ? path : method + " " + path, 300);
    }

    /** Page or endpoint path only: no scheme, host, query or fragment; ids and PII segments collapse to {id}. */
    public static String path(String value) {
        String text = plain(value, 1000);
        if (text == null) return null;
        if (text.contains("://")) {
            try {
                text = URI.create(text.replace(" ", "%20")).getRawPath();
            } catch (IllegalArgumentException invalid) {
                return null;
            }
        }
        if (text == null) return null;
        int cut = indexOfAny(text, '?', '#');
        if (cut >= 0) text = text.substring(0, cut);
        if (text.isEmpty()) return null;
        if (!text.startsWith("/")) text = "/" + text;
        StringBuilder out = new StringBuilder();
        for (String segment : text.split("/")) {
            if (segment.isEmpty()) continue;
            out.append('/').append(isSensitiveOrIdSegment(segment) ? "{id}" : segment);
        }
        String normalized = out.length() == 0 ? "/" : out.toString();
        return truncate(normalized, 300);
    }

    /** Only normal ASCII route paths may enter LLM insight prompts; rejects attacker-crafted natural language Referers. */
    public static String safePromptPagePath(String path) {
        if (path == null) return null;
        String normalized = path(path);
        return normalized != null && SAFE_PROMPT_PATH.matcher(normalized).matches() ? normalized : null;
    }

    private static boolean isSensitiveOrIdSegment(String segment) {
        return ID_SEGMENT.matcher(segment).matches()
                || ID_CARD.matcher(segment).find()
                || EMAIL.matcher(segment).find()
                || MOBILE.matcher(segment).find()
                || LONG_NUMBER.matcher(segment).find()
                || JWT_OR_API_KEY.matcher(segment).find()
                || HIGH_ENTROPY_SEGMENT.matcher(segment).matches();
    }

    public static String plain(String value, int maxLength) {
        if (value == null) return null;
        String cleaned = value.codePoints()
                .map(c -> Character.isISOControl(c) ? ' ' : c)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                .toString().trim();
        return cleaned.isEmpty() ? null : truncate(cleaned, maxLength);
    }

    static String truncate(String value, int maxLength) {
        if (value == null || value.codePointCount(0, value.length()) <= maxLength) return value;
        return value.substring(0, value.offsetByCodePoints(0, maxLength));
    }

    private static int indexOfAny(String text, char... chars) {
        int best = -1;
        for (char c : chars) {
            int index = text.indexOf(c);
            if (index >= 0 && (best < 0 || index < best)) best = index;
        }
        return best;
    }
}
