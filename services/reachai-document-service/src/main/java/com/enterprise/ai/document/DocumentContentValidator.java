package com.enterprise.ai.document;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Validates and bounds structured document {@code content} JSON payloads:
 * <ul>
 *   <li>Enforces the 12 MiB UTF-8 byte ceiling (HTTP 413 on overflow).</li>
 *   <li>Requires non-empty {@code blocks} array where every block has {@code id}, {@code kind}, {@code text}.</li>
 *   <li>Blocks arbitrary raw HTML rendering fields/tags and credential storage while allowing
 *       the original DOCX Base64 payload in content.originalDocx.</li>
 * </ul>
 */
final class DocumentContentValidator {

    static final int DEFAULT_MAX_CONTENT_BYTES = 12 * 1024 * 1024;

    private static final int MAX_BLOCKS = 50_000;
    private static final int MAX_JSON_DEPTH = 32;
    private static final int MAX_JSON_NODES = 200_000;
    private static final int MAX_FIELD_NAME_LENGTH = 128;
    private static final int MAX_BLOCK_ID_LENGTH = 128;
    private static final int MAX_BLOCK_KIND_LENGTH = 64;
    private static final int REGEX_CREDENTIAL_SCAN_MAX_CHARS = 65_536;

    private static final Pattern BLOCK_KIND_PATTERN = Pattern.compile("^[A-Za-z0-9_.:-]{1,64}$");

    private static final Set<String> FORBIDDEN_BLOCK_KINDS = Set.of(
            "html", "rawhtml", "unsafehtml", "innerhtml", "outerhtml",
            "script", "javascript", "iframe", "embed", "object", "applet", "style", "svgraw"
    );

    private static final Set<String> FORBIDDEN_HTML_KEYS = Set.of(
            "html", "rawhtml", "innerhtml", "outerhtml", "dangerouslysetinnerhtml",
            "srcdoc", "onload", "onerror", "onclick", "onmouseover", "onfocus", "onmouseenter"
    );

    private static final Set<String> FORBIDDEN_CREDENTIAL_KEYS = Set.of(
            "password", "passwd", "pwd", "apikey", "secretkey", "clientsecret",
            "accesstoken", "refreshtoken", "idtoken", "bearertoken", "privatekey",
            "secret", "credential", "credentials", "authorization", "sessiontoken",
            "cookie", "setcookie", "jdbcpassword"
    );

    private static final Set<String> URL_LIKE_KEYS = Set.of(
            "url", "href", "src", "link", "action", "formaction"
    );

    private static final Set<String> ALLOWED_BASE64_DATA_URI_PREFIXES = Set.of(
            "data:application/vnd.openxmlformats-officedocument.wordprocessingml.document;base64,",
            "data:application/octet-stream;base64,"
    );

    private static final Pattern EXECUTABLE_HTML_PATTERN = Pattern.compile(
            "(?i)<\\s*/?\\s*(?:script|iframe|object|embed|applet|meta|link|style|base|form)\\b"
                    + "|<[^>]{1,500}\\bon(?:error|load|click|mouseover|focus|mouseenter|submit)\\s*="
                    + "|\\b(?:javascript|vbscript)\\s*:"
                    + "|\\bdata\\s*:\\s*(?:text/html|image/svg\\+xml)\\b"
    );

    private static final Pattern CREDENTIAL_VALUE_PATTERN = Pattern.compile(
            "(?i)-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----"
                    + "|\\bBearer\\s+[A-Za-z0-9._~+/=-]{20,}"
                    + "|\\bsk-(?:proj-|live-|test-)?[A-Za-z0-9]{20,}\\b"
                    + "|\\bgh[pousr]_[A-Za-z0-9]{30,}\\b"
                    + "|jdbc:[a-z0-9]+://[^\\s\"']*(?:password|passwd)="
    );

    private final ObjectMapper objectMapper;
    private final int maxContentBytes;

    DocumentContentValidator(ObjectMapper objectMapper, int maxContentBytes) {
        this.objectMapper = objectMapper;
        this.maxContentBytes = maxContentBytes > 0 ? maxContentBytes : DEFAULT_MAX_CONTENT_BYTES;
    }

