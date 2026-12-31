package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.mcp.domain.McpDomainException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class McpPlatformToolSupportTest {
    @Test void rejectsOutOfRangeOrFractionalVersionsAndDepths() {
        assertNull(optionalInt(Map.of(), "version", Integer.MAX_VALUE));
        assertEquals(Integer.MAX_VALUE, requiredInt(Map.of("version", Integer.MAX_VALUE), "version"));
        assertEquals(6, optionalInt(Map.of("maxDepth", 6), "maxDepth", 6));
        assertThrows(McpDomainException.class, () -> optionalInt(Map.of("maxDepth", 7), "maxDepth", 6));
        for (var version : List.of(0, -1, 1.5, "1", 4294967297L, BigInteger.ONE.shiftLeft(64).add(BigInteger.ONE))) {
            var args = Map.<String, Object>of("version", version);
            assertThrows(McpDomainException.class, () -> requiredInt(args, "version"));
            assertThrows(McpDomainException.class, () -> optionalInt(args, "version", Integer.MAX_VALUE));
        }
    }

    @Test void allIdListsUseTheSamePositiveLongContract() {
        for (int max : List.of(50, 500)) {
            assertEquals(List.of(), longList(Map.of(), "ids", max));
            assertEquals(List.of(1L, Long.MAX_VALUE), longList(Map.of("ids", List.of(1, Long.MAX_VALUE)), "ids", max));
            for (Object invalid : Arrays.asList(0, -1, "12", null, 12.5, BigInteger.ONE.shiftLeft(64).add(BigInteger.ONE))) {
                assertThrows(McpDomainException.class, () -> longList(Map.of("ids", Arrays.asList(1, invalid)), "ids", max));
            }
            assertThrows(McpDomainException.class, () -> longList(Map.of("ids", java.util.Collections.nCopies(max + 1, 1)), "ids", max));
        }
    }

    @Test void fieldSpecificTextBoundsLeaveShortIdentifiersAlone() {
        for (int limit : List.of(2000, 8000)) {
            String body = "字".repeat(limit);
            assertEquals(body, requiredText(Map.of("body", body), "body", limit));
            assertThrows(McpDomainException.class, () -> optionalText(Map.of("body", body + "字"), "body", limit));
            assertThrows(McpDomainException.class, () -> requiredText(Map.of("id", body), "id"));
        }
    }

    @Test void workflowOperationsAndFieldsAreThePublishedOnes() {
        var json = new ObjectMapper();
        var schema = json.valueToTree(patchProperties()).at("/operations/items/properties");
        assertEquals(json.valueToTree(PATCH_FIELDS), schema);
        assertEquals(json.valueToTree(PATCH_OPERATIONS), schema.at("/op/enum"));
        assertTrue(PATCH_OPERATIONS.contains("SET_INPUT_SCHEMA"));
        assertFalse(PATCH_OPERATIONS.contains("REPLACE_GRAPH"));
    }
}
