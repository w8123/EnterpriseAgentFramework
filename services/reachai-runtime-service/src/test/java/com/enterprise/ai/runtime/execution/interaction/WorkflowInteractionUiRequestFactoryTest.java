package com.enterprise.ai.runtime.execution.interaction;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class WorkflowInteractionUiRequestFactoryTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void simpleFormAddsOnlyRenderingAndTheExistingHandlerStillValidatesOriginalValues() {
        var node = node(Map.of("interactionType", "COLLECT_INPUT", "title", "场地要求", "message", "填写查询条件",
                "fields", List.of(
                        Map.of("name", "venue", "required", true, "label", "区域", "targetPath", "filter.venue"),
                        Map.of("key", "seats", "type", "integer", "label", "座位数", "required", false)),
                "prefilled", Map.of("venue", "东区")));
        var context = new LinkedHashMap<String, Object>();
        var waiting = WorkflowInteractionNodeHandler.execute(node, context);
        assertTrue(waiting.isWaitingUser());
        assertEquals("请在卡片中完成操作后继续。", waiting.answer());
        JsonNode card = mapper.valueToTree(waiting.uiRequest());
        assertEquals("COLLECT_INPUT", card.get("type").asText());
        assertEquals("form", card.get("component").asText());
        assertEquals("填写查询条件", card.get("message").asText());
        assertEquals("text_and_card", card.at("/presentation/mode").asText());
        assertTrue(card.at("/fields/0/required").asBoolean());
        assertEquals("integer", card.at("/fields/1/type").asText());
        assertEquals("submit", card.at("/actions/0/action").asText());
        var surface = surface(card);
        assertEquals(waiting.interactionId(), surface.get("surfaceId").asText());
        assertEquals("东区", surface.at("/dataModel/values/venue").asText());
        assertEquals("", surface.at("/dataModel/values/seats").textValue());
        assertEquals("/values/venue", component(surface, "field1").at("/value/@path").asText());
        assertEquals("/values/seats", component(surface, "submit").at("/action/event/context/seats/@path").asText());
        assertEquals("cancel", component(surface, "cancel").at("/action/event/name").asText());

        context.put(WorkflowInteractionCodes.RESUME_CONTEXT_KEY, Map.of("interactionId", waiting.interactionId(),
                "nodeId", node.getId(), "action", "submit", "values", Map.of("seats", 7)));
        var invalid = WorkflowInteractionNodeHandler.execute(node, context);
        assertTrue(invalid.isWaitingUser());
        assertTrue(invalid.answer().contains("重新提交"));
        assertTrue(invalid.metadata().containsKey("validationErrors"));
        assertEquals(waiting.interactionId(), invalid.interactionId());
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("venue", "南区");
        values.put("seats", null);
        context.put(WorkflowInteractionCodes.RESUME_CONTEXT_KEY, Map.of("interactionId", waiting.interactionId(),
                "nodeId", node.getId(), "action", "submit", "values", values));
        var done = WorkflowInteractionNodeHandler.execute(node, context);
        assertTrue(done.success(), done.code());
        assertEquals(values, done.metadata().get("submittedPayload"));
    }

    @Test
    void choiceButtonsReferenceOriginalOptionsAndTheOriginalActionStillSelectsTheRoute() {
        var options = List.of(Map.of("label", "上午", "value", 1), Map.of("label", "下午", "value", 2, "route", "late"));
        var node = node(Map.of("interactionType", "USER_CHOICE", "component", "choice", "options", options));
        var context = new LinkedHashMap<String, Object>();
        var waiting = WorkflowInteractionNodeHandler.execute(node, context);
        JsonNode card = mapper.valueToTree(waiting.uiRequest());
        assertEquals(mapper.valueToTree(options), card.get("options"));
        var surface = surface(card);
        assertEquals("下午", component(surface, "choice2Text").path("text").asText());
        assertEquals("choice2", component(surface, "choice2").at("/action/event/context/choiceRef").asText());
        assertFalse(surface.toString().contains("late"));
        context.put(WorkflowInteractionCodes.RESUME_CONTEXT_KEY, Map.of("interactionId", waiting.interactionId(),
                "nodeId", node.getId(), "action", "choose", "values", Map.of("value", 2)));
        var done = WorkflowInteractionNodeHandler.execute(node, context);
        assertTrue(done.success(), done.code());
        assertEquals("late", done.metadata().get("route"));
        assertEquals("choose", done.metadata().get("action"));
        assertEquals(2, ((Map<?, ?>) done.metadata().get("submittedPayload")).get("selected"));
    }

    @Test
    void tableUsesOnlyDeclaredColumnsInOrderAndPreservesPresentationEvenForOneRow() {
        var row = Map.of("site", "北区", "hours", 4.0, "privateNotes", "not-projected");
        var columns = List.of(Map.of("field", "hours", "title", "用时"), "site");
        for (var rows : List.of(List.of(row), List.of(row, row))) {
            var request = request(Map.of("interactionType", "PRESENT_OUTPUT", "component", "table",
                    "renderSchema", Map.of("columns", columns), "data", rows));
            assertEquals("table", request.component());
            assertEquals("card_only", request.presentation().get("mode"));
            assertEquals(rows, request.data());
            assertEquals(columns, request.schema().get("columns"));
            assertFalse((Boolean) request.behavior().get("blocking"));
            var surface = surface(mapper.valueToTree(request.toMap()));
            assertEquals("Row", component(surface, "tableHead").get("component").asText());
            assertEquals("用时", component(surface, "head0").get("text").asText());
            assertEquals("/cell0_1", component(surface, "cell0_1").at("/text/@path").asText());
            assertEquals("4", surface.at("/dataModel/cell0_0").textValue());
            assertEquals("北区", surface.at("/dataModel/cell0_1").textValue());
            assertEquals(rows.size() * 2, surface.path("dataModel").size());
            assertFalse(surface.toString().contains("not-projected"));
            assertFalse(surface.toString().contains("tableTotal"));
        }
    }

    @Test
    void retiredInteractionSchemasFailBeforePresentationOrResume() {
        for (var type : List.of("PRESENT_OUTPUT", "COLLECT_INPUT")) {
            for (var retired : List.of(Map.of("schema", Map.of()),
                    Map.of("renderSchema", Map.of("schema", Map.of(), "titleField", "name")))) {
                var config = new LinkedHashMap<String, Object>(retired);
                config.put("interactionType", type);
                var context = new LinkedHashMap<String, Object>();
                var result = WorkflowInteractionNodeHandler.execute(node(config), context);
                assertEquals(WorkflowInteractionCodes.VALIDATION_FAILED, result.code());
                assertTrue(context.isEmpty());
                assertThrows(IllegalArgumentException.class, () -> request(config));
            }
        }
    }

    @Test
    void onlyEnabledVariantsCanBuildCardsAndBothFormatsUseSchemaVersion() {
        for (String type : List.of("CUSTOM", "UNKNOWN")) {
            var config = Map.<String, Object>of("interactionType", type, "rendererKey", "form");
            assertEquals(WorkflowInteractionCodes.VARIANT_DISABLED,
                    WorkflowInteractionNodeHandler.execute(node(config), new LinkedHashMap<>()).code());
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> request(config));
        }
        var request = WorkflowInteractionUiRequestFactory.build(node(Map.of("interactionType", "CONFIRM_ACTION")),
                Map.of("workflowVersion", "v2"), "wfi_fixture", WorkflowInteractionType.CONFIRM_ACTION);
        assertFalse(request.toMap().containsKey("workflowVersionId"));
        for (JsonNode wire : List.of(mapper.<JsonNode>valueToTree(request), mapper.<JsonNode>valueToTree(request.toMap()))) {
            assertEquals("1.0", wire.path("schemaVersion").asText());
            assertFalse(wire.has("protocolVersion"));
        }
    }

    @Test
    void unsupportedSurfaceFeaturesKeepTheirOriginalRenderer() {
        var form = Map.of("key", "input", "label", "条件");
        List<Map<String, Object>> card = List.of(
                Map.of("interactionType", "REVIEW_EDIT", "fields", List.of(form)),
                Map.of("interactionType", "CONFIRM_ACTION"),
                Map.of("interactionType", "COLLECT_INPUT", "fields", List.of(Map.of("key", "f", "type", "file"))),
                Map.of("interactionType", "COLLECT_INPUT", "fields", List.of(Map.of("key", "f", "pattern", ".*"))),
                Map.of("interactionType", "COLLECT_INPUT", "fields", List.of(Map.of("key", "password"))),
                Map.of("interactionType", "COLLECT_INPUT", "fields", List.of(form), "actions", List.of(Map.of("id", "confirm"))),
                Map.of("interactionType", "USER_CHOICE", "multiple", true, "options", List.of("a", "b")),
                Map.of("interactionType", "USER_CHOICE", "fields", List.of(Map.of(
                        "key", "choices", "type", "multi_select", "options", List.of(Map.of("value", "a"))))),
                Map.of("interactionType", "USER_CHOICE", "options", List.of("a", "a")),
                Map.of("interactionType", "PRESENT_OUTPUT", "presentation", Map.of("mode", "text_only"), "data", Map.of("k", 1)),
                Map.of("interactionType", "PRESENT_OUTPUT", "component", "table", "data", java.util.Collections.nCopies(13, form)),
                Map.of("interactionType", "PRESENT_OUTPUT", "data", Map.of("accessToken", "private")));
        for (var config : card) {
            var request = request(config);
            assertEquals(config.get("interactionType"), request.extension().get("interactionType"));
            assertFalse(request.extension().containsKey("a2ui"), config.toString());
        }
    }

    private GraphSpec.Node node(Map<String, Object> config) {
        return GraphSpec.Node.builder().id("interactive").type("INTERACTION").name("查询").config(config).build();
    }

    private WorkflowInteractionUiRequest request(Map<String, Object> config) {
        return WorkflowInteractionUiRequestFactory.build(node(config), Map.of(), "wfi_fixture",
                WorkflowInteractionType.resolve(config));
    }

    private JsonNode surface(JsonNode card) {
        var message = card.at("/extension/a2ui/messages/0");
        assertEquals("1.0", message.path("version").asText());
        assertEquals("https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json",
                message.at("/createSurface/catalogId").asText());
        assertEquals(card.get("interactionId"), message.at("/createSurface/surfaceId"));
        return message.path("createSurface");
    }

    private JsonNode component(JsonNode surface, String id) {
        for (var item : surface.path("components")) if (id.equals(item.path("id").asText())) return item;
        return fail("Missing component " + id);
    }

    @Test
    void resolvesDollarPrefixedBusinessAliasPathAndPromotesRenderSchema() {
        List<Map<String, Object>> records = List.of(
                Map.of("id", "t1", "name", "Team One"),
                Map.of("id", "t2", "name", "Team Two"));
        GraphSpec.Node node = GraphSpec.Node.builder()
                .id("show")
                .type("INTERACTION")
                .name("Results")
                .config(Map.of(
                        "interactionType", "PRESENT_OUTPUT",
                        "component", "LIST_CARD",
                        "dataExpression", "$.team_result.data.records",
                        "renderSchema", Map.of(
                                "titleField", "name",
                                "initialVisibleCount", 5)))
                .build();
        Map<String, Object> context = Map.of(
                "var", Map.of(
                        "team_result", Map.of(
                                "data", Map.of("records", records))),
                "lastOutput", Map.of("unexpected", true));

        WorkflowInteractionUiRequest request = WorkflowInteractionUiRequestFactory.build(
                node, context, "ix-1", WorkflowInteractionType.PRESENT_OUTPUT);

        assertEquals("list_card", request.component());
        assertEquals(records, request.data());
        assertEquals("name", request.schema().get("titleField"));
        assertEquals(5, request.schema().get("initialVisibleCount"));
        assertEquals(false, request.behavior().get("blocking"));
        assertEquals(WorkflowInteractionPresentationPolicy.CARD_ONLY,
                request.presentation().get("mode"));
        assertEquals(request.presentation(), request.toMap().get("presentation"));
    }

    @Test
    void resolvesNestedLastOutputPath() {
        List<Map<String, Object>> records = List.of(Map.of("id", 1));
        GraphSpec.Node node = GraphSpec.Node.builder()
                .id("show")
                .type("INTERACTION")
                .config(Map.of(
                        "interactionType", "PRESENT_OUTPUT",
                        "component", "list_card",
                        "dataExpression", "lastOutput.records"))
                .build();

        WorkflowInteractionUiRequest request = WorkflowInteractionUiRequestFactory.build(
                node,
                Map.of("lastOutput", Map.of("records", records, "total", 1)),
                "ix-2",
                WorkflowInteractionType.PRESENT_OUTPUT);

        assertEquals(records, request.data());
    }

    @Test
    void honorsExplicitTextAndCardPresentationMode() {
        GraphSpec.Node node = GraphSpec.Node.builder()
                .id("show")
                .type("INTERACTION")
                .config(Map.of(
                        "interactionType", "PRESENT_OUTPUT",
                        "component", "detail",
                        "presentation", Map.of("mode", "text_and_card")))
                .build();

        WorkflowInteractionUiRequest request = WorkflowInteractionUiRequestFactory.build(
                node, Map.of("lastOutput", Map.of("name", "Team One")), "ix-3",
                WorkflowInteractionType.PRESENT_OUTPUT);

        assertEquals(WorkflowInteractionPresentationPolicy.TEXT_AND_CARD,
                request.presentation().get("mode"));
        var surface = surface(mapper.valueToTree(request.toMap()));
        assertEquals("name　Team One", surface.at("/dataModel/row0").textValue());
        assertEquals("/row0", component(surface, "row0").at("/text/@path").asText());
    }

    @Test
    void workflowChartsRequireAnAuthoredSeriesAndConsistentUnitsEvenWhenTheyAreHidden() {
        var spec = new LinkedHashMap<String,Object>();
        spec.put("columns",List.of("name","value"));
        var config = new LinkedHashMap<String,Object>();
        config.put("interactionType","PRESENT_OUTPUT");
        config.put("component","table");
        config.put("renderSchema",spec);
        config.put("data", List.of(Map.of("name","a","value",1),Map.of("name","b","value",30)));
        assertEquals(true,request(config).extension().get("chartDisabled"));
        spec.put("resultView", Map.of("type","bar","labelIndex",0,"valueIndex",1));
        var graph = request(config);
        assertTrue(graph.extension().containsKey("a2ui"));
        assertFalse(graph.extension().containsKey("chartDisabled"));
        config.put("data",List.of(Map.of("name","a","value",1,"unit","h"),
                Map.of("name","b","value",30,"unit","min")));
        assertEquals(true,request(config).extension().get("chartDisabled"));
    }

}
