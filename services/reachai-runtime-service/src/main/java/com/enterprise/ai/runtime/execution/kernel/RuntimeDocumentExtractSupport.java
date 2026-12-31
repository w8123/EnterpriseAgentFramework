package com.enterprise.ai.runtime.execution.kernel;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Document normalization and structured field extraction for DOCUMENT_EXTRACT nodes.
 * Supports plain text, HTML, Markdown, CSV, JSON, UTF-8 base64/data-URI payloads in-memory,
 * and delegates binary documents (PDF, DOCX, XLSX, PPTX, images) to an optional
 * {@link BinaryDocumentParser} backed by Knowledge's Docling / JavaFast parse router.
 */
final class RuntimeDocumentExtractSupport {

    static final int MAX_DOCUMENT_CHARS = 2 * 1024 * 1024;
    static final int MAX_BINARY_DECODED_BYTES = 12 * 1024 * 1024;
    static final Set<String> SUPPORTED_FORMATS = Set.of("text", "markdown", "json");
    private static final int MAX_REGEX_LENGTH = 512;

    private static final Pattern HTML_TAG_DETECT = Pattern.compile("(?is)<\\s*(html|body|div|p|h[1-6]|table|ul|ol|li|br|span|article|section)\\b[^>]*>");
    private static final Pattern SCRIPT_STYLE_BLOCK = Pattern.compile("(?is)<(script|style)[^>]*>.*?</\\1>");
    private static final Pattern HTML_TAG_ANY = Pattern.compile("(?s)<[^>]+>");
    private static final Pattern DATA_URI_PATTERN = Pattern.compile("(?is)^data:([^;,]+)?(?:;charset=[^;,]+)?;base64,([A-Za-z0-9+/=\\r\\n]+)$");
    private static final Pattern PATH_EXPR = Pattern.compile("^(?:[A-Za-z_][A-Za-z0-9_]*|\\d+|\\[\\d+\\])(\\.[A-Za-z0-9_]+|\\[\\d+\\])*$");

    @FunctionalInterface
    interface BinaryDocumentParser {
        ParsedBinary parse(String fileName, String mimeType, String base64);
    }

    record ParsedBinary(String text, String markdown) { }

    static final class DocumentExtractException extends RuntimeException {
        private final String code;
        private final boolean retryable;

        DocumentExtractException(String code, String message, boolean retryable) {
            super(message);
            this.code = code;
            this.retryable = retryable;
        }

        String code() {
            return code;
        }

        boolean retryable() {
            return retryable;
        }
    }

    private final ObjectMapper objectMapper;
    private volatile BinaryDocumentParser binaryDocumentParser;
    private volatile RuntimeWorkflowFileResolver workflowFileResolver;

