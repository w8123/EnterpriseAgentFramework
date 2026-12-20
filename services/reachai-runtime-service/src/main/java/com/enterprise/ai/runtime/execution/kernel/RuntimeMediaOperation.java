package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.client.model.RuntimeMediaClient;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;

import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Executes the typed operations of a model node without forwarding chat prompts or provider
 * credentials.
 */
final class RuntimeMediaOperation {
    private RuntimeMediaClient client;
    private RuntimeWorkflowFileResolver files;

    void setClient(RuntimeMediaClient client) {
        this.client = client;
    }

    void setResolver(RuntimeWorkflowFileResolver files) {
        this.files = files;
    }

    RuntimeGraphSpecExecutionResult execute(
            GraphSpec.Node node,
            RuntimeNodeExecutionContext execution,
            Map<String, Object> config,
            RuntimeNodeValueResolver resolver) {
        var context = execution.variables();
        var identity = RuntimeTrustedExecutionContexts.identity(context);
        String operation = Objects.toString(config.get("modelOperation"), "").trim();
        String modelId = Objects.toString(config.get("modelInstanceId"), "").trim();
        if (client == null
                || !identity.projectTrusted()
                || !StringUtils.hasText(identity.projectCode())
                || !Set.of("OCR", "TTS", "ASR").contains(operation)
                || modelId.isEmpty()) {
            return failure(node, "MODEL_MEDIA_SCOPE", "媒体节点需要固定实例及可信项目身份");
        }
        try {
            String path = Objects.toString(config.get("mediaInput"), "");
            Object value = resolver.resolveContextValue(path, context);
            var input = new LinkedHashMap<String, Object>();
            if ("TTS".equals(operation)) {
                if (!(value instanceof String script) || script.isBlank())
                    throw new IllegalArgumentException();
                input.put("text", script);
                if (config.get("voice") instanceof String voice && !voice.isBlank())
                    input.put("voice", voice);
            } else {
                String ref =
                        Objects.toString(
                                value instanceof Map<?, ?> file ? file.get("fileRef") : value, "");
                String workflowId = Objects.toString(context.get("workflowId"), "");
                if (files == null
                        || !RuntimeWorkflowFileResolver.isFileRef(ref)
                        || workflowId.isBlank()) {
                    throw new IllegalArgumentException();
                }
                var file = files.resolve(workflowId, ref);
                input.put("data", file.base64());
                input.put("mimeType", file.contentType());
            }
            if (execution.cancellation().isCancelled())
                return failure(node, "RUNTIME_GRAPH_CANCELLED", "执行已取消");
            var result =
                    client.media(
                            Map.of(
                                    "modelInstanceId",
                                    modelId,
                                    "operation",
                                    operation,
                                    "callSource",
                                    "WORKFLOW",
                                    "projectCode",
                                    identity.projectCode(),
                                    "input",
                                    input));
            if (execution.cancellation().isCancelled())
                return failure(node, "RUNTIME_GRAPH_CANCELLED", "执行已取消");
            if (result == null || result.getCode() != 200 || result.getData() == null)
                throw new IllegalStateException();
            var metadata = metadata(node);
            metadata.put("modelOperation", operation);
            metadata.put("structuredOutput", result.getData());
            metadata.put("outputFormat", "json");
            String answer = Objects.toString(result.getData().get("text"), "语音已合成");
            return new RuntimeGraphSpecExecutionResult(
                    true,
                    "RUNTIME_GRAPH_EXECUTED",
                    answer,
                    node.getId(),
                    "LLM",
                    List.of(Map.of("name", "execute-node", "detail", node.getId())),
                    metadata);
        } catch (RuntimeException failure) {
            return failure(node, "MODEL_MEDIA_FAILED", "请检查输入变量、文件归属和模型协议");
        }
    }

    private static Map<String, Object> metadata(GraphSpec.Node node) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("nodeId", node.getId());
        data.put("nodeType", "LLM");
        return data;
    }

    private static RuntimeGraphSpecExecutionResult failure(
            GraphSpec.Node node, String code, String message) {
        return new RuntimeGraphSpecExecutionResult(
                false, code, message, node.getId(), "LLM", List.of(), metadata(node));
    }
}