    ValidatedContent validateAndSerialize(JsonNode content) {
        if (content == null || !content.isObject()) {
            throw badRequest("content 必须为结构化 JSON 对象");
        }

        byte[] utf8Bytes;
        try {
            utf8Bytes = objectMapper.writeValueAsBytes(content);
        } catch (JsonProcessingException failure) {
            throw badRequest("content JSON 序列化失败");
        }
        if (utf8Bytes.length > maxContentBytes) {
            throw new ResponseStatusException(
                    HttpStatus.PAYLOAD_TOO_LARGE,
                    "文档内容超过 " + (maxContentBytes / (1024 * 1024)) + " MiB 上限");
        }

        if (content.has("originalPdf") && !PdfEngine.isPdf(content)) {
            throw badRequest("非 PDF 草稿不能带有 PDF 原件");
        }
        if (PdfEngine.isPdf(content) && (!content.path("originalPdf").isTextual()
                || !content.path("comments").isArray() || !content.path("suggestions").isArray())) {
            throw badRequest("PDF 正文或审阅记录不完整");
        }
        if (content.has("originalDocx")) {
            String original = content.get("originalDocx").textValue();
            if (original == null || original.isEmpty() || original.length() % 4 != 0) {
                throw badRequest("content.originalDocx 必须为非空 Base64 字符串");
            }
            try {
                java.util.Base64.getDecoder().decode(original);
            } catch (IllegalArgumentException invalid) {
                throw badRequest("content.originalDocx 必须为标准 Base64 编码");
            }
        }
        validateBlocks(content.get("blocks"));
        validateOptionalArray(content, "comments");
        validateOptionalArray(content, "suggestions");

        int[] nodeCounter = {0};
        inspectNode(content, null, 0, nodeCounter);

        String json = new String(utf8Bytes, StandardCharsets.UTF_8);
        return new ValidatedContent(content, json, utf8Bytes.length, sha256Hex(utf8Bytes));
    }

    private static void validateBlocks(JsonNode blocks) {
        if (blocks == null || !blocks.isArray() || blocks.isEmpty()) {
            throw badRequest("content.blocks 必须为非空数组");
        }
        if (blocks.size() > MAX_BLOCKS) {
            throw badRequest("content.blocks 数量超出上限");
        }
        for (int i = 0; i < blocks.size(); i++) {
            JsonNode block = blocks.get(i);
            if (block == null || !block.isObject()) {
                throw badRequest("content.blocks[" + i + "] 必须为 JSON 对象");
            }
            requireNonBlankSingleLine(block.get("id"), "content.blocks[" + i + "].id", MAX_BLOCK_ID_LENGTH);
            String kind = requireNonBlankSingleLine(
                    block.get("kind"), "content.blocks[" + i + "].kind", MAX_BLOCK_KIND_LENGTH);
            if (!BLOCK_KIND_PATTERN.matcher(kind).matches()) {
                throw badRequest("content.blocks[" + i + "].kind 格式非法");
            }
            String normalizedKind = normalizeKey(kind);
            if (FORBIDDEN_BLOCK_KINDS.contains(normalizedKind)) {
                throw badRequest("content.blocks[" + i + "].kind 禁止使用可渲染原始 HTML 或脚本类型: " + kind);
            }
            JsonNode textNode = block.get("text");
            if (textNode == null || !textNode.isTextual()) {
                throw badRequest("content.blocks[" + i + "].text 必须为字符串");
            }
        }
    }

    private static void validateOptionalArray(JsonNode root, String fieldName) {
        JsonNode field = root.get(fieldName);
        if (field != null && !field.isNull() && !field.isArray()) {
            throw badRequest("content." + fieldName + " 必须为数组");
        }
    }

