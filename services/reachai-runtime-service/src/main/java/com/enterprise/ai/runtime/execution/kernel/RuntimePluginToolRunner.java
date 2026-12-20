package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.runtime.sandbox.SandboxAdminException;
import com.enterprise.ai.runtime.sandbox.PluginToolExecutionPort;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Validate both sides of the plugin process boundary. Only draft authors receive bounded console logs. */
@Component
public final class RuntimePluginToolRunner implements PluginToolExecutionPort {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Override
    public Map<String, JsonNode> run(JsonNode payload) {
        return execute(payload, false);
    }

    @Override
    public Map<String, JsonNode> debug(JsonNode payload) {
        return execute(payload, true);
    }

    private Map<String, JsonNode> execute(JsonNode payload, boolean debug) {
        if (payload == null || !payload.isObject() || payload.size() != 3
                || !payload.path("inputs").isObject() || !payload.path("code").isTextual()
                || payload.get("code").textValue().length() > 12000 || !payload.path("output").isTextual()) {
            throw SandboxAdminException.badRequest("工具试运行参数无效");
        }
        JsonNode inputs = payload.get("inputs");
        String json = inputs.toString();
        if (inputs.size() > 24 || json.getBytes(StandardCharsets.UTF_8).length > 8192) {
            throw SandboxAdminException.badRequest("工具输入过大");
        }
        for (JsonNode value : inputs) {
            if (!(value.isTextual() || value.isBoolean() || value.isNumber() && Double.isFinite(value.doubleValue()))) {
                throw SandboxAdminException.badRequest("工具输入类型无效");
            }
        }
        String output = payload.get("output").textValue();
        long started = System.nanoTime();
        try {
            JsonNode envelope = JSON.readTree(PluginWorkerProcess.run(payload.get("code").textValue(), json, 1000));
            JsonNode object = envelope.path("result");
            JsonNode result = object.path("result");
            boolean valid = switch (output) {
                case "boolean" -> result.isBoolean();
                case "number" -> result.isNumber() && Double.isFinite(result.doubleValue());
                case "string" -> result.isTextual() && result.textValue().length() <= 8192;
                default -> false;
            };
            if (!valid || object.size() != 1) {
                throw SandboxAdminException.badRequest("main(inputs) 须返回仅含 result 的对象，值须符合声明的类型和长度");
            }
            if (!debug) return Map.of("result", result);
            var logs = JSON.createArrayNode();
            for (var line : envelope.path("logs")) {
                if (logs.size() >= 50) break;
                if (line.isTextual() && line.textValue().length() <= 510) logs.add(line);
            }
            return Map.of("result", result, "logs", logs, "runtime", JSON.valueToTree("PROCESS"),
                    "elapsedMs", JSON.valueToTree((System.nanoTime() - started) / 1_000_000));
        } catch (RuntimeCodeSandbox.CodeFailure ex) {
            if ("PLUGIN_WORKER_BUSY".equals(ex.code())) throw SandboxAdminException.conflict(ex.getMessage());
            if ("PLUGIN_WORKER_UNAVAILABLE".equals(ex.code())) throw SandboxAdminException.unavailable(ex.getMessage());
            throw SandboxAdminException.badRequest(ex.getMessage());
        } catch (IOException ex) {
            throw SandboxAdminException.badRequest("无法解析工具输出");
        }
    }
}
