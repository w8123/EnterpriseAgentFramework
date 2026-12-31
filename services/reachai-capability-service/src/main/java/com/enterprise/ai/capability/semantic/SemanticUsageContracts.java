package com.enterprise.ai.capability.semantic;

import com.enterprise.ai.agent.capability.catalog.tool.definition.ToolDefinitionParameter;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodCatalogService;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiCatalogService;
import com.enterprise.ai.capability.registry.CapabilityChangePolicy;
import com.enterprise.ai.capability.semantic.SemanticStore.Card;
import com.enterprise.ai.capability.semantic.SemanticStore.Project;
import com.enterprise.ai.common.capability.HttpApiJsonBinding;
import com.enterprise.ai.common.capability.HttpApiMcpToolContract;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.capability.semantic.SemanticInput.require;

/** Check the developer's examples against accepted inputs. No inference or business calls. */
@Component
@RequiredArgsConstructor
class SemanticUsageContracts {
    private final BusinessMethodCatalogService methods;
    private final HttpApiCatalogService apis;
    private final ObjectMapper json;

    record Contract(String hash, Map<String, JsonNode> fields, String sideEffect, List<JsonNode> outputs) {
        boolean readOnly() {
            return "READ_ONLY".equals(CapabilityChangePolicy.sideEffect(sideEffect));
        }

        void checkParameter(String name) {
            parameter(this, name);
        }
    }
    record Submission(Set<String> usages, boolean io) {}
    private static final Set<String> SCALARS = Set.of("string", "integer", "number");

    Map<String, Contract> current(Project project, List<Card> cards) {
        var contracts = new HashMap<String, Contract>();
        for (int start = 0; start < cards.size(); start += 150)
            collect(project, cards.subList(start, Math.min(cards.size(), start + 150)), contracts);
        return contracts;
    }

    private void collect(Project project, List<Card> cards, Map<String, Contract> contracts) {
        var methodNames = cards.stream().filter(c -> c.kind().equals("BUSINESS_METHOD")).map(Card::name).toList();
        for (var method : methods.findByQualifiedNames(project.id(), project.code(), methodNames)) {
            if (!"READY".equals(method.sourceAvailability()) || method.revision() == null
                    || method.revision().getInvocationHash() == null) continue;
            var fields = new HashMap<String, JsonNode>();
            collectParameters(fields, "", method.declaration().parameters());
            var metadata = method.declaration().metadata();
            var schema = metadata == null ? null : metadata.get("resultSchema");
            var responseType = method.declaration().responseType();
            boolean rawText = "string".equalsIgnoreCase(responseType) || "java.lang.String".equals(responseType)
                    || "<class 'str'>".equals(responseType) || "str".equals(responseType);
            contracts.put(method.asset().getQualifiedName(), new Contract(method.revision().getInvocationHash(),
                    fields, method.declaration().sideEffect(), rawText || schema == null || Boolean.FALSE.equals(method.declaration().enabled())
                    ? List.of() : List.of(json.valueToTree(schema))));
        }
        var apiNames = cards.stream().filter(c -> c.kind().equals("HTTP_API")).map(Card::name).toList();
        apis.mcpContracts(project.id(), project.code(), apiNames).forEach((name, api) -> {
            if (!api.sourceConfirmed() || !"ACCEPTED".equals(api.sourceStatus()) || !api.mcpCallSupported()
                    || api.acceptedContractHash() == null || !api.acceptedContractHash().equals(api.candidateContractHash())
                    || api.acceptedContract() == null) return;
            var fields = new HashMap<String, JsonNode>();
            collectProperties(fields, "", HttpApiMcpToolContract.inputSchema(api.acceptedContract(), Map.of(), json));
            var outputs = new ArrayList<JsonNode>();
            for (var response : api.acceptedContract().path("responses")) {
                if (!response.path("status").asText("200").matches("2([0-9]{2}|[xX]{2})")) continue;
                boolean jsonType = false;
                for (var type : response.path("contentTypes"))
                    if (type.asText().matches("(?i)application/([a-z0-9.+-]+\\+)?json(;.*)?")) jsonType = true;
                outputs.add(jsonType ? response.path("schema") : json.nullNode());
            }
            contracts.put(name, new Contract(api.acceptedContractHash(), fields,
                    api.acceptedContract().path("sideEffect").asText(), outputs));
        });
    }