    private static void inspectNode(JsonNode node, String currentField, int depth, int[] nodeCounter) {
        if (depth > MAX_JSON_DEPTH) {
            throw badRequest("content JSON 嵌套层级超出安全上限");
        }
        if (++nodeCounter[0] > MAX_JSON_NODES) {
            throw badRequest("content JSON 节点数量超出安全上限");
        }
        if (node == null || node.isNull() || node.isNumber() || node.isBoolean()) {
            return;
        }
        if (node.isTextual()) {
            inspectTextValue(currentField, node.asText());
            return;
        }
        if (node.isArray()) {
            for (JsonNode child : node) {
                inspectNode(child, currentField, depth + 1, nodeCounter);
            }
            return;
        }
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                String key = entry.getKey();
                validateFieldKey(key);
                inspectNode(entry.getValue(), key, depth + 1, nodeCounter);
            }
            return;
        }
        throw badRequest("content 包含不支持的 JSON 节点类型");
    }

    private static void validateFieldKey(String key) {
        if (key == null || key.isBlank() || key.length() > MAX_FIELD_NAME_LENGTH || containsControlChars(key)) {
            throw badRequest("content 包含非法字段名");
        }
        String normalized = normalizeKey(key);
        if (FORBIDDEN_HTML_KEYS.contains(normalized)) {
            throw badRequest("文档内容禁止包含可渲染原始 HTML 字段: " + key);
        }
        if (FORBIDDEN_CREDENTIAL_KEYS.contains(normalized)) {
            throw badRequest("文档内容禁止存储凭据字段: " + key);
        }
    }

    private static void inspectTextValue(String fieldName, String value) {
        if (value.indexOf('\0') >= 0) {
            throw badRequest("文档内容禁止包含空字节");
        }
        String normalizedField = fieldName == null ? "" : normalizeKey(fieldName);
        if (URL_LIKE_KEYS.contains(normalizedField)) {
            String trimmedLower = value.strip().toLowerCase(Locale.ROOT);
            if (trimmedLower.startsWith("javascript:")
                    || trimmedLower.startsWith("vbscript:")
                    || trimmedLower.startsWith("data:text/html")
                    || trimmedLower.startsWith("data:image/svg+xml")) {
                throw badRequest("文档链接禁止使用不安全协议");
            }
        }
        if (normalizedField.endsWith("base64")) {
            validateBase64Payload(fieldName, value);
        }
        if (value.contains("-----BEGIN ") && value.contains("PRIVATE KEY-----")) {
            throw badRequest("文档内容禁止存储私钥凭据");
        }
        if ((value.indexOf('<') >= 0 || value.indexOf(':') >= 0)
                && EXECUTABLE_HTML_PATTERN.matcher(value).find()) {
            throw badRequest("文档内容禁止包含可执行 HTML 或脚本载荷");
        }
        if (value.length() <= REGEX_CREDENTIAL_SCAN_MAX_CHARS
                && CREDENTIAL_VALUE_PATTERN.matcher(value).find()) {
            throw badRequest("文档内容禁止存储密钥或访问令牌凭据");
        }
    }

    private static void validateBase64Payload(String fieldName, String rawValue) {
        if (rawValue == null || rawValue.isBlank()) {
            throw badRequest("Base64 字段不能为空: " + fieldName);
        }
        String payload = rawValue.strip();
        if (payload.regionMatches(true, 0, "data:", 0, 5)) {
            String lower = payload.toLowerCase(Locale.ROOT);
            String matchedPrefix = null;
            for (String allowed : ALLOWED_BASE64_DATA_URI_PREFIXES) {
                if (lower.startsWith(allowed)) {
                    matchedPrefix = allowed;
                    break;
                }
            }
            if (matchedPrefix == null) {
                throw badRequest("Base64 元数据仅支持受控二进制/DOCX 数据前缀: " + fieldName);
            }
            payload = payload.substring(matchedPrefix.length());
        }

        int charCount = 0;
        int paddingCount = 0;
        for (int i = 0; i < payload.length(); i++) {
            char c = payload.charAt(i);
            if (c == '\r' || c == '\n' || c == ' ' || c == '\t') {
                continue;
            }
            charCount++;
            if (c == '=') {
                paddingCount++;
                if (paddingCount > 2) {
                    throw badRequest("非法 Base64 编码内容: " + fieldName);
                }
            } else if (paddingCount > 0 || !isBase64Alphabet(c)) {
                throw badRequest("非法 Base64 编码内容: " + fieldName);
            }
        }
        if (charCount < 4 || (charCount % 4) == 1) {
            throw badRequest("非法 Base64 编码长度: " + fieldName);
        }
    }

    private static boolean isBase64Alphabet(char c) {
        return (c >= 'A' && c <= 'Z')
                || (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9')
                || c == '+' || c == '/'
                || c == '-' || c == '_';
    }

    static String requireNonBlankSingleLine(JsonNode node, String fieldLabel, int maxLength) {
        if (node == null || !node.isTextual()) {
            throw badRequest(fieldLabel + " 必须为非空字符串");
        }
        String trimmed = node.asText().trim();
        if (trimmed.isEmpty()) {
            throw badRequest(fieldLabel + " 不能为空");
        }
        if (trimmed.length() > maxLength) {
            throw badRequest(fieldLabel + " 长度不能超过 " + maxLength);
        }
        if (containsControlChars(trimmed)) {
            throw badRequest(fieldLabel + " 包含非法控制字符");
        }
        return trimmed;
    }

    static boolean containsControlChars(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= 0x1F || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeKey(String key) {
        StringBuilder sb = new StringBuilder(key.length());
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c != '_' && c != '-' && c != '.') {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }

    static String sha256Hex(String text) {
        return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }

    static String sha256Hex(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    record ValidatedContent(JsonNode node, String json, int byteLength, String sha256) {
    }
}
