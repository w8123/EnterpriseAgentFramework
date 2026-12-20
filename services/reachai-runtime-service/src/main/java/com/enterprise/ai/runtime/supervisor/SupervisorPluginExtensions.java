package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient.AgentPlugin;
import com.enterprise.ai.runtime.sandbox.PluginToolExecutionPort;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Turn-scoped, explicitly bound pure tools and literal event tags. No ambient page or business identity. */
final class SupervisorPluginExtensions {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final SupervisorRunState state;
    private final RuntimeControlCatalogClient catalog;
    private final PluginToolExecutionPort runner;
    private final List<AgentPlugin> bound;
    private final AtomicInteger calls = new AtomicInteger();
    private final List<String> tags = new ArrayList<>();
    private int unavailable;

    private SupervisorPluginExtensions(SupervisorRunState state, RuntimeControlCatalogClient catalog,
                                       PluginToolExecutionPort runner, JsonNode refs) {
        this.state = state;
        this.catalog = catalog;
        this.runner = runner;
        bound = resolve(refs);
        unavailable = refs.size() - bound.size();
    }

    static SupervisorPluginExtensions open(SupervisorRunState state, RuntimeControlCatalogClient catalog,
                                           PluginToolExecutionPort runner) {
        String raw = state.request.config().getConfigJson();
        if (raw == null || !raw.contains("pluginBindings")) return null;
        try {
            JsonNode refs = JSON.readTree(raw).path("pluginBindings");
            if (!refs.isArray() || refs.isEmpty() || refs.size() > 12) return null;
            return new SupervisorPluginExtensions(state, catalog, runner, refs);
        } catch (IOException ignored) {
            return null;
        }
    }

    private List<AgentPlugin> resolve(JsonNode refs) {
        try {
            List<AgentPlugin> found = catalog.resolveAgentPlugins(refs);
            if (found == null || found.size() > refs.size()) return List.of();
            List<AgentPlugin> verified = new ArrayList<>();
            for (var plugin : found) {
                var expected = JSON.valueToTree(reference(plugin));
                for (JsonNode ref : refs) {
                    if (ref.equals(expected)) {
                        verified.add(plugin);
                        break;
                    }
                }
            }
            return List.copyOf(verified);
        } catch (RuntimeException unavailable) {
            return List.of();
        }
    }

    private Map<String, String> reference(AgentPlugin item) {
        return Map.of("pluginId", item.pluginId(), "extensionId", item.extensionId(),
                "version", item.version(), "sha256", item.sha256());
    }

    void register(Predicate<String> allowed, Set<String> registered, Consumer<AgentTool> register) {
        for (var item : bound) {
            if (!"agentTool".equals(item.kind())) continue;
            String name = item.definition().path("name").asText();
            if (runner == null || !name.matches("plugin_[a-z][a-z0-9_]{0,55}") || registered.contains(name)) {
                unavailable++;
                continue;
            }
            if (!allowed.test(name)) continue;
            var properties = new LinkedHashMap<String, Object>();
            item.tool().path("example").properties().forEach(field -> {
                var value = field.getValue();
                properties.put(field.getKey(), Map.of("type", value.isBoolean() ? "boolean" : value.isNumber() ? "number" : "string"));
            });
            register.accept(new AgentTool() {
                @Override public String getName() { return name; }
                @Override public String getDescription() { return item.definition().path("description").asText(); }
                @Override public Map<String, Object> getParameters() {
                    return Map.of("type", "object", "properties", properties,
                            "required", List.copyOf(properties.keySet()), "additionalProperties", false);
                }
                @Override public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
                    return Mono.fromCallable(() -> invoke(item, name, param.getInput())).subscribeOn(Schedulers.boundedElastic());
                }
            });
        }
    }

    private ToolResultBlock invoke(AgentPlugin item, String name, Map<String, Object> args) {
        state.request.cancellation().throwIfCancelled();
        state.deadline.remaining();
        if (state.unconfirmedOutcomeCode != null || state.confirmationPending()) {
            return ToolResultBlock.error("当前操作尚未确认，不能继续调用插件");
        }
        int call = calls.incrementAndGet();
        if (call > 8) {
            calls.decrementAndGet();
            return ToolResultBlock.error("本轮插件计算次数已达上限");
        }
        boolean success = false;
        long start = System.nanoTime();
        try {
            var inputs = JSON.valueToTree(args == null ? Map.of() : args);
            var example = item.tool().path("example");
            if (inputs.size() != example.size() || example.properties().stream().anyMatch(field ->
                    field.getValue().getNodeType() != inputs.path(field.getKey()).getNodeType())) {
                return ToolResultBlock.error("插件参数名或类型不符合声明");
            }
            if (!resolve(JSON.valueToTree(List.of(reference(item)))).contains(item)) {
                return ToolResultBlock.error("插件已停用、发生变更或暂不可用");
            }
            state.request.cancellation().throwIfCancelled();
            state.deadline.remaining();
            var payload = JSON.createObjectNode();
            payload.set("inputs", inputs);
            payload.set("code", item.tool().get("code"));
            payload.set("output", item.tool().get("output"));
            String result = JSON.valueToTree(runner.run(payload)).toString();
            state.request.cancellation().throwIfCancelled();
            state.deadline.remaining();
            success = true;
            return ToolResultBlock.text(result);
        } catch (RuntimeException error) {
            state.request.cancellation().throwIfCancelled();
            state.deadline.remaining();
            return ToolResultBlock.error("插件计算失败，请核对参数和插件版本");
        } finally {
            state.adapter.traceService.plugin(state, "PLUGIN_TOOL", name, reference(item), success,
                    (System.nanoTime() - start) / 1_000_000);
        }
    }

    void onMessage(String event, String text) {
        if (text == null || text.isBlank()) return;
        var candidates = bound.stream().filter(item -> "messageEvent".equals(item.kind())
                && event.equals(item.definition().path("on").asText())).toList();
        if (candidates.isEmpty()) return;
        if ("message.completed".equals(event)) {
            var current = resolve(JSON.valueToTree(candidates.stream().map(this::reference).toList()));
            candidates = candidates.stream().filter(current::contains).toList();
        }
        for (var item : candidates) {
            for (var word : item.definition().path("containsAny")) {
                if (!text.contains(word.asText())) continue;
                String tag = item.definition().path("tag").asText();
                tags.add(tag);
                var info = new LinkedHashMap<>(reference(item));
                info.put("event", event);
                info.put("tag", tag);
                state.adapter.traceService.plugin(state, "PLUGIN_EVENT", tag, info, true, 0);
                break;
            }
        }
    }

    int calls() { return calls.get(); }

    void writeMetadata(Map<String, Object> output) {
        output.put("pluginUnavailableCount", unavailable);
        output.put("pluginToolCallCount", calls());
        output.put("pluginEventCount", tags.size());
        output.put("pluginEventTags", List.copyOf(tags));
    }
}
