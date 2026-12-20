package com.enterprise.ai.runtime.sandbox;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;

/** Shared pure computation contract for approved tools in the console and Agent runtime. */
public interface PluginToolExecutionPort {
    Map<String, JsonNode> run(JsonNode payload);
    Map<String, JsonNode> debug(JsonNode payload);
}
