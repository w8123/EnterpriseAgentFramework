package com.enterprise.ai.bizindex.template;

import com.enterprise.ai.bizindex.domain.dto.BizUpsertRequest;
import com.enterprise.ai.bizindex.domain.entity.BusinessIndex;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Shared canonical contract for declaration, ingestion, rebuilding and typed predicates. */
public final class BizSchema {
    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .build();
    private static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,63}");
    private static final Pattern SLOT = Pattern.compile("\\{([A-Za-z][A-Za-z0-9_]{0,63})(?:\\|[^{}]*)?}");
    private static final Set<String> KEYS = Set.of("name", "label", "type", "required", "semantic",
            "keyword", "filterable", "weight");
    private static final Set<String> TYPES = Set.of("string", "number", "boolean", "date");
    private static final TemplateEngine ENGINE = new TemplateEngine();

    public record Field(String name, String label, String type, boolean required, boolean semantic,
                        boolean keyword, boolean filterable, BigDecimal weight) {

        public Object normalize(Object value) {
            switch (type) {
                case "string" -> {
                    if (value instanceof String s && s.length() <= 8192 && s.indexOf('\0') < 0) return s.strip();
                }
                case "number" -> {
                    if (value instanceof Number n) {
                        var number = new BigDecimal(n.toString()).stripTrailingZeros();
                        if (number.scale() <= 12 && (long) number.precision() - number.scale() <= 26) {
                            return number.setScale(Math.max(0, number.scale()));
                        }
                    }
                }
                case "boolean" -> {
                    if (value instanceof Boolean) return value;
                }
                case "date" -> {
                    if (value instanceof String s && s.matches("\\d{4}-\\d{2}-\\d{2}")) {
                        try {
                            return LocalDate.parse(s).toString();
                        } catch (DateTimeParseException ignored) {
                            // Use the field-only validation error below.
                        }
                    }
                }
                default -> throw new IllegalStateException("无效字段类型");
            }
            throw new IllegalArgumentException(name + " 的值不符合 " + type + " 类型或长度限制");
        }
    }

    public record Generation(String fieldSchema, String textTemplate, String embeddingModelInstanceId, Integer dimension) {
        public static Generation active(BusinessIndex index) {
            return new Generation(index.getFieldSchema(), index.getTextTemplate(),
                    index.getEmbeddingModelInstanceId(), index.getDimension());
        }

        public static Generation building(BusinessIndex index) {
            return decode(index.getBuildingConfig(), Generation.class);
        }

        public void apply(BusinessIndex index) {
            index.setFieldSchema(fieldSchema);
            index.setTextTemplate(textTemplate);
            index.setEmbeddingModelInstanceId(embeddingModelInstanceId);
            index.setDimension(dimension);
        }

        public BizSchema schema() { return parse(fieldSchema, textTemplate); }
    }

    private final Map<String, Field> fields;
    private final String template;

    private BizSchema(Map<String, Field> fields, String template) {
        this.fields = fields;
        this.template = template;
    }

    public static BizSchema parse(String json, String requested) {
        if (json == null || json.length() > 32768) throw new IllegalArgumentException("字段定义缺失或过长");
        JsonNode root = decode(json, JsonNode.class);
        JsonNode array = root.path("fields");
        if (root.size() != 1 || !array.isArray() || array.isEmpty() || array.size() > 64) {
            throw new IllegalArgumentException("fieldSchema 必须包含 1 至 64 个 fields");
        }
        var names = new HashSet<String>();
        var definitions = new LinkedHashMap<String, Field>();
        for (JsonNode node : array) {
            if (!node.isObject()) throw new IllegalArgumentException("无效字段定义");
            node.fieldNames().forEachRemaining(k -> {
                if (!KEYS.contains(k)) throw new IllegalArgumentException("存在未声明的字段属性");
            });
            String name = node.path("name").textValue();
            String type = node.path("type").textValue();
            if (name == null || !NAME.matcher(name).matches() || !names.add(name.toLowerCase(Locale.ROOT))
                    || type == null || !TYPES.contains(type)) {
                throw new IllegalArgumentException("字段名重复、格式或类型错误");
            }
            String label = node.has("label") ? node.get("label").textValue() : name;
            if (label == null || label.isBlank() || label.length() > 128 || label.matches("(?s).*[{}].*")) {
                throw new IllegalArgumentException("字段标签无效");
            }
            BigDecimal weight = node.has("weight") ? node.get("weight").isNumber()
                    ? node.get("weight").decimalValue().stripTrailingZeros() : null : BigDecimal.ONE;
            if (weight == null || weight.compareTo(new BigDecimal("0.01")) < 0
                    || weight.compareTo(BigDecimal.valueOf(100)) > 0 || weight.scale() > 4) {
                throw new IllegalArgumentException("权重应在 0.01 至 100 之间，最多四位小数");
            }
            boolean semantic = flag(node, "semantic");
            if (semantic && !"string".equals(type)) throw new IllegalArgumentException("仅 string 字段可参与语义检索");
            definitions.put(name, new Field(name, label.strip(), type, flag(node, "required"), semantic,
                    flag(node, "keyword"), flag(node, "filterable"), weight));
        }
        String auto = definitions.values().stream().filter(Field::semantic)
                .map(f -> f.label() + "：{" + f.name() + "}").collect(Collectors.joining("\n"));
        if (auto.isBlank()) throw new IllegalArgumentException("至少启用一个语义字段");
        String template = requested == null || requested.isBlank() ? auto : requested.strip();
        if (template.length() > 8192) throw new IllegalArgumentException("模板过长");
        var matcher = SLOT.matcher(template);
        int end = 0;
        while (matcher.find()) {
            Field field = definitions.get(matcher.group(1));
            if (hasBrace(template.substring(end, matcher.start())) || field == null || !field.semantic()) {
                throw new IllegalArgumentException("模板只能引用已声明的语义字段");
            }
            end = matcher.end();
        }
        if (end == 0 || hasBrace(template.substring(end))) throw new IllegalArgumentException("模板占位符格式错误");
        var schema = new BizSchema(definitions, template);
        if (schema.canonical().length() > 32768) throw new IllegalArgumentException("规范化字段定义过长");
        return schema;
    }

    private static boolean hasBrace(String value) { return value.contains("{") || value.contains("}"); }

    private static boolean flag(JsonNode node, String key) {
        if (!node.has(key)) return false;
        if (!node.get(key).isBoolean()) throw new IllegalArgumentException(key + " 应为布尔值");
        return node.get(key).booleanValue();
    }

    public String canonical() { return json(Map.of("fields", fields.values())); }
    public String template() { return template; }
    public Field field(String key) { return fields.get(key); }

    public Map<String, Object> normalize(Map<String, Object> input) {
        if (input == null || input.isEmpty() || !fields.keySet().containsAll(input.keySet())) {
            throw new IllegalArgumentException("业务字段为空或含未声明字段");
        }
        var out = new TreeMap<String, Object>();
        for (Field definition : fields.values()) {
            Object raw = input.get(definition.name());
            if (raw == null || raw instanceof String s && s.isBlank()) {
                if (definition.required()) throw new IllegalArgumentException(definition.name() + " 为必填项");
                continue;
            }
            out.put(definition.name(), definition.normalize(raw));
        }
        if (json(out).getBytes(StandardCharsets.UTF_8).length > 65535) throw new IllegalArgumentException("记录字段过长");
        return out;
    }

    public String render(Map<String, Object> values) {
        var semantic = new HashMap<String, String>();
        values.forEach((name, value) -> {
            if (fields.get(name).semantic()) semantic.put(name, value.toString());
        });
        var match = SLOT.matcher(template);
        boolean hasValue = false;
        int length = template.length();
        while (match.find()) {
            String value = semantic.get(match.group(1));
            if (value != null) {
                hasValue = true;
                length += value.length() - (match.end() - match.start());
            }
        }
        if (!hasValue) throw new IllegalArgumentException("模板至少需要一个非空语义字段");
        if (length > 16384) throw new IllegalArgumentException("渲染文本超过 8192 字节");
        String text = ENGINE.render(template, semantic);
        if (text.getBytes(StandardCharsets.UTF_8).length > 8192) throw new IllegalArgumentException("渲染文本超过 8192 字节");
        return text;
    }

    public static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("无效 JSON 数据");
        }
    }

    public static <T> T decode(String json, Class<T> type) {
        try {
            T value = JSON.readValue(json, type);
            if (value == null) throw new IllegalArgumentException("缺少 JSON 数据");
            return value;
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("JSON 格式、字段或类型错误");
        }
    }

    /** Keep decimals exact and reject invalid scalar coercions before Spring can turn them into doubles. */
    public static <T> T request(byte[] body, Class<T> type) {
        return decode(new String(body, StandardCharsets.UTF_8), type);
    }

    public static Map<String, Object> values(String json) {
        return JSON.convertValue(decode(json, JsonNode.class), new TypeReference<>() {});
    }

    public static BizUpsertRequest read(JsonNode node) {
        if (node == null || !node.isObject() || !node.path("bizId").isTextual()
                || !node.path("revision").isIntegralNumber() || !node.path("revision").canConvertToLong()) {
            throw new IllegalArgumentException("bizId 或 revision 类型错误");
        }
        for (String key : List.of("bizType", "sourceVersion", "ownerUserId", "ownerOrgId")) {
            if (node.hasNonNull(key) && !node.get(key).isTextual()) throw new IllegalArgumentException(key + " 必须是文本");
        }
        return decode(node.toString(), BizUpsertRequest.class);
    }
}
