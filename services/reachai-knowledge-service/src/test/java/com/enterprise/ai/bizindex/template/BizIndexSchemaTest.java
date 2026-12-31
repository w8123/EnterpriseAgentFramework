package com.enterprise.ai.bizindex.template;

import com.enterprise.ai.bizindex.domain.dto.BizSearchRequest;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BizIndexSchemaTest {
    private static final String FIELDS = """
            {"fields":[
              {"name":"title","type":"string","semantic":true,"required":true},
              {"name":"cost","type":"number","filterable":true},
              {"name":"day","type":"date","filterable":true},
              {"name":"valid","type":"boolean","filterable":true}
            ]}
            """;

    @Test
    void strictlyValidatesTemplatesDefinitionsAndCanonicalizesDefaultWeights() {
        for (String bad : List.of(FIELDS.replace("\"cost\"", "\"TITLE\""),
                FIELDS.replace("\"cost\"", "\"a.b\""),
                FIELDS.replace("\"number\"", "\"number\",\"semantic\":true"),
                FIELDS.replace("\"title\"", "\"title\",\"weight\":0"),
                FIELDS.replace("\"title\"", "\"title\",\"weight\":1000"),
                FIELDS.replace("\"title\"", "\"title\",\"weight\":1.00001"),
                FIELDS.replace("\"title\"", "\"title\",\"unknown\":true"),
                FIELDS.replace("\"required\":true", "\"required\":\"true\""),
                FIELDS.replace("\"title\"", "\"title\",\"name\":\"other\""),
                "[]", "{}", FIELDS + "{}")) {
            assertThrows(IllegalArgumentException.class, () -> BizSchema.parse(bad, "{title}"), bad);
        }
        for (String malformed : List.of("{title}{", "{{title}", "{title}}", "{title|x{title}}", "{cost}", "{unknown}")) {
            assertThrows(IllegalArgumentException.class, () -> BizSchema.parse(FIELDS, malformed), malformed);
        }
        BizSchema schema = BizSchema.parse(FIELDS, null);
        assertEquals(schema.canonical(), BizSchema.parse(schema.canonical(), schema.template()).canonical());
        assertEquals("title：中文", schema.render(schema.normalize(Map.of("title", "中文", "cost", 999))));
    }

    @Test
    void enforcesPrimitiveTypesBoundedDecimalsAndDatesWithoutLeakingInput() {
        BizSchema schema = BizSchema.parse(FIELDS, "{title}");
        for (String bad : List.of("{\"title\":\"\"}", "{\"title\":12}", "{\"title\":\"x\",\"extra\":true}",
                "{\"title\":\"x\",\"day\":\"2026-02-29\"}", "{\"title\":\"x\",\"cost\":0.0000000000001}",
                "{\"title\":\"x\",\"valid\":\"true\"}", "{\"title\":\"x\",\"cost\":1e32}")) {
            assertThrows(IllegalArgumentException.class, () -> schema.normalize(BizSchema.values(bad)), bad);
        }
        var node = BizSchema.request("""
                {"bizId":"42","revision":5,"fields":{"title":"中文","cost":1234567890123456789.123456789012}}
                """.getBytes(StandardCharsets.UTF_8), JsonNode.class);
        var values = schema.normalize(BizSchema.read(node).getFields());
        assertEquals(new BigDecimal("1234567890123456789.123456789012"), values.get("cost"));
        assertThrows(IllegalArgumentException.class,
                () -> BizSchema.request("{\"topK\":1.5}".getBytes(StandardCharsets.UTF_8), BizSearchRequest.class));
    }
}
