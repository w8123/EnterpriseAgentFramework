package com.enterprise.ai.agent.capability.catalog.scan;

import java.util.List;
import java.util.regex.Pattern;

/** Shared validation for project edits and initial SDK enrollment. */
public final class ProjectBackground {
    private ProjectBackground() { }

    static final int MAX_PROJECT_BACKGROUND_CHARS = 3000;
    private static final List<Pattern> PROJECT_BACKGROUND_SECRET_PATTERNS = List.of(
            Pattern.compile("-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----"),
            Pattern.compile("(?i)\\b(?:https?|ftp|mysql|postgresql|postgres|redis|mongodb|amqp)://[^/\\s:?#@]*:[^/\\s?#@]+@"),
            Pattern.compile("\\b(?:rpi|rai|rak|ras|ren|aic)_[A-Za-z0-9_-]{16,}\\b"),
            Pattern.compile("\\b(?:sk-[A-Za-z0-9_-]{20,}|gh[pousr]_[A-Za-z0-9_]{20,}|github_pat_[A-Za-z0-9_]{20,}|xox[baprs]-[A-Za-z0-9-]{16,}|AKIA[0-9A-Z]{16})\\b"),
            Pattern.compile("\\beyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\b"),
            Pattern.compile("(?i)authorization\\s*[:=]\\s*(?:bearer|basic)\\s+\\S+"),
            Pattern.compile("(?i)\\bbearer\\s+[A-Za-z0-9._~+/=-]{20,}\\b"),
            Pattern.compile("(?i)(?:\\b(?:password|passwd|pwd|app[_-]?secret|client[_-]?secret|secret[_-]?key|api[_-]?key|access[_-]?key|access[_-]?token|refresh[_-]?token|private[_-]?key)\\b|(?:密码|口令|密钥|私钥))\\s*[:=：]\\s*['\"]?(?!(?:null|none|true|false|header|query|cookie|bearer|basic|oauth2?|jwt)\\b)[A-Za-z0-9._~+/=@!$%^&*-]{6,}")
    );

    private static final Pattern HEADER_NAME = Pattern.compile("[a-zA-Z0-9-]+");
    private static final Pattern HEADER_VALUE = Pattern.compile("\\s*[:=]\\s*\\S");

    private static boolean hasCredentialHeader(String text) {
        var names = HEADER_NAME.matcher(text);
        var value = HEADER_VALUE.matcher(text);
        while (names.find()) {
            String name = names.group().toLowerCase(java.util.Locale.ROOT);
            if (name.contains("x-reachai-") && (name.endsWith("key") || name.endsWith("secret")
                    || name.endsWith("token") || name.endsWith("signature"))
                    && value.region(names.end(), text.length()).lookingAt()) return true;
        }
        return false;
    }

    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        if (raw.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("项目背景包含非法控制字符");
        }
        String trimmed = raw.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > MAX_PROJECT_BACKGROUND_CHARS) {
            throw new IllegalArgumentException("项目背景不能超过 " + MAX_PROJECT_BACKGROUND_CHARS + " 个字符");
        }
        if (hasCredentialHeader(trimmed)) {
            throw new IllegalArgumentException("项目背景不能包含密钥、令牌、密码或带凭据的地址");
        }
        for (Pattern pattern : PROJECT_BACKGROUND_SECRET_PATTERNS) {
            if (pattern.matcher(trimmed).find()) {
                throw new IllegalArgumentException("项目背景不能包含密钥、令牌、密码或带凭据的地址");
            }
        }
        return trimmed;
    }
}
