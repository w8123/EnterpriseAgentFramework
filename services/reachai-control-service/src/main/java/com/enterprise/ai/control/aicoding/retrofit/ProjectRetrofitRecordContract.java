package com.enterprise.ai.control.aicoding.retrofit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Validation, secret sanitization, tool provenance normalization, and wire contract for
 * {@code reachai.retrofit-record.v1}.
 */
public final class ProjectRetrofitRecordContract {

    public static final String DETAIL_SCHEMA = "reachai.retrofit-record.v1";
    public static final String STAGE_PLANNED = "PLANNED";
    public static final String STAGE_IMPLEMENTED = "IMPLEMENTED";
    public static final Set<String> STAGES = Set.of(STAGE_PLANNED, STAGE_IMPLEMENTED);

    public static final String MODE_SDK = "SDK_DECLARATION";
    public static final String MODE_OPENAPI = "OPENAPI_IMPORT";
    public static final String MODE_HYBRID = "HYBRID";
    public static final Set<String> MODES = Set.of(MODE_SDK, MODE_OPENAPI, MODE_HYBRID);

    public static final String KIND_BUSINESS_METHOD = "BUSINESS_METHOD";
    public static final String KIND_HTTP_API = "HTTP_API";
    public static final Set<String> CAPABILITY_KINDS = Set.of(KIND_BUSINESS_METHOD, KIND_HTTP_API);

    public static final Set<String> SIDE_EFFECTS = Set.of("READ", "WRITE", "IRREVERSIBLE");
    public static final Set<String> TEST_STATUSES = Set.of("PASS", "FAIL", "NOT_RUN");
    public static final Set<String> RELATED_ASSET_KINDS = Set.of(
            "PAGE_ACTION", "WORKFLOW", "AGENT", "IDENTITY_BRIDGE", "EMBED_PAGE", "OTHER");

    public static final int MAX_CAPABILITIES = 50;
    public static final int MAX_EXCLUDED_ITEMS = 30;
    public static final int MAX_RELATED_ASSETS = 30;
    public static final int MAX_CHANGED_FILES = 200;
    public static final int MAX_TESTS = 30;