    RuntimeDocumentExtractSupport(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    void setBinaryDocumentParser(BinaryDocumentParser binaryDocumentParser) {
        this.binaryDocumentParser = binaryDocumentParser;
    }

    void setWorkflowFileResolver(RuntimeWorkflowFileResolver workflowFileResolver) {
        this.workflowFileResolver = workflowFileResolver;
    }

    record ExtractedDocument(String answer, Map<String, Object> structuredOutput, int charCount, int fieldCount) { }
    ExtractedDocument extract(Object rawSource, String format, List<?> rawFields, String workflowId) {
        String normalizedFormat = StringUtils.hasText(format) ? format.trim().toLowerCase(Locale.ROOT) : "text";
        if (!SUPPORTED_FORMATS.contains(normalizedFormat)) {
            throw new IllegalArgumentException("DOCUMENT_EXTRACT format must be text, markdown or json");
        }
        String rawText = coerceSourceToText(rawSource, normalizedFormat, workflowId);
        if (rawText.length() > MAX_DOCUMENT_CHARS) {
            throw new IllegalArgumentException("DOCUMENT_EXTRACT document exceeds maximum size (" + MAX_DOCUMENT_CHARS + " chars)");
        }

        Object parsedData = null;
        String formattedText;
        switch (normalizedFormat) {
            case "markdown" -> formattedText = toMarkdown(rawText);
            case "json" -> {
                parsedData = toJsonData(rawSource, rawText);
                formattedText = serialize(parsedData);
            }
            default -> formattedText = toPlainText(rawText);
        }

        if (parsedData == null) {
            parsedData = tryParseJson(rawText);
        }

        Map<String, Object> extractedFields = new LinkedHashMap<>();
        if (rawFields != null) {
            for (Object item : rawFields) {
                if (!(item instanceof Map<?, ?> fieldMap)) continue;
                String name = text(fieldMap.get("name"));
                if (!StringUtils.hasText(name)) continue;
                String type = firstText(text(fieldMap.get("type")), "string").toLowerCase(Locale.ROOT);
                String source = text(fieldMap.get("source"));
                Object defaultValue = fieldMap.get("defaultValue");
                Object value = extractSingleField(formattedText, rawText, parsedData, name, source, type, defaultValue);
                extractedFields.put(name, value);
            }
        }

        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("text", formattedText);
        structured.put("format", normalizedFormat);
        structured.put("charCount", formattedText.length());
        if ("json".equals(normalizedFormat) && parsedData != null) {
            structured.put("data", parsedData);
        }
        if (!extractedFields.isEmpty()) {
            structured.put("fields", extractedFields);
            for (Map.Entry<String, Object> entry : extractedFields.entrySet()) {
                structured.putIfAbsent(entry.getKey(), entry.getValue());
            }
        }
        String answer = "json".equals(normalizedFormat) ? serialize(parsedData != null ? parsedData : structured) : formattedText;
        return new ExtractedDocument(answer, structured, formattedText.length(), extractedFields.size());
    }

    private String coerceSourceToText(Object rawSource, String normalizedFormat, String workflowId) {
        if (rawSource == null) {
            return "";
        }
        if (rawSource instanceof CharSequence cs) {
            String str = cs.toString().trim();
            if (RuntimeWorkflowFileResolver.isFileRef(str)) {
                return resolveWorkflowFileToText(workflowId, str, normalizedFormat);
            }
            return decodeDataUri(cs.toString(), null, normalizedFormat);
        }
        if (rawSource instanceof Collection<?> col) {
            List<String> parts = new ArrayList<>();
            for (Object item : col) {
                String piece = coerceSourceToText(item, normalizedFormat, workflowId);
                if (StringUtils.hasText(piece)) {
                    parts.add(piece);
                }
            }
            return String.join("\n\n---\n\n", parts);
        }
        if (rawSource instanceof Map<?, ?> map) {
            String fileRef = workflowFileReference(map);
            if (fileRef != null) {
                return resolveWorkflowFileToText(workflowId, fileRef, normalizedFormat);
            }
            String preferredFileName = firstText(text(map.get("fileName")), text(map.get("filename")), text(map.get("name")));
            Object dataUriVal = map.get("dataUri");
            if (dataUriVal instanceof CharSequence cs && StringUtils.hasText(cs.toString())) {
                return decodeDataUri(cs.toString(), preferredFileName, normalizedFormat);
            }
            boolean markedBinary = Boolean.TRUE.equals(map.get("isBinary"));
            Object base64Val = map.get("base64") != null ? map.get("base64") : map.get("data");
            String declaredMime = firstText(
                    text(map.get("mimeType")),
                    text(map.get("mime_type")),
                    text(map.get("contentType")),
                    text(map.get("content_type")));
            if (base64Val instanceof CharSequence cs && StringUtils.hasText(cs.toString())) {
                String raw = cs.toString().trim();
                Matcher uriMatcher = DATA_URI_PATTERN.matcher(raw);
                if (uriMatcher.matches()) {
                    return decodeDataUri(raw, preferredFileName, normalizedFormat);
                }
                if (markedBinary || (StringUtils.hasText(declaredMime) && !isTextMime(declaredMime))) {
                    String mime = StringUtils.hasText(declaredMime) ? stripMimeParams(declaredMime) : "application/octet-stream";
                    return parseBinaryDocument(preferredFileName, mime, raw, normalizedFormat);
                }
            }
            for (String key : List.of("content", "text", "body", "markdown")) {
                Object val = map.get(key);
                if (val instanceof CharSequence cs && !cs.toString().isEmpty()) {
                    return decodeDataUri(cs.toString(), preferredFileName, normalizedFormat);
                }
            }
            if (base64Val instanceof CharSequence cs && StringUtils.hasText(cs.toString())) {
                String raw = cs.toString().trim();
                String mime = StringUtils.hasText(declaredMime) ? stripMimeParams(declaredMime) : "text/plain";
                if (isTextMime(mime)) {
                    return decodeBase64Utf8(raw);
                }
                return parseBinaryDocument(preferredFileName, mime, raw, normalizedFormat);
            }
            return serialize(map);
        }
        return serialize(rawSource);
    }

    private String resolveWorkflowFileToText(String workflowId, String fileRef, String normalizedFormat) {
        RuntimeWorkflowFileResolver resolver = this.workflowFileResolver;
        if (resolver == null) {
            throw new IllegalArgumentException("DOCUMENT_EXTRACT 文件引用解析服务未配置，无法读取：" + fileRef);
        }
        if (!StringUtils.hasText(workflowId)) {
            throw new IllegalArgumentException("DOCUMENT_EXTRACT 缺少 workflowId 上下文，无法校验临时文件归属：" + fileRef);
        }
        RuntimeWorkflowFileResolver.ResolvedWorkflowFile resolved = resolver.resolve(workflowId, fileRef);
        if (resolved == null || !StringUtils.hasText(resolved.base64())) {
            throw new IllegalArgumentException("DOCUMENT_EXTRACT 未找到临时文件内容：" + fileRef);
        }
        String mime = stripMimeParams(resolved.contentType());
        if (StringUtils.hasText(mime) && !isTextMime(mime)) {
            return parseBinaryDocument(resolved.fileName(), mime, resolved.base64(), normalizedFormat);
        }
        return decodeBase64Utf8(resolved.base64());
    }

    private String decodeDataUri(String raw, String preferredFileName, String normalizedFormat) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        Matcher matcher = DATA_URI_PATTERN.matcher(trimmed);
        if (!matcher.matches()) {
            return raw;
        }
        String mime = stripMimeParams(matcher.group(1));
        String base64Payload = matcher.group(2);
        if (StringUtils.hasText(mime) && !isTextMime(mime)) {
            return parseBinaryDocument(preferredFileName, mime, base64Payload, normalizedFormat);
        }
        return decodeBase64Utf8(base64Payload);
    }

