package com.enterprise.ai.runtime.interaction.a2ui;

import com.enterprise.ai.runtime.execution.interaction.ReadValidationException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReadPresentationTest {
    final ObjectMapper mapper = new ObjectMapper();
    final AgentUiTurn ui = new AgentUiTurn(null, null, null, null, null, false);
    final String rows = """
            [{"name":"A","count":1},{"name":"B","count":2}]
            """;

    private ObjectNode spec() throws Exception {
        return (ObjectNode) mapper.readTree("""
            {"itemsPath":"/rows","title":"详情","columns":[{"label":"名称","path":"/name"},
            {"label":"数量","path":"/count"}],"chart":"bar","labelPath":"/name","valuePath":"/count","sumPath":"/count"}
            """);
    }

    @Test void onlyVerifiedMeasurementLimitsAllowDetailFallback() throws Exception {
        var spec = spec();
        ui.received(mapper, "{\"rows\":" + rows + "}");
        assertFalse(ui.present(spec).toString().contains("tableTotal"));
        assertEquals(PresentationLimit.MEASURE, ui.limitation(spec, true, true));
        assertEquals(PresentationLimit.COMPARISON, ui.limitation(spec, true, false));
        assertNull(ui.limitation(spec.deepCopy().put("sumPath","/hidden"), true, true));
        assertNull(ui.limitation(spec.deepCopy().put("labelPath","/other"), true, true));
        assertNull(ui.limitation(spec.deepCopy().put("unitPath","/bogus"), true, true));
        ui.received(mapper, """
                {"rows":[{"name":"A","count":1,"unit":"g"},{"name":"B","count":2,"unit":"kg"}]}
                """);
        assertEquals(PresentationLimit.MEASURE, ui.limitation(spec, true, true));
        ui.received(mapper, """
                {"rows":[{"name":"A","count":1}]}
                """);
        assertEquals(PresentationLimit.SINGLE_ROW, ui.limitation(spec, true, true));
        assertNull(ui.limitation(spec.put("sumPath","/wrong"), true, true));
    }

    @Test void explicitResultContractCanAuthorizeAnOtherwiseUnitlessMeasure() throws Exception {
        String body = "{\"rows\":" + rows + ",\"_measures\":{\"/rows/count\":{\"comparable\":true,\"additive\":true}}}";
        ui.received(mapper, body);
        assertTrue(ui.present(spec()).toString().contains("tableTotal"));
        assertNull(ui.limitation(spec(), true, true));
        ui.received(mapper, body.replace("\"B\"","\"A\""));
        assertEquals(PresentationLimit.DUPLICATE_LABEL, ui.limitation(spec(), true, true));
        assertFalse(ui.present(spec()).toString().contains("resultView"));
    }

    @Test void normalizesOnlyDisplayAndRejectsOtherControlsWithSafeColumnIndex() throws Exception {
        var note = "line1\nline2\t" + "a".repeat(157) + "🌳" + "x".repeat(25);
        var data = mapper.createObjectNode();
        data.putArray("rows").addObject().put("name",note).put("count",1);
        ui.received(mapper, data);
        String rendered = ui.present(spec()).toString();
        assertTrue(rendered.contains("line1 line2 "));
        assertTrue(rendered.contains("已截断"));
        assertEquals(note, data.at("/rows/0/name").textValue());
        ((ObjectNode)data.at("/rows/0")).put("count","private\u0007text");
        ui.received(mapper, data);
        var invalid = assertThrows(ReadValidationException.class, () -> ui.present(spec()));
        assertEquals(ReadValidationException.Rule.CONTROL_CHARACTER, invalid.rule());
        assertEquals(1, invalid.column());
        assertFalse(invalid.getMessage().contains("private"));
    }

    @Test void counterExceptionsAreNumericOnlyAndDoNotExposeCredentials() throws Exception {
        for (String name : java.util.List.of("totalTokens","tokenCount","input_tokens")) {
            var spec = spec();
            ((ObjectNode)spec.at("/columns/1")).put("path","/" + name).put("label",name);
            ui.received(mapper, "{\"rows\":" + rows.replace("count",name) + "}");
            assertTrue(ui.projections().toString().contains("/" + name));
            assertDoesNotThrow(() -> ui.present(spec));
            ui.received(mapper, "{\"rows\":" + rows.replace("count",name).replace(":2",":\"private\"") + "}");
            assertFalse(ui.projections().toString().contains("/" + name));
            assertThrows(ReadValidationException.class, () -> ui.present(spec));
        }
        ui.received(mapper, "{\"rows\":" + rows.replace("count","accessToken") + "}");
        assertFalse(ui.projections().toString().contains("accessToken"));
        var spec = spec();
        ((ObjectNode)spec.at("/columns/1")).put("path","/accessToken");
        assertThrows(ReadValidationException.class, () -> ui.present(spec));
    }
}
