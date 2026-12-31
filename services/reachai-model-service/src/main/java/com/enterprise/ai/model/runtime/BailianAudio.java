package com.enterprise.ai.model.runtime;

import com.enterprise.ai.common.exception.BizException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Non-realtime Qwen-TTS and Qwen-Audio-ASR on the workspace's native API. */
final class BailianAudio {
    static final String PATH = "/services/aigc/multimodal-generation/generation";
    private static final int HEADER = 44;
    private static final int RATE = 24_000;

    private BailianAudio() {}

    static void synthesize(ObjectNode body, MediaAdapter.Input input, String voice) {
        if ((input.format() != null && !"wav".equals(input.format()))
                || (input.speed() != null && input.speed() != 1.0)) {
            throw new BizException(400, "该语音模型仅支持 WAV 和默认语速");
        }
        body.putObject("input").put("text", input.text()).put("voice", voice).put("language_type", "Auto");
    }

    static void transcribe(ObjectNode body, MediaAdapter.Input input, String format, String language) {
        body.putObject("input").putArray("messages").addObject().put("role", "user")
                .putArray("content").addObject().put("type", "input_audio").putObject("input_audio")
                .put("data", "data:" + input.mimeType() + ";base64," + input.data());
        var parameters = body.putObject("parameters").put("format", format);
        if (language != null && !language.isBlank()) parameters.putArray("language_hints").add(language);
    }

    static ObjectNode transcript(ObjectMapper json, JsonNode response) {
        var out = json.createObjectNode().put("text", response.at("/output/text").asText(""));
        var duration = response.at("/usage/duration");
        if (duration.isNumber()) out.set("duration", duration);
        return out;
    }

    // Consume PCM from the authenticated SSE response. Never dereference a provider-supplied URL.
    static byte[] decodeWav(ObjectMapper json, byte[] sse) throws IOException {
        var pcm = new ByteArrayOutputStream();
        boolean finished = false;
        try (var reader = new BufferedReader(new InputStreamReader(
                new ByteArrayInputStream(sse), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null;) {
                if (!line.startsWith("data:")) continue;
                String payload = line.substring(5).trim();
                if (payload.isEmpty() || payload.equals("[DONE]")) continue;
                var event = json.readTree(payload);
                var output = event.path("output");
                if (!output.isObject() || finished || !event.path("code").asText("").isBlank()) {
                    throw malformed();
                }
                String data = output.at("/audio/data").asText("");
                if (!data.isEmpty()) {
                    byte[] chunk = Base64.getDecoder().decode(data);
                    if (pcm.size() + chunk.length > MediaAdapter.MAX_BYTES - HEADER) throw malformed();
                    pcm.writeBytes(chunk);
                }
                finished = "stop".equals(output.path("finish_reason").asText());
            }
        } catch (IllegalArgumentException | IOException e) {
            throw malformed();
        }
        int size = pcm.size();
        if (!finished || size == 0 || (size & 1) != 0) throw malformed();
        // Qwen3-TTS-Flash streams mono 16-bit little-endian PCM at 24 kHz.
        var wav = ByteBuffer.allocate(HEADER + size).order(ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(size + 36)
                .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16)
                .putShort((short) 1).putShort((short) 1).putInt(RATE).putInt(RATE * 2)
                .putShort((short) 2).putShort((short) 16)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(size).put(pcm.toByteArray());
        return wav.array();
    }

    private static BizException malformed() {
        return new BizException(502, "百炼未返回完整的语音数据，请检查输入长度或重新合成");
    }
}