    private String parseBinaryDocument(String preferredFileName, String mimeType, String base64, String normalizedFormat) {
        BinaryDocumentParser parser = this.binaryDocumentParser;
        if (parser == null) {
            throw new IllegalArgumentException(
                    "DOCUMENT_EXTRACT 二进制文档解析服务未配置，无法解析 " + mimeType + "（仅支持纯文本/HTML/CSV/JSON 或开启知识库文档解析服务）");
        }
        String compact = base64 == null ? "" : base64.replaceAll("\\s+", "");
        if (compact.isEmpty()) {
            throw new IllegalArgumentException("DOCUMENT_EXTRACT 二进制文档内容为空");
        }
        long maxBase64Chars = ((long) MAX_BINARY_DECODED_BYTES / 3L + 2L) * 4L;
        if (compact.length() > maxBase64Chars) {
            throw new IllegalArgumentException("DOCUMENT_EXTRACT 二进制文档超出大小上限（最大 12MB）");
        }
        String fileName = resolveBinaryFileName(preferredFileName, mimeType);
        ParsedBinary parsed = parser.parse(fileName, mimeType, compact);
        if (parsed == null) {
            throw new IllegalArgumentException("DOCUMENT_EXTRACT 文档解析结果为空：" + fileName);
        }
        if ("markdown".equals(normalizedFormat) && StringUtils.hasText(parsed.markdown())) {
            return parsed.markdown();
        }
        if (StringUtils.hasText(parsed.text())) {
            return parsed.text();
        }
        if (StringUtils.hasText(parsed.markdown())) {
            return parsed.markdown();
        }
        throw new IllegalArgumentException("DOCUMENT_EXTRACT 文档解析未提取到可用文本：" + fileName);
    }

    private static String stripMimeParams(String mime) {
        if (!StringUtils.hasText(mime)) return "";
        int semi = mime.indexOf(';');
        return (semi >= 0 ? mime.substring(0, semi) : mime).trim().toLowerCase(Locale.ROOT);
    }

