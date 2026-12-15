package com.enterprise.ai.vector;

import java.nio.charset.StandardCharsets;

/**
 * Milvus VarChar 字段长度按 UTF-8 字节数校验（非 Java UTF-16 char 长度）。
 * 提供按完整 Unicode 码点边界安全截断的工具方法。
 */
public final class MilvusTextTruncator {

    public static final int DEFAULT_MAX_CONTENT_UTF8_BYTES = 8000;

    private MilvusTextTruncator() {
    }

    public static String truncateContent(String text) {
        return truncateUtf8(text, DEFAULT_MAX_CONTENT_UTF8_BYTES);
    }

    public static String truncateUtf8(String text, int maxBytes) {
        if (text == null || text.isEmpty() || maxBytes <= 0) {
            return "";
        }
        if ((long) text.length() * 4L <= maxBytes) {
            return text;
        }
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        if (utf8.length <= maxBytes) {
            return text;
        }
        int byteCount = 0;
        int charIndex = 0;
        int length = text.length();
        while (charIndex < length) {
            int cp = text.codePointAt(charIndex);
            int cpBytes = cp <= 0x7F ? 1 : (cp <= 0x7FF ? 2 : (cp <= 0xFFFF ? 3 : 4));
            if (byteCount + cpBytes > maxBytes) {
                break;
            }
            byteCount += cpBytes;
            charIndex += Character.charCount(cp);
        }
        return text.substring(0, charIndex);
    }
}
