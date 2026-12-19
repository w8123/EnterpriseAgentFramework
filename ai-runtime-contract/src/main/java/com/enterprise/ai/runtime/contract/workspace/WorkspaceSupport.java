package com.enterprise.ai.runtime.contract.workspace;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Internal validation utilities for UTF-16 boundaries, identifiers, numbers, and controlled UI strings.
 */
final class WorkspaceSupport {

    private static final Set<String> FORBIDDEN_OBJECT_KEYS = Set.of(
            "__proto__", "constructor", "prototype");

    private static final Pattern SAFE_KEY_PATTERN = Pattern.compile("[A-Za-z0-9_.-]{1,64}");

    private static final Pattern HTML_TAG_PATTERN = Pattern.compile(
            "(?is)<\\s*/?\\s*[a-z!][a-z0-9:-]*[^>]*>|<!--|-->|"
                    + "<\\s*/?\\s*(?:script|style|iframe|svg|img|object|embed|link|meta|form|base|applet)\\b");

    private static final Pattern SCRIPT_OR_STYLE_PATTERN = Pattern.compile(
            "(?is)\\bon[a-z]{2,24}\\s*=|\\bstyle\\s*=|\\bexpression\\s*\\(|@import\\b|\\burl\\s*\\(|"
                    + "-moz-binding\\s*:|\\bbehavior\\s*:");

    private static final Pattern URL_OR_SCHEME_PATTERN = Pattern.compile(
            "(?i)(?:\\b(?:https?|ftp|wss?|file)\\s*://|"
                    + "\\b(?:javascript|vbscript)\\s*:|"
                    + "\\bdata\\s*:[A-Za-z0-9.+/-]*(?:;[A-Za-z0-9=._+-]+)*,|"
                    + "\\bblob\\s*:(?:https?://|null/|[^\\s]{4,})|"
                    + "\\bmailto\\s*:[^\\s@]+@[^\\s]+|"
                    + "\\btel\\s*:[+0-9()\\-]{3,}|"
                    + "\\babout\\s*:(?:blank|srcdoc)\\b|"
                    + "(?<![A-Za-z0-9:])//[A-Za-z0-9.-]+\\.[A-Za-z]{2,}|"
                    + "\\[[^\\]]*]\\s*\\(\\s*(?:[a-z][a-z0-9+.-]*://|(?:javascript|vbscript|data|mailto|tel):|/|\\\\|\\.{1,2}/)[^)]*\\))");

    private WorkspaceSupport() {
    }

