package com.enterprise.ai.runtime.execution.interaction;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.LinkedHashMap;
import java.util.Map;

import static com.enterprise.ai.runtime.execution.interaction.ReadValidationException.Rule.*;
import static org.junit.jupiter.api.Assertions.*;

class ReadValidationTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test void fixedInputsRemainStrictAndValuesStayOutOfMessages() {
        Map<String,Object> schema = Map.of("properties", Map.of("start",
                Map.of("type","string","format","date")));
        for (var input : Map.of("private\nvalue", CONTROL_CHARACTER,
                "not-a-date", INPUT_RANGE, "x".repeat(501), TEXT_LIMIT).entrySet()) {
            var spec = mapper.valueToTree(Map.of("arguments",Map.of("start", input.getKey())));
            var failure = assertThrows(ReadValidationException.class,
                    () -> ReadArguments.bind(new LinkedHashMap<>(), spec, schema, "CAPABILITY"));
            assertEquals(input.getValue(), failure.rule());
            assertEquals(input.getValue().name(), failure.getMessage());
        }
    }

    @Test void counterExemptionIsUnavailableForSelectionsOrNestedSecrets() {
        for (String path : java.util.List.of("/totalTokens", "/tokenCount", "/credentials/tokenCount",
                "/tokenCount/child", "/refreshToken", "/api_key")) {
            var spec = mapper.valueToTree(Map.of("valuePath", path));
            var failure = assertThrows(ReadValidationException.class, () -> ReadPaths.pointer(spec,"valuePath"));
            assertEquals(RESTRICTED_FIELD, failure.rule());
        }
        var binding = Map.of("choices", Map.of("expected", 5), "valueKey","item");
        var bad = assertThrows(ReadValidationException.class, () ->
                ReadArguments.resolve(binding, Map.of("choiceRef","other"), "CAPABILITY"));
        assertEquals(INVALID_SELECTION, bad.rule());
    }
}
