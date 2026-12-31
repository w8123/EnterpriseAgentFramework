package com.enterprise.ai.runtime.planner.provider;

import com.enterprise.ai.runtime.planner.ReadPlanner;
import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class PlannerGenerationTest {
    @Test void inheritsByDefaultAndClampsEachRequestToRemainingOutput() {
        var defaults = PlannerGeneration.from(Map.of()).options(new ReadPlanner.Budget(ReadPlanner.Step.DISCOVERY, 9999));
        assertEquals(Map.of("max_tokens", 1024, "response_format", Map.of("type","json_object")), defaults);
        var options = PlannerGeneration.from(Map.of("presentation-tokens", "360", "response-format","prompt",
                "token-parameter","max_completion_tokens", "thinking","off"));
        assertEquals(Map.of("max_completion_tokens", 360, "enable_thinking", false),
                options.options(new ReadPlanner.Budget(ReadPlanner.Step.PRESENTATION, 1000)));
        assertEquals(25, options.options(new ReadPlanner.Budget(ReadPlanner.Step.SELECTION, 25)).get("max_completion_tokens"));
        assertThrows(IllegalArgumentException.class, () -> PlannerGeneration.from(Map.of("selection-tokens", "0")));
        assertThrows(IllegalArgumentException.class,
                () -> PlannerGeneration.from(Map.of("thinking","off","reasoning-effort","low")));
        assertThrows(IllegalArgumentException.class, () -> PlannerGeneration.from(Map.of("api-key","x")));
    }
}
