package com.enterprise.ai.reach.sdk.graph;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReachVarsTest {

    @Test
    void formatsAndTrimsInputReference() {
        assertEquals("params.x", ReachVars.params(" x "));
    }

    @Test
    void formatsAndTrimsVariableReference() {
        assertEquals("var.x", ReachVars.varPath(" x "));
    }

    @Test
    void formatsAndTrimsNodeOutputReference() {
        assertEquals("nodeOutput.n1", ReachVars.nodeOutputPath(" n1 "));
    }

    @Test
    void rejectsNullEmptyAndBlankReferenceNamesWithContext() {
        String[] invalidValues = {null, "", "   "};
        for (String invalid : invalidValues) {
            IllegalArgumentException inputException = assertThrows(
                    IllegalArgumentException.class, () -> ReachVars.params(invalid));
            assertTrue(inputException.getMessage().contains("param name"));

            IllegalArgumentException variableException = assertThrows(
                    IllegalArgumentException.class, () -> ReachVars.varPath(invalid));
            assertTrue(variableException.getMessage().contains("variable path"));

            IllegalArgumentException nodeException = assertThrows(
                    IllegalArgumentException.class, () -> ReachVars.nodeOutputPath(invalid));
            assertTrue(nodeException.getMessage().contains("node id"));
        }
    }

    @Test
    void wrapsOnlyExplicitTemplateExpressions() {
        assertEquals("{{ nodeOutput.n1.total }}", ReachVars.expr(ReachVars.nodeOutputPath("n1", "total")));
        assertThrows(IllegalArgumentException.class, () -> ReachVars.expr(" "));
    }
}
