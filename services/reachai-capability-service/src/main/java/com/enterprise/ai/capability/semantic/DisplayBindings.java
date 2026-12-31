package com.enterprise.ai.capability.semantic;

import com.enterprise.ai.capability.semantic.SemanticStore.Card;
import com.enterprise.ai.capability.semantic.SemanticUsageContracts.Contract;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static com.enterprise.ai.capability.semantic.SemanticInput.require;

/** Verifies exact references against accepted contracts. Does not discover by title, grant or execute. */
record DisplayBindings(Map<String, Card> cards, Map<String, ObjectNode> terms, Set<String> targets,
                       Set<String> disputes, Map<String, Contract> contracts) {
    void pin(ObjectNode item) {
        var binding = (ObjectNode) item.at("/bindings/0");
        var name = binding.get("qualifiedName").asText();
        require(!disputes.contains(name), "有待裁决的来源，展示项请标明冲突");
        var card = cards.get(name);
        var contract = contracts.get(name);
        String basis = verify(item, binding, card, contract);
        if (binding.has("basisHash")) require(basis.equals(binding.get("basisHash").asText()),
                "字段或用法已变化，请重新核对展示项");
        binding.put("contractHash", contract.hash()).put("assetKind", card.kind()).put("basisHash", basis);
    }

    void refresh(ObjectNode item) {
        var binding = (ObjectNode) item.at("/bindings/0");
        var name = binding.get("qualifiedName").asText();
        if (disputes.contains(name)) {
            item.put("status", "CONFLICT").put("statusReason", "关联来源有未裁决分歧");
            return;
        }
        try {
            require(binding.has("contractHash") && binding.has("assetKind"), "缺少来源版本");
            String basis = verify(item, binding, cards.get(name), contracts.get(name));
            require(basis.equals(binding.path("basisHash").asText()), "指标、字段或用法已变化");
        } catch (IllegalArgumentException stale) {
            item.put("status", "STALE").put("statusReason", stale.getMessage());
        }
    }

    private String verify(ObjectNode item, ObjectNode binding, Card card, Contract contract) {
        require(card != null && contract != null && contract.readOnly(), "未找到已接纳且来源一致的只读契约");
        require(!binding.has("assetKind") || card.kind().equals(binding.path("assetKind").asText()), "展示项来源类型不符");
        require(contract.hash().equals(card.data().path("ioContractHash").asText())
                && (!binding.has("contractHash") || contract.hash().equals(binding.get("contractHash").asText())),
                "展示项来源契约已变化");
        var term = terms.get(item.get("termKey").asText());
        require(term != null && "METRIC".equals(term.path("category").asText()), "展示项指标未登记");
        boolean target = targets.contains(item.get("termKey").asText());
        if ("TARGET".equals(item.get("purpose").asText())) require(target, "目标值须引用明确关联的目标指标");
        if ("VALUE".equals(item.get("purpose").asText())) require(!target, "目标指标不能用作实际值");
        var field = find(card.data().path("fieldSemantics"), "path", binding.get("path"));
        require(field != null && item.get("termKey").equals(field.get("termKey")), "展示字段与指标绑定不匹配");
        require(!contract.outputs().isEmpty(), "未声明结构化响应，请保留待核项");
        for (var schema : contract.outputs()) checkNumericField(schema, binding.get("path").asText());
        for (String key : List.of("object", "unit")) {
            var expected = field.get(key);
            if (expected == null && key.equals("unit")) expected = term.get("unit");
            require(!item.has(key) || item.get(key).equals(expected), "展示项对象或单位与来源不符");
        }
        var usage = binding.has("usageKey") ? find(card.data().path("usages"), "key", binding.get("usageKey")) : null;
        require(!binding.has("usageKey") || usage != null && contract.hash().equals(usage.path("contractHash").asText()),
                "展示项所引用的用法不存在或版本已变化");
        // Human locks and search aliases have no effect on the value being presented.
        var semantics = term.deepCopy();
        semantics.remove(List.of("humanLocked", "aliases"));
        var basis = item.arrayNode().add(semantics).add(target).add(field);
        if (usage != null) basis.add(usage);
        for (var parameter : binding.path("parameters")) {
            String name = parameter.get("name").asText();
            contract.checkParameter(name);
            String source = parameter.get("source").asText();
            boolean fixed = usage != null && usage.path("fixedArgs").has(name);
            require(fixed == "FIXED".equals(source), "固定参数须与所引用的用法一致");
            if ("TIME".equals(source))
                require(name.equals(field.path("timeArg").asText()), "时间参数与指标绑定不符");
            if ("UPSTREAM".equals(source)) {
                JsonNode input = usage == null ? null : find(usage.path("accepts"), "parameter", parameter.get("name"));
                if (input == null) input = find(card.data().path("accepts"), "parameter", parameter.get("name"));
                require(input != null, "前置对象未关联该参数");
                basis.add(input);
            }
            if ("PAGE".equals(source))
                require(item.has("pageKey") || item.has("routePath"), "页面参数缺少来源页面");
        }
        return fingerprint(basis);
    }

    // JSON encoded in a string, unknown schemas and ambiguous variants cannot attest a numeric field.
    private static void checkNumericField(JsonNode schema, String path) {
        for (String part : path.split("\\.")) {
            require("object".equals(schemaType(schema)), "响应对象路径不匹配");
            boolean array = part.endsWith("[]");
            schema = schema.path("properties").path(array ? part.substring(0, part.length() - 2) : part);
            if (array) {
                require("array".equals(schemaType(schema)), "响应数组路径不匹配");
                schema = schema.path("items");
            }
        }
        require(Set.of("number", "integer").contains(schemaType(schema)), "响应契约未声明该数值字段");
    }

    private static String schemaType(JsonNode schema) {
        require(!SemanticUsageContracts.sensitive(schema) && !schema.has("$ref") && !schema.has("anyOf")
                && !schema.has("allOf") && !schema.has("oneOf"), "响应结构不明确或字段受保护");
        var type = schema.path("type");
        if (!type.isArray()) return type.asText("");
        String selected = "";
        for (var element : type) {
            if ("null".equals(element.asText())) continue;
            require(selected.isEmpty() && element.isTextual(), "多种候选响应类型");
            selected = element.asText();
        }
        return selected;
    }

    private static JsonNode find(JsonNode rows, String property, JsonNode value) {
        JsonNode match = null;
        for (var row : rows) {
            if (!value.equals(row.get(property))) continue;
            require(match == null, "展示项引用存在多个候选");
            match = row;
        }
        return match;
    }

    // A contract hash alone cannot detect a changed fixed argument or meaning at the same path.
    private static String fingerprint(JsonNode source) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(ordered(source).toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static JsonNode ordered(JsonNode node) {
        if (node instanceof ObjectNode obj) {
            var sorted = new TreeMap<String, JsonNode>();
            obj.fields().forEachRemaining(e -> sorted.put(e.getKey(), ordered(e.getValue())));
            return obj.objectNode().setAll(sorted);
        }
        if (node.isArray()) {
            var sorted = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode();
            node.forEach(child -> sorted.add(ordered(child)));
            return sorted;
        }
        return node;
    }
}
