package com.enterprise.ai.model.instance;

import com.enterprise.ai.model.runtime.ModelApiUrl;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Native endpoints on the configured workspace only. Custom gateways keep their own protocol. */
public enum BailianWorkspace {
    STANDARD, QWEN_TTS, QWEN_AUDIO_ASR, QWEN_RERANK;

    public static BailianWorkspace adapter(ModelInstanceRuntime model) {
        return adapter(model.getProvider(), model.getProtocol(), model.getModelType(),
                model.getModelName(), model.getConnectionConfig());
    }

    static BailianWorkspace adapter(String provider, String protocol, String type, String name,
                                    Map<String, Object> connection) {
        if (!ModelProtocol.OPENAI_COMPATIBLE.name().equals(protocol) || name == null || type == null
                || connection == null || !ModelCapabilityCatalog.workspace(provider,
                        Objects.toString(connection.get("baseUrl"), null))) return STANDARD;
        return switch (type) {
            case "TTS" -> name.equals("qwen3-tts-flash")
                    && defaultPath(connection, "mediaPath", ModelType.TTS.mediaPath()) ? QWEN_TTS : STANDARD;
            case "ASR" -> name.equals("qwen-audio-3.0-asr-flash")
                    && defaultPath(connection, "mediaPath", ModelType.ASR.mediaPath()) ? QWEN_AUDIO_ASR : STANDARD;
            case "RERANKER" -> name.equals("qwen3.7-text-rerank")
                    && defaultPath(connection, "rerankPath", ModelApiUrl.DEFAULT_RERANK_PATH) ? QWEN_RERANK : STANDARD;
            default -> STANDARD;
        };
    }

    private static boolean defaultPath(Map<String, Object> connection, String key, String expected) {
        String path = Objects.toString(connection.get(key), "").trim();
        return path.isEmpty() || path.equals(expected);
    }

    public static ModelInstanceRuntime nativeApi(ModelInstanceRuntime model) {
        var connection = new LinkedHashMap<>(model.getConnectionConfig());
        String url = Objects.toString(connection.get("baseUrl"), "");
        if (!ModelCapabilityCatalog.workspace(model.getProvider(), url)) {
            throw new IllegalArgumentException("需要百炼工作空间地址");
        }
        connection.put("baseUrl", URI.create(url).resolve("/api/v1").toString());
        return model.toBuilder().connectionConfig(connection).build();
    }
}
