package com.enterprise.ai.runtime.interaction.a2ui;

import com.enterprise.ai.runtime.execution.interaction.ReadArguments;

import com.enterprise.ai.runtime.execution.AgentInputSessionService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AgentSurfaceTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void formBindsOnlyDeclaredScalarsAndPreservesTheirTypes() throws Exception {
        var input = AgentSurface.ask(AgentInputSessionService.newId(), mapper.readTree("""
                {"title":"补充场地要求","fields":[{"key":"site","label":"区域"},
                  {"key":"seats","type":"integer","label":"人数"},{"key":"size","type":"number","label":"面积"}]}
                """), null, java.util.Map.of(), false);
        assertEquals("AGENT_INPUT", input.request().get("type"));
        var saved = Map.<String, Object>of("name", "listSpaces", "kind", "CAPABILITY",
                "revision", "3", "workflowCalls", 0, "binding", input.binding());
        var fields = Map.of("site", Map.of("type", "string"), "seats", Map.of("type", "integer"),
                "size", Map.of("type", "number"));
        assertThrows(IllegalArgumentException.class, () -> AgentUiTurn.restore(saved,
                Map.of("seats", "5", "site", "东区", "size", "30.5")));
        assertThrows(IllegalArgumentException.class, () -> ReadArguments.bind(input.binding(),
                mapper.createObjectNode(), Map.of("properties", Map.of()), "CAPABILITY"));
        ReadArguments.bind(input.binding(), mapper.createObjectNode(), Map.of("properties", fields), "CAPABILITY");
        var query = AgentUiTurn.restore(saved, Map.of("seats", "5", "site", " 东区 ", "size", "30.5"));
        assertEquals(Map.of("seats", 5L, "site", "东区", "size", new BigDecimal("30.5")), query.parameters());
        assertThrows(IllegalArgumentException.class, () -> AgentUiTurn.restore(saved,
                Map.of("seats", "5", "site", "东区", "size", "30.5", "caller", "extra")));
        assertThrows(IllegalArgumentException.class, () -> AgentUiTurn.restore(saved,
                Map.of("seats", "2.3", "site", "东区", "size", "30.5")));
    }

    @Test
    void aFilteredTitleOrColumnSelectionCannotTurnTheFullReadIntoAMatchingSubset() throws Exception {
        var turn = new AgentUiTurn(null, null, null, null, null, false);
        turn.received(mapper, Map.of("items", List.of(Map.of("name","甲","open",true),
                Map.of("name","乙","open",false), Map.of("name","丙","open",true))));
        var spec = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree("""
                {"title":"开放场地","itemsPath":"/items","columns":[{"label":"名称","path":"/name"}]}
                """);
        for (Object count : List.of(2, 4, "3", 3.5, 4294967299L)) {
            spec.set("matchingRows", mapper.valueToTree(count));
            var error = assertThrows(IllegalArgumentException.class, () -> turn.present(spec));
            assertEquals("ROW_SCOPE_MISMATCH", error.getMessage());
        }
        spec.put("title","全部场地").put("matchingRows",3);
        var full = turn.present(spec).toString();
        assertTrue(full.contains("甲") && full.contains("乙") && full.contains("丙"));
        spec.remove("matchingRows");
        assertTrue(turn.present(spec).toString().contains("乙"));
    }

    @Test
    void resultsProjectOnlyRequestedFieldsFromAnAuthorizedRead() throws Exception {
        var turn = new AgentUiTurn(null, null, null, null, null, false);
        JsonNode spec = mapper.readTree("""
                {"title":"空闲场地","itemsPath":"/rows","columns":[{"label":"位置","path":"/site/name"}]}
                """);
        assertThrows(IllegalArgumentException.class, () -> turn.present(spec));
        turn.received(mapper, Map.of("rows", java.util.List.of(Map.of("site", Map.of("name","东区"),
                "other","hidden-detail", "secret","hidden-secret"))));
        var result = turn.present(spec);
        assertEquals("AGENT_DISPLAY", result.get("type"));
        assertEquals(Map.of("blocking", false), result.get("behavior"));
        var surface = mapper.valueToTree(result).at("/extension/a2ui/messages/0/createSurface");
        assertEquals("位置　东区", surface.at("/dataModel/row0").textValue());
        assertFalse(surface.toString().contains("tableHead"));
        assertTrue(result.toString().contains("东区"));
        assertFalse(result.toString().contains("hidden"));
        ((com.fasterxml.jackson.databind.node.ObjectNode) spec.at("/columns/0")).put("path", "/secret");
        assertThrows(IllegalArgumentException.class, () -> turn.present(spec));
        turn.received(mapper, "unstructured answer");
        assertThrows(IllegalArgumentException.class, () -> turn.present(spec));
    }

    @Test
    void multiRowResultsUseBasicRowsAndExactDecimalsFromTheSelectedArrayOnly() throws Exception {
        var turn = new AgentUiTurn(null, null, null, null, null, false);
        turn.received(mapper, """
                {"readings":[{"point":"甲","energy":85.0,"unit":"kWh","note":"private"},
                             {"point":"乙","energy":0.10000000000000000001,"unit":"kWh"}],
                 "other":[{"energy":800}]}
                """);
        var result = turn.present(mapper.readTree("""
                {"title":"读数","itemsPath":"/readings","columns":[
                    {"label":"测站","path":"/point"},{"label":"用电量","path":"/energy"}],
                 "sumPath":"/energy","unitPath":"/unit"}
                """));
        assertEquals(Map.of("mode", "text_and_card"), result.get("presentation"));
        var surface = mapper.valueToTree(result).at("/extension/a2ui/messages/0/createSurface");
        var nodes = new java.util.HashMap<String, JsonNode>();
        for (var node : surface.path("components")) assertNull(nodes.put(node.path("id").asText(), node));
        assertEquals(mapper.valueToTree(List.of("heading", "tableHead", "row0", "row1", "tableTotal")),
                nodes.get("body").path("children"));
        for (var id : List.of("tableHead", "row0", "row1")) {
            assertEquals("Row", nodes.get(id).path("component").asText());
            assertEquals(2, nodes.get(id).path("children").size());
            for (var ref : nodes.get(id).path("children")) {
                var text = nodes.get(ref.asText());
                assertEquals("Text", text.path("component").asText());
                if (!id.equals("tableHead")) assertEquals("/" + ref.asText(), text.at("/text/@path").asText());
            }
        }
        assertEquals("用电量", nodes.get("head1").path("text").asText());
        assertEquals("所示合计　85.10000000000000000001 kWh", nodes.get("tableTotal").path("text").asText());
        assertEquals(mapper.valueToTree(Map.of("cell0_0", "甲", "cell0_1", "85", "cell1_0", "乙",
                "cell1_1", "0.10000000000000000001")), surface.get("dataModel"));
        assertFalse(result.toString().contains("private"));
    }

    @Test
    void anOmittedUnsafeOrAmbiguousSumNeverSuppressesTheDisplayedRows() throws Exception {
        var turn = new AgentUiTurn(null, null, null, null, null, false);
        var spec = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree("""
                {"title":"分项时长","columns":[{"label":"编号","path":"/ref"},{"label":"时长","path":"/value"}]}
                """);
        turn.received(mapper, """
                [{"ref":17,"value":1.20,"unit":"h","secret":"hidden","extra":99},
                 {"ref":22,"value":0.8,"unit":"min","secret":"hidden","extra":198}]
                """);
        assertFalse(turn.present(spec).toString().contains("tableTotal"));
        spec.put("sumPath", "/extra");
        assertFalse(turn.present(spec).toString().contains("tableTotal"));
        spec.put("sumPath", "/value");
        for (var unit : List.of("/unit", "/secret", "literal", "/missing", "/ref")) {
            spec.put("unitPath", unit);
            var result = turn.present(spec).toString();
            assertTrue(result.contains("tableHead"));
            assertFalse(result.contains("tableTotal"));
            assertFalse(result.contains("hidden"));
        }
        spec.remove("unitPath");
        turn.received(mapper, """
                [{"ref":17,"value":1.2},{"ref":22,"value":"0.8"}]
                """);
        assertFalse(turn.present(spec).toString().contains("tableTotal"));
        turn.received(mapper, """
                [{"ref":17,"value":0.1},{"ref":22,"value":0.2}]
                """);
        assertFalse(turn.present(spec).toString().contains("tableTotal"));
        spec.put("itemsPath","/rows");
        turn.received(mapper, """
                {"rows":[{"ref":17,"value":0.1},{"ref":22,"value":0.2}],
                 "_measures":{"/rows/value":{"comparable":true,"additive":true}}}
                """);
        assertTrue(turn.present(spec).toString().contains("所示合计（时长）　0.3"));
    }

    @Test
    void optionalChartsReferenceOnlyTheProjectedMeasureAndNeverInvokeHostComponents() throws Exception {
        var turn = new AgentUiTurn(null, null, null, null, null, false);
        turn.received(mapper, """
                {"rows":[{"site":"北区","hours":3,"extra":14},{"site":"南区","hours":5,"extra":20}],
                 "_measures":{"/rows/hours":{"comparable":true,"additive":false}}}
                """);
        var spec = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree("""
                {"title":"工时","itemsPath":"/rows","columns":[{"label":"工时","path":"/hours"},{"label":"区域","path":"/site"}],
                 "chart":"bar","labelPath":"/site","valuePath":"/hours"}
                """);
        var ext = mapper.valueToTree(turn.present(spec)).get("extension");
        assertEquals(mapper.valueToTree(Map.of("type", "bar", "labelIndex", 1, "valueIndex", 0)), ext.get("resultView"));
        assertFalse(ext.get("a2ui").toString().contains("resultView"));
        assertFalse(ext.toString().contains("extra"));
        for (var path : List.of("/extra", "/site", "/missing")) {
            spec.put("valuePath", path);
            var extension = mapper.valueToTree(turn.present(spec)).get("extension");
            assertFalse(extension.has("resultView"));
            assertTrue(extension.has("a2ui"));
        }
        spec.put("valuePath", "/hours").put("chart", "component").put("key", "team.capacity");
        assertFalse(mapper.valueToTree(turn.present(spec)).get("extension").has("resultView"));
    }

    @Test
    void fullSizeTableHasBoundedCellsAndNeverTruncatesRowsForItsTotal() {
        var spec = mapper.createObjectNode().put("title", "分组读数").put("sumPath", "/value0");
        var columns = spec.putArray("columns");
        var rows = mapper.createArrayNode();
        for (int i = 0; i < 6; i++) columns.addObject().put("label", "读数" + i).put("path", "/value" + i);
        for (int i = 0; i < 12; i++) {
            var row = rows.addObject();
            for (int j = 0; j < 6; j++) row.put("value" + j, i + j);
        }
        var source = mapper.createObjectNode();
        source.set("rows", rows);
        source.putObject("_measures").putObject("/rows/value0").put("comparable",true).put("additive",true);
        spec.put("itemsPath","/rows");
        var request = AgentSurface.display("display", spec, source);
        var surface = mapper.valueToTree(request).at("/extension/a2ui/messages/0/createSurface");
        assertEquals(95, surface.path("components").size());
        assertEquals(72, surface.path("dataModel").size());
        assertTrue(surface.toString().contains("所示合计（读数0）　66"));
        rows.addObject();
        assertThrows(IllegalArgumentException.class, () -> AgentSurface.display("display", spec, source));
    }

    @Test
    void choicesAreOpaqueAndAmbiguousLabelsAreRejected() throws Exception {
        var spec = mapper.readTree("""
                {"title":"选择场地","labelPath":"/title","valuePath":"/key","valueKey":"space"}
                """);
        var data = mapper.readTree("""
                [{"title":"东区","key":"hidden-A"},{"title":"西区","key":"hidden-B"}]
                """);
        var choice = AgentSurface.ask(AgentInputSessionService.newId(), spec, data, java.util.Map.of(), false);
        assertFalse(choice.request().toString().contains("hidden-"));
        ReadArguments.bind(choice.binding(), spec, Map.of("properties", Map.of("space", Map.of("type", "string"))), "CAPABILITY");
        var saved = Map.<String, Object>of("name","listSpaces","kind","CAPABILITY",
                "revision","3","workflowCalls",0,"binding",choice.binding());
        assertThrows(IllegalArgumentException.class, () -> AgentUiTurn.restore(saved, Map.of("choiceRef", "hidden-A")));
        ((com.fasterxml.jackson.databind.node.ObjectNode) data.get(1)).put("title", "东区");
        assertThrows(IllegalArgumentException.class, () -> AgentSurface.ask("x", spec, data, java.util.Map.of(), false));
    }

    @Test
    void singleSdkObjectAndDirectObjectBothProjectExactlyOneVerifiedRow() throws Exception {
        var row = mapper.readTree("""
                {"scope":"本期","total":0,"secret":"hidden","tokenCount":"not a count","missing":null}
                """);
        for (String path : List.of("", "/data")) {
            var turn = new AgentUiTurn(null, null, null, null, null, false);
            turn.received(mapper, path.isEmpty() ? row : Map.of("data", row));
            assertEquals(List.of(Map.of("itemsPath", path, "rows", 1,
                    "rowPaths", List.of("/scope", "/total"))), turn.projections());
            var spec = mapper.readTree("""
                    {"title":"汇总","itemsPath":"%s","columns":[
                     {"label":"范围","path":"/scope"},{"label":"数量","path":"/total"}]}
                    """.formatted(path));
            var display = mapper.valueToTree(turn.present(spec)).toString();
            assertTrue(display.contains("本期") && display.contains("数量　0"), display);
            assertFalse(display.contains("hidden"));
        }
    }

    @Test
    void singleSdkObjectDoesNotPromoteEmptyPagesOrUnrelatedMetadata() {
        var turn = new AgentUiTurn(null, null, null, null, null, false);
        for (var output : List.of(
                Map.of("data", Map.of("total", 4, "records", List.of())),
                Map.of("data", Map.of("total", 49, "records", java.util.Collections.nCopies(49, Map.of("n", 1)))),
                Map.of("data", Map.of("secret", "hidden", "tokenCount", "not a count")),
                Map.of("trace", Map.of("total", 4)), Map.of("data", Map.of()))) {
            turn.received(mapper, output);
            assertTrue(turn.projections().isEmpty(), turn.projections().toString());
        }
    }

    @Test
    void nestedResultsAdvertiseOnlyUsablePointersAndBindOneNestedCapabilityArgument() throws Exception {
        var turn = new AgentUiTurn(null, null, null, null, null, false);
        var read = mapper.readTree("""
                {"data":{"payload":{"matches":[
                  {"title":"西区","ref":17,"secret":"private","sparse":"first"},
                  {"title":"东区","ref":26,"secret":"private"}]}}}
                """);
        turn.received(mapper, read);
        assertEquals(java.util.List.of(Map.of("itemsPath", "/data/payload/matches", "rows", 2,
                "rowPaths", java.util.List.of("/title", "/ref"))), turn.projections());
        var spec = mapper.readTree("""
                {"title":"选择区域","itemsPath":"/data/payload/matches","labelPath":"/title",
                 "valuePath":"/ref","valueKey":"filter.region"}
                """);
        var input = AgentSurface.ask(AgentInputSessionService.newId(), spec, read, java.util.Map.of(), false);
        var saved = Map.<String, Object>of("name", "findVenues", "kind", "CAPABILITY",
                "revision", "9", "workflowCalls", 0, "binding", input.binding());
        var ref = ((Map<?, ?>) input.binding().get("choices")).keySet().iterator().next();
        assertThrows(IllegalArgumentException.class, () -> ReadArguments.bind(input.binding(), spec, Map.of(), "CAPABILITY"));
        assertThrows(IllegalArgumentException.class, () -> AgentUiTurn.restore(saved, Map.of("choiceRef", ref)));
        ReadArguments.bind(input.binding(), spec, Map.of("properties", Map.of("filter",
                Map.of("type", "object", "properties", Map.of("region", Map.of("type", "integer"))))), "CAPABILITY");
        assertEquals(Map.of("filter", Map.of("region", 17)), AgentUiTurn.restore(saved, Map.of("choiceRef", ref)).parameters());
        ((com.fasterxml.jackson.databind.node.ObjectNode) spec).put("valueKey", "filter.__proto__.region");
        assertThrows(IllegalArgumentException.class, () -> AgentSurface.ask("x", spec, read, java.util.Map.of(), false));
    }

    @Test
    void refusesSensitiveFieldsPrototypeKeysAndUndeclaredInputKinds() throws Exception {
        for (String key : java.util.List.of("apiKey", "password", "__proto__", "constructor", "choiceRef", "a/b")) {
            var spec = mapper.readTree("""
                    {"title":"查询","fields":[{"key":"%s","label":"补充"}]}
                    """.formatted(key));
            assertThrows(IllegalArgumentException.class, () -> AgentSurface.ask("x", spec, null, java.util.Map.of(), false));
        }
        var spec = mapper.readTree("""
                {"title":"查询","fields":[{"key":"site","label":"场地","type":"script"}]}
                """);
        assertThrows(IllegalArgumentException.class, () -> AgentSurface.ask("x", spec, null, java.util.Map.of(), false));
    }

    @Test
    void mixedUnitsSuppressTotalsAndEvenManualChartSwitching() throws Exception {
        var turn = new AgentUiTurn(null, null, null, null, null, false);
        turn.received(mapper, List.of(Map.of("site","A","value",1,"unit","h"),
                Map.of("site","B","value",30,"unit","min")));
        var spec = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree("""
                {"title":"工时","columns":[{"label":"地点","path":"/site"},{"label":"时长","path":"/value"}],
                 "chart":"bar","sumPath":"/value","labelPath":"/site","valuePath":"/value"}
                """);
        for (String path : List.of("", "/unit", "/missing")) {
            if (!path.isEmpty()) spec.put("unitPath", path);
            var ext = mapper.valueToTree(turn.present(spec)).get("extension");
            assertFalse(ext.toString().contains("tableTotal"));
            assertFalse(ext.has("resultView"));
            assertTrue(ext.path("chartDisabled").asBoolean());
        }
    }

    @Test
    void sourceMayExplicitlyNormalizeButModelCannotAuthorizeConversion() throws Exception {
        var turn = new AgentUiTurn(null,null,null, null, null, false);
        var data = mapper.readTree("""
                {"rows":[{"name":"甲","value":1,"unit":"h"},{"name":"乙","value":30,"unit":"min"}],
                 "_measures":{"/rows/value":{"unitPath":"/unit","comparable":true,"additive":true,
                                             "unit":"min","factors":{"h":60,"min":1}}}}
                """);
        var spec = mapper.readTree("""
                {"title":"班次","itemsPath":"/rows","columns":[{"label":"班次","path":"/name"},{"label":"用时","path":"/value"}],
                 "chart":"bar","labelPath":"/name","valuePath":"/value","sumPath":"/value"}
                """);
        turn.received(mapper,data);
        var result = mapper.valueToTree(turn.present(spec)).get("extension");
        assertEquals("60",result.at("/a2ui/messages/0/createSurface/dataModel/cell0_1").asText());
        assertTrue(result.toString().contains("所示合计　90 min"));
        assertEquals("bar",result.at("/resultView/type").asText());
        ((com.fasterxml.jackson.databind.node.ObjectNode)data.path("_measures").path("/rows/value")).put("additive",false);
        turn.received(mapper,data);
        assertFalse(turn.present(spec).toString().contains("tableTotal"));
        ((com.fasterxml.jackson.databind.node.ObjectNode)data.path("_measures").path("/rows/value").path("factors")).remove("h");
        turn.received(mapper,data);
        assertTrue(mapper.valueToTree(turn.present(spec)).at("/extension/chartDisabled").asBoolean());
    }

    @Test
    void viewNegotiationAndLifecycleRequireNoEngineLibrary() throws Exception {
        var turn = new AgentUiTurn(null,null,null,List.of("local.schedule","https://invalid/"),"surfaceA", false);
        var spec = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree("""
                {"title":"排班","columns":[{"label":"人员","path":"/name"}],"view":"component","componentKey":"local.schedule"}
                """);
        var data = mapper.createArrayNode();
        for (int i=0; i<48; i++) data.addObject().put("name", "班次"+i);
        turn.received(mapper,data);
        assertThrows(IllegalArgumentException.class, () -> turn.present(spec));
        spec.put("paged",true);
        var ext = mapper.valueToTree(turn.present(spec)).path("extension");
        assertEquals("local.schedule",ext.at("/resultView/key").textValue());
        assertEquals("surfaceA",ext.at("/surfaceDelta/messages/0/updateDataModel/surfaceId").textValue());
        assertEquals(ext.at("/a2ui/messages/0/createSurface/components"),ext.at("/surfaceDelta/messages/1/updateComponents/components"));
        assertEquals("班次47",ext.at("/a2ui/messages/0/createSurface/dataModel/cell47_0").textValue());
        spec.put("componentKey","local.unknown");
        assertFalse(mapper.valueToTree(turn.present(spec)).path("extension").has("resultView"));
        spec.put("view","document");
        assertEquals("document",mapper.valueToTree(turn.present(spec)).at("/extension/resultView/type").textValue());
        assertEquals("surfaceA",mapper.valueToTree(SurfaceLifecycle.close("surfaceA")).at("/messages/0/deleteSurface/surfaceId").textValue());
        assertEquals(null,InteractiveRead.pin(new InteractiveRead.Candidate("CAPABILITY","lookup","1",true,true,true,1)));
        assertEquals(null,InteractiveRead.pin(new InteractiveRead.Candidate("WORKFLOW","lookup","1",true,true,false,0)));
    }
    @Test
    void nestedDeviceQueryKeepsScopeAndBothDatesAndRejectsForgedScope() throws Exception {
        var spec = mapper.readTree("""
              {"title":"设备与日期","labelPath":"/label","valuePath":"/id","valueKey":"query.device",
               "arguments":{"query":{"org":"west"}},"fields":[{"key":"query.start","label":"开始"},
               {"key":"query.end","label":"结束"}]}
              """);
        var input = AgentSurface.ask("device",spec,mapper.readTree("""
              [{"id":4,"label":"设备甲"},{"id":7,"label":"设备乙"}]
              """), java.util.Map.of(), false);
        var date = Map.of("type","string","format","date");
        var schema = Map.<String,Object>of("properties", Map.of("query",Map.of("type","object",
                "required",List.of("device","org","start","end"),
                "properties",Map.of("org", Map.of("type","string"),"device", Map.of("type","integer"),
                        "start",date,"end",date))));
        ReadArguments.bind(input.binding(),spec,schema,"CAPABILITY");
        var ref = ((Map<?,?>)input.binding().get("choices")).keySet().iterator().next();
        var values = new java.util.LinkedHashMap<String,Object>(Map.of("choiceRef",ref,"slot0","2026-12-01","slot1","2026-12-31"));
        assertEquals(Map.of("query",Map.of("org","west","device",4,"start","2026-12-01","end","2026-12-31")),
                ReadArguments.resolve(input.binding(),values,"CAPABILITY"));
        values.put("org","other");
        assertThrows(IllegalArgumentException.class, () -> ReadArguments.resolve(input.binding(),values,"CAPABILITY"));
    }

    @Test
    void aSingleObjectCanBePrintedAsADocumentAndUnknownDimensionsNeverMix() throws Exception {
        var turn = new AgentUiTurn(null,null,null, null, null, false);
        var spec = mapper.readTree("""
                {"title":"单据","view":"document","columns":[{"label":"数值","path":"/value"}],"sumPath":"/value"}
                """);
        turn.received(mapper, Map.of("value",12));
        assertEquals("12",mapper.valueToTree(turn.present(spec)).at("/extension/a2ui/messages/0/createSurface/dataModel/cell0_0").asText());
        for (String field : List.of("currency","uom","unknownDimension")) {
            turn.received(mapper,List.of(Map.of("value",12,field,"USD"),Map.of("value",30,field,"EUR")));
            var ext = mapper.valueToTree(turn.present(spec)).path("extension");
            assertFalse(ext.toString().contains("tableTotal"));
            assertTrue(ext.path("chartDisabled").asBoolean());
        }
    }

    @Test
    void mixedSelectionRequiresADeclaredAdditionalInputOnThePublishedTarget() throws Exception {
        var spec = mapper.readTree("""
                {"title":"选择","labelPath":"/label","valuePath":"/ref","valueKey":"resource",
                 "fields":[{"key":"name","label":"名称"}]}
                """);
        var rows = mapper.readTree("""
                [{"label":"A","ref":1},{"label":"B","ref":2}]
                """);
        var binding = AgentSurface.ask("card",spec,rows, java.util.Map.of(), false).binding();
        assertThrows(IllegalArgumentException.class, () -> ReadArguments.bind(binding,spec,Map.of(),"WORKFLOW"));
        var schema = Map.<String,Object>of("properties",Map.of("resource",Map.of("type","integer")));
        assertThrows(IllegalArgumentException.class, () -> ReadArguments.bind(binding,spec,schema,"WORKFLOW"));
        var simple = spec.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode)simple).remove("fields");
        var choice = AgentSurface.ask("card",simple,rows, java.util.Map.of(), false).binding();
        assertThrows(IllegalArgumentException.class, () -> ReadArguments.bind(choice,simple,
                Map.of("additionalProperties",false), "WORKFLOW"));
        ReadArguments.bind(choice,simple,schema,"WORKFLOW");
        var ref = ((Map<?,?>)choice.get("choices")).keySet().iterator().next();
        assertEquals(Map.of("resource",1),ReadArguments.resolve(choice,Map.of("choiceRef",ref),"WORKFLOW"));
    }

}