    static Map<String, Object> requireObjectMap(Object raw, String code, String fieldName) {
        if (!(raw instanceof Map<?, ?> map)) {
            throw new WorkspaceValidationException(code, fieldName + " must be an object");
        }
        Map<String, Object> normalized = new LinkedHashMap<>(map.size());
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key) || key.isEmpty()) {
                throw new WorkspaceValidationException(code, fieldName + " contains a non-string or empty property key");
            }
            if (FORBIDDEN_OBJECT_KEYS.contains(key)) {
                throw new WorkspaceValidationException(code, fieldName + " contains forbidden key: " + key);
            }
            normalized.put(key, entry.getValue());
        }
        return normalized;
    }

    static void requireAllowedKeys(Map<String, Object> map, Set<String> allowedKeys, String code, String context) {
        for (String key : map.keySet()) {
            if (!allowedKeys.contains(key)) {
                throw new WorkspaceValidationException(code,
                        context + " contains unsupported or forbidden property '" + key + "'");
            }
        }
    }

    static String requireIdentifier(Object raw, int maxLength, String code, String fieldName) {
        if (!(raw instanceof String text)) {
            throw new WorkspaceValidationException(code, fieldName + " must be a string");
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty() || trimmed.length() > maxLength) {
            throw new WorkspaceValidationException(code,
                    fieldName + " must be non-blank and at most " + maxLength + " characters");
        }
        if (FORBIDDEN_OBJECT_KEYS.contains(trimmed)) {
            throw new WorkspaceValidationException(code, fieldName + " uses a reserved identifier");
        }
        ensureValidUtf16AndNoControlChars(trimmed, false, code, fieldName);
        return trimmed;
    }

    static String requireComponentKey(Object raw, String fieldName) {
        String key = requireIdentifier(raw, WorkspaceLimits.MAX_COMPONENT_KEY_LENGTH,
                "WORKSPACE_COMPONENT_INVALID", fieldName);
        if (!SAFE_KEY_PATTERN.matcher(key).matches()) {
            throw new WorkspaceValidationException("WORKSPACE_COMPONENT_INVALID",
                    fieldName + " must match [A-Za-z0-9_.-]{1,64}");
        }
        return key;
    }

    static String requireText(Object raw,
                              int maxLength,
                              boolean allowEmpty,
                              boolean allowMultiline,
                              String code,
                              String fieldName) {
        if (!(raw instanceof String text)) {
            throw new WorkspaceValidationException(code, fieldName + " must be a string");
        }
        if (!allowEmpty && text.trim().isEmpty()) {
            throw new WorkspaceValidationException(code, fieldName + " must not be blank");
        }
        if (text.length() > maxLength) {
            throw new WorkspaceValidationException(code,
                    fieldName + " exceeds maximum length of " + maxLength + " UTF-16 code units");
        }
        ensureValidUtf16AndNoControlChars(text, allowMultiline, code, fieldName);
        return text;
    }

    static String optionalText(Object raw,
                               int maxLength,
                               boolean allowMultiline,
                               String code,
                               String fieldName) {
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof String text)) {
            throw new WorkspaceValidationException(code, fieldName + " must be a string when present");
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > maxLength) {
            throw new WorkspaceValidationException(code,
                    fieldName + " exceeds maximum length of " + maxLength + " UTF-16 code units");
        }
        ensureValidUtf16AndNoControlChars(trimmed, allowMultiline, code, fieldName);
        return trimmed;
    }

    static String requireSafeUiString(Object raw,
                                      int maxLength,
                                      boolean allowEmpty,
                                      boolean allowMultiline,
                                      String fieldName) {
        String value = requireText(raw, maxLength, allowEmpty, allowMultiline,
                "WORKSPACE_COMPONENT_INVALID", fieldName);
        ensureNoHtmlScriptStyleOrUrl(value, fieldName);
        return value;
    }

    static void ensureNoHtmlScriptStyleOrUrl(String value, String fieldName) {
        if (HTML_TAG_PATTERN.matcher(value).find()) {
            throw new WorkspaceValidationException("WORKSPACE_COMPONENT_INVALID",
                    fieldName + " must not contain HTML or markup tags");
        }
        if (SCRIPT_OR_STYLE_PATTERN.matcher(value).find()) {
            throw new WorkspaceValidationException("WORKSPACE_COMPONENT_INVALID",
                    fieldName + " must not contain scripts, event handlers, or inline styles");
        }
        if (URL_OR_SCHEME_PATTERN.matcher(value).find()) {
            throw new WorkspaceValidationException("WORKSPACE_COMPONENT_INVALID",
                    fieldName + " must not contain URLs or URI schemes");
        }
    }

    static void ensureValidUtf16AndNoControlChars(String text,
                                                  boolean allowMultiline,
                                                  String code,
                                                  String fieldName) {
        int len = text.length();
        for (int i = 0; i < len; i++) {
            char ch = text.charAt(i);
            if (Character.isHighSurrogate(ch)) {
                if (i + 1 >= len || !Character.isLowSurrogate(text.charAt(i + 1))) {
                    throw new WorkspaceValidationException(code,
                            fieldName + " contains an unpaired UTF-16 high surrogate");
                }
                i++;
                continue;
            }
            if (Character.isLowSurrogate(ch)) {
                throw new WorkspaceValidationException(code,
                        fieldName + " contains an unpaired UTF-16 low surrogate");
            }
            if (isBidiOverride(ch)) {
                throw new WorkspaceValidationException(code,
                        fieldName + " contains forbidden bidirectional control characters");
            }
            if (ch < 0x20 || ch == 0x7F) {
                if (allowMultiline && (ch == '\n' || ch == '\r' || ch == '\t')) {
                    continue;
                }
                if (!allowMultiline && ch == '\t') {
                    continue;
                }
                throw new WorkspaceValidationException(code,
                        fieldName + " contains forbidden control characters");
            }
        }
    }

    private static boolean isBidiOverride(char ch) {
        return (ch >= '\u202A' && ch <= '\u202E') || (ch >= '\u2066' && ch <= '\u2069');
    }

    static boolean isSurrogateSplit(String text, int utf16Offset) {
        return utf16Offset > 0
                && utf16Offset < text.length()
                && Character.isHighSurrogate(text.charAt(utf16Offset - 1))
                && Character.isLowSurrogate(text.charAt(utf16Offset));
    }

    static long requireNonNegativeLong(Object raw, String code, String fieldName) {
        long value = requireExactLong(raw, code, fieldName);
        if (value < 0L) {
            throw new WorkspaceValidationException(code, fieldName + " must be >= 0");
        }
        return value;
    }

    static int requireIntInRange(Object raw, int min, int max, String code, String fieldName) {
        long value = requireExactLong(raw, code, fieldName);
        if (value < min || value > max) {
            throw new WorkspaceValidationException(code,
                    fieldName + " must be between " + min + " and " + max);
        }
        return (int) value;
    }

    static long requireExactLong(Object raw, String code, String fieldName) {
        if (!(raw instanceof Number number) || raw instanceof Double d && (!Double.isFinite(d))
                || raw instanceof Float f && (!Float.isFinite(f))) {
            throw new WorkspaceValidationException(code, fieldName + " must be an integer number");
        }
        try {
            return new BigDecimal(number.toString()).longValueExact();
        } catch (ArithmeticException | NumberFormatException ex) {
            throw new WorkspaceValidationException(code, fieldName + " must be an exact integer");
        }
    }

    static double requireFiniteDoubleInRange(Object raw,
                                             double min,
                                             double max,
                                             String code,
                                             String fieldName) {
        if (!(raw instanceof Number number)) {
            throw new WorkspaceValidationException(code, fieldName + " must be a finite number");
        }
        double value = number.doubleValue();
        if (!Double.isFinite(value) || value < min || value > max) {
            throw new WorkspaceValidationException(code,
                    fieldName + " must be a finite number between " + min + " and " + max);
        }
        return value;
    }

    static Number compactNumber(long value) {
        if (value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE) {
            return (int) value;
        }
        return value;
    }

    static Number compactDouble(double value) {
        if (value == Math.rint(value) && value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE) {
            return (int) value;
        }
        return value;
    }
}
