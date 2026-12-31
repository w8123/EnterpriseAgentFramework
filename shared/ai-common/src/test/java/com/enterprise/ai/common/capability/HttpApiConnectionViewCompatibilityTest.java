package com.enterprise.ai.common.capability;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HttpApiConnectionViewCompatibilityTest {
    @Test void unconfiguredConnectionDoesNotGrantRepairPermissionImplicitly() {
        var view = new HttpApiConsoleContracts.ConnectionView("ref", 7L, "fixture", "dev", null,
                "NONE", null, null, null, null, "UNCONFIGURED", null, null, null,
                false, null, false, false, null, null);
        assertFalse(view.configurationAllowed());
        assertFalse(view.overrideActive());
        assertNull(view.connectionSource());
    }

    @Test void repairPermissionIsAnExplicitWireFactIndependentOfInvocationStatus() throws Exception {
        var repairable = new HttpApiConsoleContracts.ConnectionView("ref", 7L, "fixture", "dev", "http://old.invalid",
                "NONE", null, null, null, 1L, "BLOCKED", "invalid saved origin", null, null, true,
                HttpApiConsoleContracts.ConnectionView.SOURCE_OVERRIDE, false, true, 1L, null);
        var json = new ObjectMapper();
        var wire = json.valueToTree(repairable);
        assertTrue(wire.path("configurationAllowed").asBoolean()); assertEquals("BLOCKED", wire.path("status").asText());
        assertEquals(repairable, json.treeToValue(wire, HttpApiConsoleContracts.ConnectionView.class));
    }
}
