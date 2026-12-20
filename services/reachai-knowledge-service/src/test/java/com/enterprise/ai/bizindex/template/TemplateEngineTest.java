package com.enterprise.ai.bizindex.template;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TemplateEngineTest {
    private final TemplateEngine engine = new TemplateEngine();

    @Test
    void keepsDefaultAndReplacementValuesLiteral() {
        var values = java.util.Map.of("name", "$1\\ok", "blank", " ");
        assertEquals("A$1\\ok/B/C/", engine.render("A{name}/{blank|B}/{missing|C}/{missing}", values));
        assertTrue(engine.validate("{name}"));
        assertTrue(engine.validate("{missing|}"));
    }

    @Test
    void preservesAnUnterminatedDefault() {
        String unfinished = "{value|".repeat(4000);
        assertFalse(engine.validate(unfinished));
        assertEquals("ok" + unfinished, engine.render("{name}" + unfinished, java.util.Map.of("name", "ok")));
    }
}
