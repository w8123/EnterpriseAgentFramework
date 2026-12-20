package com.enterprise.ai.common.document;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.io.IOException;
import java.io.InputStream;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Stable Control to Document envelope. Command fields never supply an authenticated scope. */
public final class DocumentWire {
    public static final String PATH = "/internal/document/commands";
    public static final String PERSONAL = "_personal";
    public static final String PLATFORM = "PLATFORM";
    public static final String EMBED = "EMBED_SESSION";
    public static final int MAX_BYTES = 13 * 1024 * 1024;
    private static final Set<String> COMMANDS = Set.of("GET","LIST","HISTORY","VERSION","SAVE","CREATE",
            "PDF_CREATE","PDF_PAGE","PDF_PREVIEW","PDF_APPLY","PDF_RESTORE");
    private static final ObjectReader JSON = new ObjectMapper().reader()
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

    private DocumentWire() {}

    public static byte[] bounded(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        return bytes;
    }

    public static JsonNode parse(byte[] bytes) {
        try {
            JsonNode value = JSON.readTree(bytes);
            if (value != null && value.isObject()) return value;
        } catch (IOException ignored) {
            // Do not echo document bytes in parse errors.
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "无效的 JSON 请求");
    }

    public static JsonNode command(JsonNode cmd) {
        if (cmd == null || !COMMANDS.contains(cmd.path("action").asText(""))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未知文档操作");
        }
        return cmd;
    }
}