    void verify(Project project, List<Card> pending, Map<String, Submission> submitted) {
        if (submitted.isEmpty()) return;
        var cards = pending.stream().filter(card -> submitted.containsKey(card.name())).toList();
        var contracts = current(project, cards);
        for (var card : cards) {
            var contract = contracts.get(card.name());
            require(contract != null && contract.hash() != null && contract.hash().matches("[0-9a-f]{64}"),
                    "业务用法需要来源一致、已接纳且支持调用的契约");
            var submission = submitted.get(card.name());
            if (submission.io()) {
                var data = card.data();
                require(!data.has("ioContractHash") || contract.hash().equals(data.path("ioContractHash").asText()),
                        "对象或指标关联所依据的契约已变化，请核对当前定义后重新提取");
                verifyInputs(contract, data);
                boolean hasMetrics = SemanticInput.hasMetrics(data);
                if (hasMetrics) {
                    require(contract.readOnly(),
                            "指标字段只能绑定只读能力");
                    for (var field : data.path("fieldSemantics")) {
                        if (!field.has("timeArg")) continue;
                        var parameter = parameter(contract, field.get("timeArg").asText());
                        require(SCALARS.contains(parameter.path("type").asText()), "时间入参必须是标量");
                    }
                }
                if (!hasMetrics && data.path("accepts").isEmpty() && data.path("provides").isEmpty()) data.remove("ioContractHash");
                else data.put("ioContractHash", contract.hash());
            }
            for (var usage : card.data().path("usages")) {
                // Re-attest only the submitted uses. A partial update cannot rebind old uses after drift.
                if (!submission.usages().contains(usage.path("key").asText())) continue;
                verifyInputs(contract, usage);
                require(!usage.has("contractHash") || contract.hash().equals(usage.path("contractHash").asText()),
                        "用法所依据的契约已变化，请核对当前定义后重新提取");
                for (var arg : usage.path("requiredArgs"))
                    require(contract.fields().containsKey(arg.asText()), "用法的待补参数未在契约声明");
                usage.path("fixedArgs").fields().forEachRemaining(pair -> {
                    var field = contract.fields().get(pair.getKey());
                    require(field != null && !field.path("type").asText("").isBlank(), "用法的固定参数未在契约声明");
                    try {
                        HttpApiJsonBinding.bind(field, json.convertValue(pair.getValue(), Object.class), json);
                    } catch (IllegalArgumentException invalid) {
                        throw new IllegalArgumentException("业务用法固定值不符合参数类型或取值约束");
                    }
                });
                ((ObjectNode) usage).put("contractHash", contract.hash());
            }
            require(card.data().toString().length() <= 48_000, "card");
        }
    }

    private static JsonNode parameter(Contract contract, String parameter) {
        var field = contract.fields().get(parameter);
        require(field != null, "绑定参数未在契约声明");
        for (String path = parameter; ; path = path.substring(0, path.lastIndexOf('.'))) {
            var schema = contract.fields().get(path);
            require(schema != null && !sensitive(schema), "敏感字段不允许绑定");
            if (!path.contains(".")) return field;
        }
    }

    private static void verifyInputs(Contract contract, JsonNode row) {
        for (var input : row.path("accepts")) {
            var field = parameter(contract, input.get("parameter").asText());
            String type = field.path("type").asText();
            if (input.path("multiple").asBoolean()) {
                var items = field.path("items");
                require("array".equals(type) && !sensitive(items)
                        && (!items.has("type") || SCALARS.contains(items.get("type").asText())), "对象绑定需要标量数组");
            } else require(SCALARS.contains(type), "对象绑定需要标量参数");
        }
    }

    static boolean sensitive(JsonNode field) {
        return field.path("writeOnly").asBoolean() || field.path("x-sensitive").asBoolean()
                || "true".equalsIgnoreCase(field.path("sensitive").asText())
                || "password".equalsIgnoreCase(field.path("format").asText());
    }

    private void collectParameters(Map<String, JsonNode> fields, String prefix, List<ToolDefinitionParameter> parameters) {
        if (parameters == null) return;
        for (var parameter : parameters) {
            String name = prefix + parameter.name();
            var type = parameter.type();
            if (type == null || type.isBlank()) type = "string";
            if (!parameter.children().isEmpty() && !"array".equals(type)) type = "object";
            var field = json.createObjectNode().put("type", type);
            if (parameter.metadata() instanceof Map<?,?> metadata) {
                for (String key : List.of("enum", "const", "minimum", "maximum", "minLength", "maxLength",
                        "items", "writeOnly", "x-sensitive", "sensitive", "format"))
                    if (metadata.get(key) != null) field.set(key, json.valueToTree(metadata.get(key)));
                // SDK arrays use itemsType in the published tool schema.
                if ("array".equals(type) && metadata.get("itemsType") instanceof String itemsType
                        && !itemsType.isBlank() && !field.has("items")) field.putObject("items").put("type", itemsType);
            }
            if ("array".equals(type) && !parameter.children().isEmpty()) field.putObject("items").put("type", "object");
            fields.put(name, field);
            if ("object".equals(type)) collectParameters(fields, name + ".", parameter.children());
        }
    }

    private void collectProperties(Map<String, JsonNode> fields, String prefix, JsonNode schema) {
        schema.path("properties").fields().forEachRemaining(entry -> {
            String name = prefix + entry.getKey();
            fields.put(name, entry.getValue());
            if ("object".equals(entry.getValue().path("type").asText()))
                collectProperties(fields, name + ".", entry.getValue());
        });
    }
}
