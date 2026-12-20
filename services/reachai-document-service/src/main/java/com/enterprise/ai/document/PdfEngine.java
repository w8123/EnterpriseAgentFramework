package com.enterprise.ai.document;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Run native parsers outside the JVM. No HTTP listener, document paths or service credentials. */
final class PdfEngine {
    static final int MAX_BYTES = 8 * 1024 * 1024;
    private final Semaphore slots = new Semaphore(2);
    private final ObjectMapper mapper;
    private final String python;
    private final String font;

    PdfEngine(ObjectMapper mapper, String interpreter, String font) {
        this.mapper = mapper;
        this.python = interpreter.isBlank() ? defaultInterpreter() : interpreter;
        this.font = font;
    }

    private static String defaultInterpreter() {
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        Path dir = Path.of("").toAbsolutePath();
        for (int i = 0; dir != null && i < 3; i++, dir = dir.getParent()) {
            Path exe = dir.resolve(".reachai/pdf-runtime").resolve(windows ? "Scripts/python.exe" : "bin/python");
            if (Files.isRegularFile(exe)) return exe.toString();
        }
        return windows ? "python.exe" : "python3";
    }

    static boolean isPdf(JsonNode content) {
        return content != null && "pdf-v1".equals(content.path("format").textValue());
    }

    ObjectNode inspect(JsonNode content) {
        var inspected = invoke(content, mapper.createObjectNode().put("op", "inspect"), null);
        var canonical = mapper.createObjectNode().put("format", "pdf-v1")
                .put("originalPdf", content.path("originalPdf").asText());
        canonical.set("blocks", inspected.required("blocks"));
        canonical.set("suggestions", content.path("suggestions").isMissingNode() ? mapper.createArrayNode() : content.get("suggestions"));
        canonical.set("comments", content.path("comments").isMissingNode() ? mapper.createArrayNode() : content.get("comments"));
        return canonical;
    }

    ObjectNode page(JsonNode content, int page) {
        return invoke(content, mapper.createObjectNode().put("op", "page").put("page", page), null);
    }

    ObjectNode edit(JsonNode original, int page, JsonNode command, ObjectNode target) {
        JsonNode anchor = command.path("anchor");
        if (!anchor.isObject() || !anchor.path("quote").isTextual() || !command.path("replacement").isTextual()
                || anchor.toString().length() > 2048 || command.path("replacement").textValue().length() > 240)
            throw invalid("PDF 选区或替换内容无效");
        var request = mapper.createObjectNode().put("op", "edit").put("page", page)
                .put("replacement", command.get("replacement").asText());
        request.set("anchor", anchor);
        ObjectNode result = invoke(original, request, target);
        if (target != null) {
            if (!result.path("proof").isTextual() || !result.path("proof").equals(command.path("proof")))
                throw invalid("修改与预览不一致，请重新预览");
            ((ObjectNode) target.path("blocks").get(page - 1)).put("text", result.required("text").asText());
        }
        result.remove("text");
        return result;
    }

    private ObjectNode invoke(JsonNode content, ObjectNode request, ObjectNode target) {
        if (!isPdf(content)) throw invalid("当前文档不是 PDF");
        String encoded = content.path("originalPdf").textValue();
        if (encoded == null || !encoded.startsWith("JVBERi0") || encoded.length() > ((MAX_BYTES + 2) / 3) * 4)
            throw invalid("请导入 8 MiB 以内的有效 PDF 文件");
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException e) {
            throw invalid("PDF 数据格式无效");
        }
        if (raw.length > MAX_BYTES) throw invalid("PDF 超过 8 MiB");
        if (!slots.tryAcquire())
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "PDF 处理繁忙，请稍后重试");
        Path dir = null;
        Process process = null;
        try {
            dir = Files.createTempDirectory("reachai-pdf-");
            try (var source = new ClassPathResource("pdf/worker.py").getInputStream()) {
                Files.copy(source, dir.resolve("worker.py"));
            }
            Files.write(dir.resolve("source.pdf"), raw);
            Files.write(dir.resolve("request.json"), mapper.writeValueAsBytes(request));
            var pb = new ProcessBuilder(python, "-I", "-B", "worker.py").directory(dir.toFile())
                    .redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD);
            var env = pb.environment();
            env.keySet().removeIf(k -> !List.of("PATH", "SYSTEMROOT", "WINDIR", "LANG", "LC_ALL")
                    .contains(k.toUpperCase(java.util.Locale.ROOT)));
            for (String key : List.of("TMP", "TEMP", "TMPDIR", "HOME")) env.put(key, dir.toString());
            env.put("RAYON_NUM_THREADS", "2");
            if (!font.isBlank()) env.put("REACHAI_PDF_FONT", font);
            process = pb.start();
            process.getOutputStream().close();
            if (!process.waitFor(28, TimeUnit.SECONDS))
                throw new ResponseStatusException(HttpStatus.REQUEST_TIMEOUT, "PDF 处理超时，请拆分文件后重试");
            Path result = dir.resolve("result.json");
            if (process.exitValue() != 0 || !Files.isRegularFile(result)) throw new IOException();
            if (Files.size(result) > 12 * 1024 * 1024) throw invalid("PDF 页面数据过大，请拆分文件");
            ObjectNode output = mapper.readValue(result.toFile(), ObjectNode.class);
            if (output.has("error")) throw invalid(output.path("error").asText());
            if (target != null) {
                Path edited = dir.resolve("edited.pdf");
                if (Files.size(edited) > MAX_BYTES) throw invalid("修改后的 PDF 超过 8 MiB");
                target.put("originalPdf", Base64.getEncoder().encodeToString(Files.readAllBytes(edited)));
            }
            return output;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "PDF 操作已中止");
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "PDF 内核不可用，请检查文档服务依赖");
        } finally {
            if (process != null && process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                try { process.waitFor(1, TimeUnit.SECONDS); }
                catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            }
            if (dir != null) {
                try (var files = Files.walk(dir)) {
                    for (var path : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    org.slf4j.LoggerFactory.getLogger(PdfEngine.class).warn("PDF 临时文件清理失败");
                }
            }
            slots.release();
        }
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, message);
    }
}
