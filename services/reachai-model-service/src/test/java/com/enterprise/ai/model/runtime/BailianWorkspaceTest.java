package com.enterprise.ai.model.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.enterprise.ai.common.exception.BizException;
import com.enterprise.ai.model.instance.BailianWorkspace;
import com.enterprise.ai.model.instance.ModelInstanceRuntime;
import com.enterprise.ai.model.service.RerankRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import javax.sound.sampled.AudioSystem;

class BailianWorkspaceTest {
    private static final String HOST = "https://llm-example.cn-beijing.maas.aliyuncs.com";
    private static final String BASE = HOST + "/compatible-mode/v1";
    private final ObjectMapper json = new ObjectMapper();

    private ModelInstanceRuntime model(String type, String name) {
        return ModelInstanceRuntime.builder().provider("tongyi").modelType(type).modelName(name)
                .protocol("OPENAI_COMPATIBLE").connectionConfig(Map.of("baseUrl", BASE)).build();
    }

    @Test
    void routesOnlyExplicitModelsAndOnlyOnTheSameWorkspace() {
        var tts = model("TTS", "qwen3-tts-flash");
        assertEquals(BailianWorkspace.QWEN_TTS, BailianWorkspace.adapter(tts));
        assertEquals(HOST + "/api/v1", BailianWorkspace.nativeApi(tts).getConnectionConfig().get("baseUrl"));
        assertEquals(BASE, tts.getConnectionConfig().get("baseUrl"));
        for (String url : List.of(BASE.replace("llm-example", "token-plan"),
                BASE.replace("https:", "http:"), BASE.replace(".com/", ".com.invalid/"))) {
            var other = tts.toBuilder().connectionConfig(Map.of("baseUrl", url)).build();
            assertEquals(BailianWorkspace.STANDARD, BailianWorkspace.adapter(other));
            assertThrows(IllegalArgumentException.class, () -> BailianWorkspace.nativeApi(other));
        }
        assertEquals(BailianWorkspace.STANDARD, BailianWorkspace.adapter(
                tts.toBuilder().connectionConfig(Map.of("baseUrl", BASE, "mediaPath", "/own")).build()));
        assertEquals(BailianWorkspace.STANDARD, BailianWorkspace.adapter(
                tts.toBuilder().protocol("MEDIA_JSON").build()));
        assertEquals(BailianWorkspace.STANDARD, BailianWorkspace.adapter(
                tts.toBuilder().modelName("qwen3-tts-flash-realtime").build()));
    }

    @Test
    void combinesSsePcmIntoWavWithoutUsingResultUrls() throws Exception {
        String chunk = "event:result\ndata: {\"output\":{\"audio\":{\"data\":\"AQACAA==\"}}}\n\n";
        String stop = "data:{\"output\":{\"finish_reason\":\"stop\",\"audio\":{\"data\":\"\","
                + "\"url\":\"https://example.invalid/audio\"}}}\n\n";
        byte[] wav = BailianAudio.decodeWav(json, (chunk + chunk + stop).getBytes(StandardCharsets.UTF_8));
        try (var audio = AudioSystem.getAudioInputStream(new ByteArrayInputStream(wav))) {
            assertEquals(24000f, audio.getFormat().getSampleRate());
            assertEquals(1, audio.getFormat().getChannels());
            assertEquals(16, audio.getFormat().getSampleSizeInBits());
            assertArrayEquals(new byte[]{1,0,2,0,1,0,2,0}, audio.readAllBytes());
        }
        for (String broken : List.of(stop, chunk, chunk + "data: {\"code\":\"error\"}\n\n" + stop,
                chunk.replace("AQACAA==", "bad!") + stop, chunk.replace("AQACAA==", "AQ==") + stop)) {
            assertThrows(BizException.class, () ->
                    BailianAudio.decodeWav(json, broken.getBytes(StandardCharsets.UTF_8)));
        }
    }

    @Test
    void enforcesSynthesisConstraintsAndUsesUserVoice() {
        var body = json.createObjectNode();
        BailianAudio.synthesize(body, new MediaAdapter.Input("测试",null,null,null,null,1d,"wav"), "Cherry");
        assertEquals("测试", body.at("/input/text").asText());
        assertEquals("Cherry", body.at("/input/voice").asText());
        for (var unsupported : List.of(new MediaAdapter.Input("测试",null,null,null,null,1.2,"wav"),
                new MediaAdapter.Input("测试",null,null,null,null,null,"mp3"))) {
            assertThrows(BizException.class, () -> BailianAudio.synthesize(body, unsupported, "Cherry"));
        }
    }

    @Test
    void asrUsesInlineAudioAndExposesOnlyTheTranscriptAndDuration() throws Exception {
        var asr = model("ASR", "qwen-audio-3.0-asr-flash");
        assertEquals(BailianWorkspace.QWEN_AUDIO_ASR, BailianWorkspace.adapter(asr));
        var body = json.createObjectNode();
        BailianAudio.transcribe(body, new MediaAdapter.Input(null, "AQACAA==", "audio/wav", null,
                "zh", null, null), "wav", "zh");
        assertEquals("data:audio/wav;base64,AQACAA==", body.at("/input/messages/0/content/0/input_audio/data").asText());
        assertEquals("zh", body.at("/parameters/language_hints/0").asText());
        assertEquals("wav", body.at("/parameters/format").asText());
        var transcript = BailianAudio.transcript(json, json.readTree(
                "{\"output\":{\"text\":\"语音\",\"extra\":true},\"usage\":{\"duration\":4}}"));
        assertEquals(json.readTree("{\"text\":\"语音\",\"duration\":4}"), transcript);
    }

    @Test
    void rerankKeepsInputAndParametersSeparate() {
        var rerank = model("RERANKER", "qwen3.7-text-rerank");
        var request = RerankRequest.builder().query("q").documents(List.of("a","b")).topN(2).build();
        var client = ModelRuntimeTestSupport.client(json);
        var body = client.buildRerankBody(rerank, request);
        assertEquals("q", body.at("/input/query").asText());
        assertEquals("b", body.at("/input/documents/1").asText());
        assertEquals(2, body.at("/parameters/top_n").asInt());
        assertEquals("qwen3.7-text-rerank", body.path("model").asText());
        var custom = rerank.toBuilder().connectionConfig(Map.of("baseUrl", BASE, "rerankPath", "/custom")).build();
        assertEquals("q", client.buildRerankBody(custom, request).get("query").asText());
    }
}
