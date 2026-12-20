package com.enterprise.ai.control.market;

import com.enterprise.ai.control.agentskill.AgentSkillException;
import com.enterprise.ai.control.agentskill.AgentSkillPackageInspector;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Data only. No module loading, URL fetching, archive extraction or execution at installation. */
record PluginPackage(Summary summary, List<Contribution> contributions) {
    static final int MAX_BYTES = 1024 * 1024;
    static final Pattern PLUGIN_ID = Pattern.compile("[a-z][a-z0-9-]{0,39}\\.[a-z][a-z0-9-]{0,39}");
    private static final Pattern KEY = Pattern.compile("[a-z][a-z0-9-]{0,47}");
    static final Pattern VERSION = Pattern.compile("(0|[1-9][0-9]{0,7})(\\.(0|[1-9][0-9]{0,7})){2}");
    private static final Pattern PATH = Pattern.compile("[a-zA-Z0-9_-][a-zA-Z0-9_.-]*(/[a-zA-Z0-9_-][a-zA-Z0-9_.-]*)*");
    private static final Set<String> FORBIDDEN = Set.of("__proto__", "constructor", "prototype",
            "authorization", "cookie", "password", "secret", "apikey", "api_key", "access_token", "accesstoken",
            "clientsecret", "credentialref", "scriptapproved", "sandboxapproved", "__trustedidentity",
            "skillsnapshot", "__skillsnapshot", "notifywebhooksecret");
    static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(40).maxNumberLength(128).build())
            .build()).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    record Extension(String id, String title, String kind, boolean scripts, JsonNode binding) {}
    record Summary(String id, String name, String description, String version, String sha256, List<Extension> extensions) {}
    record Contribution(Extension extension, JsonNode content) {}

    static PluginPackage parse(byte[] bytes) {
        check(bytes.length > 0 && bytes.length <= MAX_BYTES, "插件包须为非空 JSON，最大 1 MiB");
        JsonNode root;
        try {
            root = JSON.readTree(StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString());
        } catch (IOException e) {
            throw invalid("请上传 UTF-8 JSON 插件包，检查是否存在重复字段或格式错误");
        }
        fields(root, "format", "apiVersion", "id", "name", "description", "version", "contributes");
        check("reachai-plugin".equals(root.path("format").textValue()) && root.path("apiVersion").isInt()
                && root.path("apiVersion").intValue() == 1, "仅支持 reachai-plugin v1");
        String id = text(root, "id", 81);
        check(PLUGIN_ID.matcher(id).matches(), "插件标识应为 publisher.name，使用小写字母、数字与连字符");
        String version = text(root, "version", 26);
        check(VERSION.matcher(version).matches(), "版本应为三段数字，例如 1.0.0");
        JsonNode items = root.path("contributes");
        check(items.isArray() && !items.isEmpty() && items.size() <= 32, "一个插件须包含 1 至 32 个扩展项");
        Set<String> seen = new HashSet<>();
        List<Contribution> contributions = new ArrayList<>();
        for (JsonNode item : items) {
            fields(item, "id", "title", "kind", "content");
            String key = text(item, "id", 48);
            check(KEY.matcher(key).matches() && seen.add(key), "扩展项标识无效或重复");
            String kind = text(item, "kind", 16);
            JsonNode content = item.path("content");
            check(content.isObject(), "扩展项缺少 content 对象");
            inspectKeys(content);
            boolean scripts = false;
            switch (kind) {
                case "skill" -> {
                    check(content.size() <= 64 && content.path("SKILL.md").isTextual()
                            && !content.path("SKILL.md").asText().isBlank(), "Skill 必须包含 SKILL.md");
                    Set<String> paths = new HashSet<>();
                    for (var entry : content.properties()) {
                        String path = entry.getKey();
                        check(path.length() <= 180 && PATH.matcher(path).matches()
                                && paths.add(path.toLowerCase(Locale.ROOT)) && entry.getValue().isTextual(),
                                "Skill 文件路径无效、重复或内容不是文本");
                        scripts |= path.startsWith("scripts/") || !path.toLowerCase(Locale.ROOT).endsWith(".md");
                    }
                }
                case "openapi" -> check((content.path("openapi").asText().startsWith("3.")
                        || "2.0".equals(content.path("swagger").asText())) && content.path("paths").isObject()
                        && !content.path("paths").isEmpty(), "请提供带有 paths 的 OpenAPI 3 或 Swagger 2 文档");
                case "workflow" -> {
                    JsonNode graph = content.path("graphSpec");
                    check("reachai-workflow".equals(content.path("format").asText())
                            && content.path("version").asInt() == 1 && graph.path("schemaVersion").asInt() == 2
                            && graph.path("nodes").isArray() && !graph.path("nodes").isEmpty()
                            && content.path("workflow").isObject(), "请提供 ReachAI v1 工作流和 GraphSpec v2");
                    for (JsonNode node : graph.path("nodes")) {
                        String type = text(node, "type", 64);
                        check(!Set.of("CODE", "HTTP_REQUEST", "MCP_CALL", "SKILL", "PAGE_ACTION").contains(
                                type.trim().toUpperCase(Locale.ROOT)), "工作流模板不支持代码、外部请求、Skill 或页面动作，请分别声明扩展项");
                    }
                }
                case "mcp" -> {
                    fields(content, "toolName", "arguments");
                    check(text(content, "toolName", 100).matches("[a-zA-Z0-9_.-]+"), "MCP 工具名无效");
                    JsonNode args = content.path("arguments");
                    check(args.isArray() && args.size() <= 32, "MCP arguments 应为参数名数组");
                    Set<String> names = new HashSet<>();
                    for (JsonNode arg : args) {
                        check(arg.isTextual() && arg.asText().matches("[a-zA-Z][a-zA-Z0-9_]{0,47}")
                                && !forbidden(arg.asText()) && names.add(arg.asText()), "MCP 参数无效或重复");
                    }
                }
                case "tool" -> {
                    fields(content, "runtime", "code", "example", "output");
                    check("javascript".equals(content.path("runtime").textValue()), "计算工具仅支持 javascript");
                    String code = content.path("code").textValue();
                    check(code != null && !code.isBlank() && code.length() <= 12000
                            && code.indexOf('\0') == -1, "工具代码不能为空或超过 12000 字符");
                    check(Set.of("number", "boolean", "string").contains(text(content, "output", 12)),
                            "请声明 result 的类型");
                    validateInputs(content.path("example"), content.path("example"));
                    scripts = true;
                }
                case "agentTool" -> {
                    fields(content, "tool", "name", "description");
                    check(text(content, "name", 64).matches("plugin_[a-z][a-z0-9_]{0,55}"),
                            "Agent 工具名须以 plugin_ 开头，使用小写字母、数字和下划线");
                    text(content, "description", 360);
                    scripts = true;
                }
                case "page" -> {
                    fields(content, "tool", "description", "fields", "resultLabel");
                    text(content, "description", 360);
                    text(content, "resultLabel", 64);
                    check(content.path("fields").isObject(), "页面需提供参数标签");
                    scripts = true;
                }
                case "messageEvent" -> {
                    fields(content, "on", "containsAny", "tag");
                    check(Set.of("message.received", "message.completed").contains(text(content, "on", 32)),
                            "消息事件仅支持收到提问或完成回答");
                    check(text(content, "tag", 32).matches("[\\p{L}0-9_-]+"), "标签须使用文字、数字、短横线或下划线");
                    var words = content.path("containsAny");
                    check(words.isArray() && !words.isEmpty() && words.size() <= 12, "请配置 1 到 12 个关键词");
                    for (JsonNode word : words) {
                        check(word.isTextual() && !word.asText().isBlank() && word.asText().length() <= 64
                                && word.asText().chars().noneMatch(Character::isISOControl), "关键词无效");
                    }
                }
                default -> throw invalid("不支持此扩展类型，请核对插件开发手册");
            }
            JsonNode binding = kind.equals("agentTool") || kind.equals("messageEvent") ? content : null;
            contributions.add(new Contribution(new Extension(key, text(item, "title", 96), kind, scripts, binding), content));
        }
        var toolNames = new HashSet<String>();
        for (var item : contributions) {
            String kind = item.extension().kind();
            if (!kind.equals("agentTool") && !kind.equals("page")) continue;
            String tool = text(item.content(), "tool", 48);
            JsonNode spec = contributions.stream().filter(c -> c.extension().kind().equals("tool")
                    && c.extension().id().equals(tool)).findFirst()
                    .orElseThrow(() -> invalid("扩展项须引用同一插件中的计算工具")).content();
            if (kind.equals("agentTool")) {
                check(toolNames.add(item.content().get("name").asText()), "Agent 工具名重复");
            } else {
                JsonNode labels = item.content().get("fields");
                check(labels.size() == spec.get("example").size(), "页面参数须与计算工具一致");
                for (var arg : spec.get("example").properties()) text(labels, arg.getKey(), 48);
            }
        }
        return new PluginPackage(new Summary(id, text(root, "name", 96), text(root, "description", 400),
                version, digest(bytes), contributions.stream().map(Contribution::extension).toList()), contributions);
    }

    Contribution find(String key) {
        return contributions.stream().filter(c -> c.extension().id().equals(key)).findFirst().orElse(null);
    }

    void inspectSkills(AgentSkillPackageInspector inspector) throws IOException {
        for (var item : contributions) {
            if (!item.extension().kind().equals("skill")) continue;
            var bytes = new ByteArrayOutputStream();
            try (var zip = new ZipOutputStream(bytes)) {
                for (var file : item.content().properties()) {
                    zip.putNextEntry(new ZipEntry(file.getKey()));
                    zip.write(file.getValue().textValue().getBytes(StandardCharsets.UTF_8));
                    zip.closeEntry();
                }
            }
            try {
                inspector.inspect(bytes.toByteArray());
            } catch (AgentSkillException e) {
                throw invalid("扩展项 " + item.extension().id() + " 未通过 Skill 包校验，请检查 SKILL.md、文件和脚本声明");
            }
        }
    }

    private static boolean forbidden(String key) {
        return FORBIDDEN.contains(key.toLowerCase(Locale.ROOT));
    }

    private static void inspectKeys(JsonNode node) {
        if (node.isObject()) {
            node.fieldNames().forEachRemaining(key -> check(!forbidden(key), "请移除保留字段、凭据或授权绑定"));
        }
        if (node.isContainerNode()) node.forEach(PluginPackage::inspectKeys);
    }

    static void validateInputs(JsonNode inputs, JsonNode example) {
        check(inputs != null && inputs.isObject() && inputs.size() <= 24 && inputs.size() == example.size()
                && inputs.toString().getBytes(StandardCharsets.UTF_8).length <= 8192, "工具输入应为与示例一致的 JSON 对象，最多 24 项、8 KiB");
        for (var field : inputs.properties()) {
            String key = field.getKey();
            JsonNode value = field.getValue();
            check(key.matches("[a-zA-Z][a-zA-Z0-9_]{0,47}") && !forbidden(key)
                    && example.path(key).getNodeType() == value.getNodeType()
                    && (value.isBoolean() || value.isTextual() || value.isNumber() && Double.isFinite(value.doubleValue())),
                    "输入参数名和类型须与示例一致，仅支持字符串、布尔值和有限数字");
        }
    }

    static void fields(JsonNode node, String... allowed) {
        check(node.isObject(), "插件与扩展项须为 JSON 对象");
        Set<String> keys = Set.of(allowed);
        node.fieldNames().forEachRemaining(key -> check(keys.contains(key), "插件包含不支持的字段"));
    }

    static String text(JsonNode node, String field, int length) {
        String value = node.path(field).textValue();
        check(value != null && !value.isBlank() && value.length() <= length && value.equals(value.strip())
                && value.chars().noneMatch(Character::isISOControl), "请检查 " + field + " 字段");
        return value;
    }

    static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static void check(boolean condition, String message) {
        if (!condition) throw invalid(message);
    }

    static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