    private static final Pattern CAPABILITY_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}");
    private static final Pattern CLIENT_RECORD_KEY = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");

    private static final List<Pattern> SECRET_PATTERNS = List.of(
            Pattern.compile("\\b(?:rpi|rai)_[0-9a-fA-F]{24,}\\b"),
            Pattern.compile("\\bsk-[A-Za-z0-9_-]{20,}\\b"),
            Pattern.compile("(?i)authorization\\s*[:=]\\s*bearer\\s+\\S+"),
            Pattern.compile("(?i)\\bbearer\\s+[A-Za-z0-9._~+/=-]{24,}\\b"),
            Pattern.compile("(?i)x-reachai-[a-z0-9-]*key\\s*[:=]\\s*\\S+"),
            Pattern.compile("https?://[^/\\s:@]+:[^/\\s@]+@"),
            Pattern.compile("-----BEGIN [A-Z ]*PRIVATE KEY-----"));

    private ProjectRetrofitRecordContract() {
    }

    public static void assertNoEmbeddedSecrets(String fieldLabel, String value) {
        if (!StringUtils.hasText(value)) {
            return;
        }
        for (Pattern pattern : SECRET_PATTERNS) {
            if (pattern.matcher(value).find()) {
                throw new IllegalArgumentException(fieldLabel + " 中疑似包含访问令牌、密钥或带凭据的地址，请脱敏后再提交改造记录");
            }
        }
    }

    public static String requireCleanText(String fieldLabel, String value, int maxLen) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("请填写 " + fieldLabel);
        }
        assertNoEmbeddedSecrets(fieldLabel, trimmed);
        if (trimmed.length() > maxLen) {
            throw new IllegalArgumentException(fieldLabel + " 长度不能超过 " + maxLen + " 个字符");
        }
        return trimmed;
    }

    public static String optionalCleanText(String fieldLabel, String value, int maxLen) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String trimmed = value.trim();
        assertNoEmbeddedSecrets(fieldLabel, trimmed);
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen);
    }

    public static String normalizeStage(String raw) {
        if (!StringUtils.hasText(raw)) {
            return STAGE_IMPLEMENTED;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        if (!STAGES.contains(normalized)) {
            throw new IllegalArgumentException("stage 只能是 PLANNED 或 IMPLEMENTED");
        }
        return normalized;
    }

    public static String normalizeMode(String raw) {
        if (!StringUtils.hasText(raw)) {
            return MODE_SDK;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        if (!MODES.contains(normalized)) {
            throw new IllegalArgumentException("mode 只能是 SDK_DECLARATION、OPENAPI_IMPORT 或 HYBRID");
        }
        return normalized;
    }

    public static String normalizeClientRecordKey(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String trimmed = raw.trim();
        if (!CLIENT_RECORD_KEY.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("clientRecordKey 只能使用字母、数字和 . _ : -，长度不超过 128");
        }
        return trimmed;
    }

    public static String clientKeyHash(long projectId, String username, String clientRecordKey) {
        if (!StringUtils.hasText(clientRecordKey)) {
            return null;
        }
        String input = projectId + "\n" + username.toLowerCase(Locale.ROOT) + "\n" + clientRecordKey;
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /**
     * Resolves canonical AI tool identifier from authenticated connection metadata and optional hint.
     * Platform connection identity always takes precedence over client-supplied display hints.
     */
    public static String resolveToolKind(String connectionToolKind, String connectionLabel, String clientToolHint) {
        if (StringUtils.hasText(connectionToolKind) && !"OTHER".equalsIgnoreCase(connectionToolKind.trim())) {
            String detected = detectKnownTool(connectionToolKind);
            if (detected != null) {
                return detected;
            }
        }
        String fromLabel = detectKnownTool(connectionLabel);
        if (fromLabel != null) {
            return fromLabel;
        }
        String fromHint = detectKnownTool(clientToolHint);
        if (fromHint != null) {
            return fromHint;
        }
        if (StringUtils.hasText(clientToolHint)) {
            String cleaned = clientToolHint.trim().toUpperCase(Locale.ROOT)
                    .replaceAll("[^A-Z0-9_ -]", "")
                    .replaceAll("[\\s-]+", "_");
            if (!cleaned.isEmpty() && !"OTHER".equals(cleaned)) {
                return cleaned.length() <= 32 ? cleaned : cleaned.substring(0, 32);
            }
        }
        return "MCP_CLIENT";
    }

    private static String detectKnownTool(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String probe = raw.trim().toLowerCase(Locale.ROOT);
        if (probe.contains("workbuddy") || probe.contains("work_buddy") || probe.contains("work-buddy")) return "WORKBUDDY";
        if (probe.contains("codex")) return "CODEX";
        if (probe.contains("claude")) return "CLAUDE_CODE";
        if (probe.contains("cursor")) return "CURSOR";
        if (probe.contains("trae")) return "TRAE";
        if (probe.contains("gemini")) return "GEMINI_CLI";
        if (probe.contains("openclaw")) return "OPENCLAW";
        if (probe.contains("hermes")) return "HERMES_AGENT";
        if (probe.contains("doubao") || probe.contains("豆包")) return "DOUBAO";
        if (probe.contains("antigravity")) return "ANTIGRAVITY";
        return null;
    }

    public static int sideEffectRank(String sideEffect) {
        if (!StringUtils.hasText(sideEffect)) {
            return 0;
        }
        return switch (sideEffect.trim().toUpperCase(Locale.ROOT)) {
            case "READ", "READ_ONLY" -> 1;
            case "WRITE" -> 2;
            case "IRREVERSIBLE" -> 3;
            default -> 0;
        };
    }

    public static String normalizeSideEffectValue(String sideEffect) {
        if (!StringUtils.hasText(sideEffect)) {
            return null;
        }
        String upper = sideEffect.trim().toUpperCase(Locale.ROOT);
        if ("READ_ONLY".equals(upper)) {
            return "READ";
        }
        return SIDE_EFFECTS.contains(upper) ? upper : null;
    }

    public static ObjectNode normalizeDetail(
            ObjectMapper json,
            String stage,
            String mode,
            List<Map<String, Object>> capabilities,
            List<Map<String, Object>> excludedItems,
            List<Map<String, Object>> relatedAssets,
            List<String> changedFiles,
            String gitBranch,
            String gitCommit,
            List<Map<String, Object>> tests,
            JsonNode previousLastSdkSync) {
        ObjectNode root = json.createObjectNode();
        root.put("schema", DETAIL_SCHEMA);

        String defaultCapKind = MODE_OPENAPI.equals(mode) ? KIND_HTTP_API : KIND_BUSINESS_METHOD;
        ArrayNode capNodes = root.putArray("capabilities");
        if (capabilities != null) {
            if (capabilities.size() > MAX_CAPABILITIES) {
                throw new IllegalArgumentException("单条改造记录最多登记 " + MAX_CAPABILITIES + " 项业务能力，请按模块分批记录");
            }
            Set<String> seen = new LinkedHashSet<>();
            for (Map<String, Object> item : capabilities) {
                if (item == null) continue;
                String name = requireCleanText("capabilities[].name", stringVal(item.get("name")), 128);
                if (!CAPABILITY_NAME.matcher(name).matches()) {
                    throw new IllegalArgumentException("能力标识不合法：" + name);
                }
                String kindRaw = stringVal(item.get("kind"));
                String kind = StringUtils.hasText(kindRaw) ? kindRaw.trim().toUpperCase(Locale.ROOT) : defaultCapKind;
                if (!CAPABILITY_KINDS.contains(kind)) {
                    throw new IllegalArgumentException("能力 " + name + " 的 kind 只能是 BUSINESS_METHOD 或 HTTP_API");
                }
                String dedupKey = kind + ":" + name;
                if (!seen.add(dedupKey)) {
                    throw new IllegalArgumentException("能力重复登记：" + name);
                }
                String title = requireCleanText("能力 " + name + " 的中文名称 title", stringVal(item.get("title")), 200);
                String sideEffect = normalizeSideEffectValue(stringVal(item.get("sideEffect")));
                if (sideEffect == null) {
                    throw new IllegalArgumentException("能力 " + name + " 的 sideEffect 必须是 READ、WRITE 或 IRREVERSIBLE");
                }
                ObjectNode node = capNodes.addObject();
                node.put("name", name);
                node.put("kind", kind);
                node.put("title", title);
                putOptional(node, "description", optionalCleanText("capabilities[].description", stringVal(item.get("description")), 1000));
                node.put("sideEffect", sideEffect);
                if (item.get("businessIdentityRequired") instanceof Boolean bizId) {
                    node.put("businessIdentityRequired", bizId);
                }
                putOptional(node, "sourceFile", optionalCleanText("capabilities[].sourceFile", stringVal(item.get("sourceFile")), 500));
                putOptional(node, "symbol", optionalCleanText("capabilities[].symbol", stringVal(item.get("symbol")), 300));
                String httpMethod = optionalCleanText("capabilities[].httpMethod", stringVal(item.get("httpMethod")), 16);
                putOptional(node, "httpMethod", httpMethod == null ? null : httpMethod.toUpperCase(Locale.ROOT));
                putOptional(node, "path", optionalCleanText("capabilities[].path", stringVal(item.get("path")), 500));
                putOptional(node, "designNote", optionalCleanText("capabilities[].designNote", stringVal(item.get("designNote")), 1000));
                putOptional(node, "risk", optionalCleanText("capabilities[].risk", stringVal(item.get("risk")), 1000));
            }
        }

        if (STAGE_IMPLEMENTED.equals(stage) && capNodes.isEmpty()
                && (relatedAssets == null || relatedAssets.isEmpty())) {
            throw new IllegalArgumentException("已实施的改造记录（stage=IMPLEMENTED）至少需要登记一项业务能力或关联改造项；若仅保存评估方案请使用 stage=PLANNED");
        }

        ArrayNode excludedNodes = root.putArray("excludedItems");
        if (excludedItems != null) {
            if (excludedItems.size() > MAX_EXCLUDED_ITEMS) {
                throw new IllegalArgumentException("excludedItems 最多 " + MAX_EXCLUDED_ITEMS + " 项");
            }
            for (Map<String, Object> item : excludedItems) {
                if (item == null) continue;
                String target = requireCleanText("excludedItems[].target", stringVal(item.get("target")), 300);
                String reason = requireCleanText("excludedItems[].reason", stringVal(item.get("reason")), 1000);
                ObjectNode node = excludedNodes.addObject();
                node.put("target", target);
                putOptional(node, "title", optionalCleanText("excludedItems[].title", stringVal(item.get("title")), 200));
                node.put("reason", reason);
                putOptional(node, "risk", optionalCleanText("excludedItems[].risk", stringVal(item.get("risk")), 500));
            }
        }

        ArrayNode assetNodes = root.putArray("relatedAssets");
        if (relatedAssets != null) {
            if (relatedAssets.size() > MAX_RELATED_ASSETS) {
                throw new IllegalArgumentException("relatedAssets 最多 " + MAX_RELATED_ASSETS + " 项");
            }
            for (Map<String, Object> item : relatedAssets) {
                if (item == null) continue;
                String kindRaw = stringVal(item.get("kind"));
                String kind = StringUtils.hasText(kindRaw) ? kindRaw.trim().toUpperCase(Locale.ROOT) : "OTHER";
                if (!RELATED_ASSET_KINDS.contains(kind)) {
                    throw new IllegalArgumentException("relatedAssets[].kind 不合法：" + kind);
                }
                String key = requireCleanText("relatedAssets[].key", stringVal(item.get("key")), 200);
                ObjectNode node = assetNodes.addObject();
                node.put("kind", kind);
                node.put("key", key);
                putOptional(node, "title", optionalCleanText("relatedAssets[].title", stringVal(item.get("title")), 200));
                putOptional(node, "note", optionalCleanText("relatedAssets[].note", stringVal(item.get("note")), 1000));
            }
        }

        ArrayNode fileNodes = root.putArray("changedFiles");
        if (changedFiles != null) {
            if (changedFiles.size() > MAX_CHANGED_FILES) {
                throw new IllegalArgumentException("changedFiles 最多 " + MAX_CHANGED_FILES + " 项");
            }
            Set<String> uniqueFiles = new LinkedHashSet<>();
            for (String file : changedFiles) {
                String cleaned = optionalCleanText("changedFiles[]", file, 500);
                if (cleaned != null && uniqueFiles.add(cleaned)) {
                    fileNodes.add(cleaned);
                }
            }
        }

        putOptional(root, "gitBranch", optionalCleanText("gitBranch", gitBranch, 128));
        putOptional(root, "gitCommit", optionalCleanText("gitCommit", gitCommit, 64));

        ArrayNode testNodes = root.putArray("tests");
        if (tests != null) {
            if (tests.size() > MAX_TESTS) {
                throw new IllegalArgumentException("tests 最多 " + MAX_TESTS + " 项");
            }
            for (Map<String, Object> test : tests) {
                if (test == null) continue;
                String name = requireCleanText("tests[].name", stringVal(test.get("name")), 200);
                String statusRaw = stringVal(test.get("status"));
                String status = StringUtils.hasText(statusRaw) ? statusRaw.trim().toUpperCase(Locale.ROOT) : "NOT_RUN";
                if (!TEST_STATUSES.contains(status)) {
                    throw new IllegalArgumentException("测试 " + name + " 的 status 只能是 PASS、FAIL 或 NOT_RUN");
                }
                ObjectNode node = testNodes.addObject();
                node.put("name", name);
                node.put("status", status);
                putOptional(node, "command", optionalCleanText("tests[].command", stringVal(test.get("command")), 500));
                putOptional(node, "summary", optionalCleanText("tests[].summary", stringVal(test.get("summary")), 1000));
            }
        }

        if (previousLastSdkSync != null && previousLastSdkSync.isObject()) {
            root.set("lastSdkSync", previousLastSdkSync.deepCopy());
        }
        return root;
    }

    private static void putOptional(ObjectNode node, String field, String value) {
        if (value != null) {
            node.put(field, value);
        }
    }

    static String stringVal(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    public static List<String> jsonStringList(JsonNode array) {
        List<String> items = new ArrayList<>();
        if (array != null && array.isArray()) {
            for (JsonNode item : array) {
                if (item != null && item.isTextual() && StringUtils.hasText(item.asText())) {
                    items.add(item.asText());
                }
            }
        }
        return items;
    }
}
