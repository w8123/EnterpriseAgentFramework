package com.enterprise.ai.control.memory;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PersonalMemoryKnowledgeQueryModeTest {

    @Test
    void defaultsToOffWhenUnsetOrBlank() {
        assertEquals(PersonalMemoryKnowledgeQueryMode.OFF, PersonalMemoryKnowledgeQueryMode.parse(null));
        assertEquals(PersonalMemoryKnowledgeQueryMode.OFF, PersonalMemoryKnowledgeQueryMode.parse(""));
        assertEquals(PersonalMemoryKnowledgeQueryMode.OFF, PersonalMemoryKnowledgeQueryMode.parse("   "));
    }

    @Test
    void supportsExplicitModesIgnoringCaseAndSurroundingWhitespace() {
        assertEquals(PersonalMemoryKnowledgeQueryMode.OFF,
                PersonalMemoryKnowledgeQueryMode.parse("OFF"));
        assertEquals(PersonalMemoryKnowledgeQueryMode.SHADOW,
                PersonalMemoryKnowledgeQueryMode.parse(" Shadow "));
        assertEquals(PersonalMemoryKnowledgeQueryMode.ACTIVE,
                PersonalMemoryKnowledgeQueryMode.parse("active"));
    }

    @Test
    void onlyActiveQueriesAffectRanking() {
        assertFalse(PersonalMemoryKnowledgeQueryMode.OFF.queriesKnowledge());
        assertFalse(PersonalMemoryKnowledgeQueryMode.OFF.affectsRanking());
        assertTrue(PersonalMemoryKnowledgeQueryMode.SHADOW.queriesKnowledge());
        assertFalse(PersonalMemoryKnowledgeQueryMode.SHADOW.affectsRanking());
        assertTrue(PersonalMemoryKnowledgeQueryMode.ACTIVE.queriesKnowledge());
        assertTrue(PersonalMemoryKnowledgeQueryMode.ACTIVE.affectsRanking());
    }

    @Test
    void rejectsBooleanValues() {
        for (String value : new String[]{"true", "false", " TRUE ", " FALSE "}) {
            assertThrows(IllegalArgumentException.class, () -> PersonalMemoryKnowledgeQueryMode.parse(value));
        }
    }

    @Test
    void rejectsUnknownModeInsteadOfSilentlyChangingProductionBehavior() {
        assertThrows(IllegalArgumentException.class,
                () -> PersonalMemoryKnowledgeQueryMode.parse("experimental"));
    }
}
