package com.enterprise.ai.reach.sdk.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.util.function.Supplier;

/** Application-to-Agent calls through the published Agent's A2A host and trust profile. */
public final class ReachAiPublishedAgent {
    private final PublicationHttp http;

    public ReachAiPublishedAgent(URI publicationBaseUrl, Supplier<String> apiKey) {
        this.http = new PublicationHttp(publicationBaseUrl, "X-ReachAI-A2A-Key", apiKey);
    }

    /** Submits a message and returns its task. Persist the message ID before sending. */
    public JsonNode send(String messageId, String text) throws IOException {
        return send(messageId, text, null);
    }

    public JsonNode send(String messageId, String text, String contextId) throws IOException {
        if (messageId == null || messageId.trim().isEmpty() || text == null || text.trim().isEmpty()) {
            throw new IllegalArgumentException("messageId and text are required");
        }
        ObjectNode request = PublicationHttp.JSON.createObjectNode();
        ObjectNode message = request.putObject("message").put("role", "ROLE_USER").put("messageId", messageId);
        if (contextId != null) message.put("contextId", contextId);
        message.putArray("parts").addObject().put("text", text).put("mediaType", "text/plain");
        request.putObject("configuration").put("returnImmediately", true);
        JsonNode task = http.request("a2a/v1/message:send", "A2A-Version", "1.0", "application/json", request).path("task");
        return requireTask(task);
    }

    public JsonNode getTask(String taskId) throws IOException {
        if (taskId == null || taskId.trim().isEmpty() || ".".equals(taskId) || "..".equals(taskId)) {
            throw new IllegalArgumentException("taskId is required");
        }
        String path = "a2a/v1/tasks/" + URLEncoder.encode(taskId, "UTF-8").replace("+", "%20");
        return requireTask(http.request(path, "A2A-Version", "1.0", "application/json", null));
    }

    private static JsonNode requireTask(JsonNode task) throws IOException {
        if (!task.path("id").isTextual() || !task.path("status").isObject()) throw new IOException("Missing ReachAI Agent task");
        return task;
    }
}