    private static String resolveBinaryFileName(String preferredFileName, String mimeType) {
        if (StringUtils.hasText(preferredFileName)) {
            String trimmed = preferredFileName.trim();
            int slash = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
            String base = slash >= 0 ? trimmed.substring(slash + 1) : trimmed;
            if (StringUtils.hasText(base) && base.contains(".")) {
                return base;
            }
        }
        String ext = switch (stripMimeParams(mimeType)) {
            case "application/pdf" -> "pdf";
            case "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx";
            case "application/msword" -> "doc";
            case "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx";
            case "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx";
            case "image/png" -> "png";
            case "image/jpeg", "image/jpg" -> "jpg";
            case "image/webp" -> "webp";
            case "image/bmp" -> "bmp";
            case "image/tiff" -> "tiff";
            default -> "bin";
        };
        return "document." + ext;
    }

    private static String decodeBase64Utf8(String base64) {
        String compact = base64.replaceAll("\\s+", "");
        if (compact.length() > (MAX_DOCUMENT_CHARS * 4L) / 3L + 16) {
            throw new IllegalArgumentException("DOCUMENT_EXTRACT base64 payload exceeds size limit");
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(compact);
            return new String(decoded, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("DOCUMENT_EXTRACT invalid base64 content");
        }
    }

    private static boolean isTextMime(String mime) {
        String lower = stripMimeParams(mime);
        if (lower.startsWith("application/vnd.openxmlformats-")) {
            return false;
        }
        return lower.startsWith("text/")
                || lower.equals("application/json")
                || lower.endsWith("+json")
                || lower.equals("application/xml")
                || lower.endsWith("+xml")
                || lower.equals("application/csv")
                || lower.equals("application/markdown")
                || lower.contains("html");
    }

    private String toPlainText(String raw) {
        if (!StringUtils.hasText(raw)) return "";
        if (HTML_TAG_DETECT.matcher(raw).find()) {
            String cleaned = SCRIPT_STYLE_BLOCK.matcher(raw).replaceAll("");
            cleaned = cleaned.replaceAll("(?i)<br\\s*/?>", "\n");
            cleaned = cleaned.replaceAll("(?i)</(p|div|li|tr|h[1-6]|section|article)>", "\n");
            cleaned = HTML_TAG_ANY.matcher(cleaned).replaceAll("");
            return normalizeWhitespace(decodeHtmlEntities(cleaned));
        }
        return normalizeWhitespace(raw);
    }

    private String toMarkdown(String raw) {
        if (!StringUtils.hasText(raw)) return "";
        if (HTML_TAG_DETECT.matcher(raw).find()) {
            String md = SCRIPT_STYLE_BLOCK.matcher(raw).replaceAll("");
            md = md.replaceAll("(?is)<h1[^>]*>(.*?)</h1>", "\n# $1\n");
            md = md.replaceAll("(?is)<h2[^>]*>(.*?)</h2>", "\n## $1\n");
            md = md.replaceAll("(?is)<h3[^>]*>(.*?)</h3>", "\n### $1\n");
            md = md.replaceAll("(?is)<(?:strong|b)[^>]*>(.*?)</(?:strong|b)>", "**$1**");
            md = md.replaceAll("(?is)<li[^>]*>(.*?)</li>", "\n- $1");
            md = md.replaceAll("(?i)<br\\s*/?>", "\n");
            md = md.replaceAll("(?i)</(p|div|tr|section|article)>", "\n\n");
            md = HTML_TAG_ANY.matcher(md).replaceAll("");
            return normalizeWhitespace(decodeHtmlEntities(md));
        }
        List<Map<String, String>> csvRows = tryParseCsv(raw);
        if (csvRows != null && !csvRows.isEmpty()) {
            List<String> headers = new ArrayList<>(csvRows.get(0).keySet());
            StringBuilder table = new StringBuilder();
            table.append("| ").append(String.join(" | ", headers)).append(" |\n");
            table.append("| ").append(headers.stream().map(h -> "---").reduce((a, b) -> a + " | " + b).orElse("---")).append(" |\n");
            for (Map<String, String> row : csvRows) {
                List<String> cells = new ArrayList<>();
                for (String header : headers) {
                    cells.add(row.getOrDefault(header, "").replace("|", "\\|"));
                }
                table.append("| ").append(String.join(" | ", cells)).append(" |\n");
            }
            return table.toString().trim();
        }
        return normalizeWhitespace(raw);
    }

    private String workflowFileReference(Map<?, ?> map) {
        String ref = firstText(text(map.get("fileRef")), text(map.get("fileId")));
        return StringUtils.hasText(ref) && (RuntimeWorkflowFileResolver.isFileRef(ref) || ref.startsWith("wff_"))
                ? ref : null;
    }

    private Object toJsonData(Object rawSource, String rawText) {
        if (rawSource instanceof Map<?, ?> map
                && workflowFileReference(map) == null
                && !map.containsKey("content")
                && !map.containsKey("base64")
                && !map.containsKey("dataUri")
                && !Boolean.TRUE.equals(map.get("isBinary"))) {
            return rawSource;
        }
        if (rawSource instanceof List<?> list && !list.isEmpty() && !(list.get(0) instanceof CharSequence)
                && list.stream().noneMatch(item -> item instanceof Map<?, ?> map && workflowFileReference(map) != null)) {
            return rawSource;
        }
        Object parsed = tryParseJson(rawText);
        if (parsed != null) {
            return parsed;
        }
        List<Map<String, String>> csvRows = tryParseCsv(rawText);
        if (csvRows != null) {
            return csvRows;
        }
        Map<String, Object> kv = parseKeyValueLines(toPlainText(rawText));
        if (!kv.isEmpty()) {
            return kv;
        }
        return Map.of("text", toPlainText(rawText));
    }

    private Object tryParseJson(String raw) {
        if (!StringUtils.hasText(raw)) return null;
        String trimmed = raw.trim();
        if (!(trimmed.startsWith("{") && trimmed.endsWith("}"))
                && !(trimmed.startsWith("[") && trimmed.endsWith("]"))) {
            return null;
        }
        try {
            return objectMapper.readValue(trimmed, Object.class);
        } catch (Exception ignored) {
            return null;
        }
    }

    private List<Map<String, String>> tryParseCsv(String raw) {
        if (!StringUtils.hasText(raw)) return null;
        String[] lines = raw.trim().replace("\r\n", "\n").split("\n");
        if (lines.length < 2 || !lines[0].contains(",")) {
            return null;
        }
        List<String> headers = splitCsvLine(lines[0]);
        if (headers.size() < 2) {
            return null;
        }
        List<Map<String, String>> rows = new ArrayList<>();
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].trim().isEmpty()) continue;
            List<String> cells = splitCsvLine(lines[i]);
            if (cells.size() != headers.size()) {
                return null;
            }
            Map<String, String> row = new LinkedHashMap<>();
            for (int c = 0; c < headers.size(); c++) {
                row.put(headers.get(c), cells.get(c));
            }
            rows.add(row);
        }
        return rows.isEmpty() ? null : rows;
    }

    private static List<String> splitCsvLine(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                if (inQuotes && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    current.append('"');
                    i++;
                } else {
                    inQuotes = !inQuotes;
                }
            } else if (ch == ',' && !inQuotes) {
                cells.add(current.toString().trim());
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        cells.add(current.toString().trim());
        return cells;
    }

    private static Map<String, Object> parseKeyValueLines(String text) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String line : text.split("\n")) {
            int sep = line.indexOf(':');
            if (sep < 0) sep = line.indexOf('：');
            if (sep <= 0 || sep > 64) continue;
            String key = line.substring(0, sep).trim();
            String val = line.substring(sep + 1).trim();
            if (!key.isEmpty() && !val.isEmpty() && !key.contains(" ")) {
                out.put(key, val);
            }
        }
        return out;
    }

    private Object extractSingleField(String formattedText,
                                      String rawText,
                                      Object parsedData,
                                      String name,
                                      String source,
                                      String type,
                                      Object defaultValue) {
        Object found = null;
        if (parsedData != null) {
            String path = StringUtils.hasText(source) && PATH_EXPR.matcher(source).matches() ? source : name;
            found = resolveJsonPath(parsedData, path);
        }
        if (found == null && StringUtils.hasText(source)) {
            String regex = unwrapRegex(source);
            if (regex.length() <= MAX_REGEX_LENGTH) {
                try {
                    Pattern pattern = Pattern.compile(regex, Pattern.MULTILINE);
                    Matcher matcher = pattern.matcher(formattedText);
                    if (matcher.find()) {
                        found = matcher.groupCount() >= 1 ? matcher.group(1) : matcher.group(0);
                    } else if (!formattedText.equals(rawText)) {
                        matcher = pattern.matcher(rawText);
                        if (matcher.find()) {
                            found = matcher.groupCount() >= 1 ? matcher.group(1) : matcher.group(0);
                        }
                    }
                } catch (Exception ignored) {
                    // Invalid regex falls back cleanly to defaultValue.
                }
            }
        }
        if (found == null && !StringUtils.hasText(source)) {
            Matcher kv = Pattern.compile("(?m)^\\s*" + Pattern.quote(name) + "\\s*[:：=]\\s*(.+)$").matcher(formattedText);
            if (kv.find()) {
                found = kv.group(1).trim();
            }
        }
        if (found == null) {
            found = defaultValue;
        }
        return coerceType(found, type);
    }

    private static Object resolveJsonPath(Object root, String path) {
        if (root == null || !StringUtils.hasText(path)) return null;
        String normalized = path.replaceAll("\\[(\\d+)]", ".$1");
        Object current = root;
        for (String segment : normalized.split("\\.")) {
            if (segment.isEmpty()) continue;
            if (current instanceof Map<?, ?> map) {
                current = map.get(segment);
            } else if (current instanceof List<?> list && segment.matches("\\d+")) {
                int idx = Integer.parseInt(segment);
                current = idx >= 0 && idx < list.size() ? list.get(idx) : null;
            } else {
                return null;
            }
            if (current == null) return null;
        }
        return current;
    }

    private static String unwrapRegex(String raw) {
        String trimmed = raw.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("/") && trimmed.endsWith("/")) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
    }

    private Object coerceType(Object value, String type) {
        if (value == null) return null;
        switch (type) {
            case "number", "integer" -> {
                if (value instanceof Number) return value;
                String s = String.valueOf(value).replace(",", "").trim();
                try {
                    if (s.contains(".")) {
                        return Double.valueOf(s);
                    }
                    return Long.valueOf(s);
                } catch (NumberFormatException ex) {
                    return value;
                }
            }
            case "boolean" -> {
                if (value instanceof Boolean) return value;
                String s = String.valueOf(value).trim().toLowerCase(Locale.ROOT);
                if ("true".equals(s) || "1".equals(s) || "yes".equals(s) || "是".equals(s)) return Boolean.TRUE;
                if ("false".equals(s) || "0".equals(s) || "no".equals(s) || "否".equals(s)) return Boolean.FALSE;
                return value;
            }
            case "array", "object" -> {
                if (value instanceof Collection<?> || value instanceof Map<?, ?>) return value;
                Object parsed = tryParseJson(String.valueOf(value));
                return parsed != null ? parsed : value;
            }
            default -> {
                return value instanceof CharSequence ? value.toString().trim() : serialize(value);
            }
        }
    }

    private static String decodeHtmlEntities(String input) {
        return input
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'");
    }

    private static String normalizeWhitespace(String input) {
        String unix = input.replace("\r\n", "\n").replace("\r", "\n");
        StringBuilder out = new StringBuilder();
        int blankLines = 0;
        for (String line : unix.split("\n", -1)) {
            String trimmed = line.stripTrailing();
            if (trimmed.trim().isEmpty()) {
                blankLines++;
                if (blankLines <= 1 && out.length() > 0) {
                    out.append('\n');
                }
            } else {
                blankLines = 0;
                if (out.length() > 0) out.append('\n');
                out.append(trimmed);
            }
        }
        return out.toString().trim();
    }

    private String serialize(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            return String.valueOf(value);
        }
    }

    private static String text(Object value) {
        if (value == null) return null;
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? null : s;
    }

    private static String firstText(String... values) {
        for (String v : values) {
            if (StringUtils.hasText(v)) return v.trim();
        }
        return "";
    }
}
