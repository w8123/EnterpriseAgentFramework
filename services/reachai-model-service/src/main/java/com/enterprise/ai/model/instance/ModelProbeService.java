package com.enterprise.ai.model.instance;

import com.enterprise.ai.common.exception.BizException;
import com.enterprise.ai.model.runtime.*;
import com.enterprise.ai.model.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.*;

import javax.imageio.ImageIO;

@Service
@RequiredArgsConstructor
public class ModelProbeService {
    private final ModelInstanceService instances;
    private final OpenAiCompatibleRuntimeClient client;
    private final MediaAdapter media;

    public record Probe(
            String modelInstanceId,
            String operation,
            MediaAdapter.Input input,
            String query,
            List<String> documents,
            List<String> images) {}

    public Object run(Probe probe) {
        var model = instances.toRuntime(instances.getActiveEntity(probe.modelInstanceId()));
        String op = Objects.toString(probe.operation(), "");
        ModelType type = ModelType.valueOf(model.getModelType());
        if (type.media() && op.equals(type.name())) {
            long start = System.nanoTime();
            try {
                var result = media.run(model, probe.input());
                instances.updateTestResult(
                        model.getId(), true, (System.nanoTime() - start) / 1_000_000, null);
                return result;
            } catch (BizException error) {
                if (error.getCode() >= 500) {
                    instances.updateTestResult(
                            model.getId(),
                            false,
                            (System.nanoTime() - start) / 1_000_000,
                            error.getMessage());
                }
                throw error;
            }
        }
        if (type == ModelType.LLM && (op.equals("vision") || op.startsWith("verify-"))) {
            String key = op.equals("vision") ? "vision" : op.substring(7);
            if (!ModelFeatures.PROBES.contains(key) || key.equals("vision") && !op.equals("vision")) {
                throw new BizException(400, "未知的验证项目");
            }
            try {
                if (key.equals("vision")) return vision(model);
                return client.verifyCapability(model, key);
            } finally {
                instances.invalidateRuntime(model.getId());
            }
        }
        if (type == ModelType.LLM
                && op.equals("chat")
                && valid(probe.query())
                && (probe.images() == null || probe.images().size() <= 8)) {
            return client.chat(
                    model,
                    ChatRequest.builder()
                            .messages(
                                    List.of(
                                            ChatRequest.ChatMessage.builder()
                                                    .role("user")
                                                    .content(probe.query())
                                                    .imageUrls(probe.images())
                                                    .build()))
                            .build());
        }
        List<String> items = probe.documents();
        if (items != null
                && !items.isEmpty()
                && items.size() <= 32
                && items.stream().allMatch(ModelProbeService::valid)) {
            if (type == ModelType.EMBEDDING && op.equals(type.name()))
                return client.embed(model, items);
            if (type == ModelType.RERANKER && op.equals(type.name()) && valid(probe.query()))
                return client.rerank(
                        model,
                        RerankRequest.builder()
                                .query(probe.query())
                                .documents(items)
                                .topN(items.size())
                                .build());
        }
        throw new BizException(400, "请检查测试类型及输入内容");
    }

    private static boolean valid(String value) {
        return value != null && !value.isBlank() && value.length() <= 8000;
    }

    static String sample(String code) {
        try {
            var image = new BufferedImage(230, 100, BufferedImage.TYPE_INT_RGB);
            var g = image.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, 230, 100);
            g.setColor(Color.BLACK);
            g.setFont(new java.awt.Font("Monospaced", java.awt.Font.BOLD, 68));
            g.drawString(code, 28, 76);
            g.dispose();
            var bytes = new ByteArrayOutputStream();
            ImageIO.write(image, "png", bytes);
            return Base64.getEncoder().encodeToString(bytes.toByteArray());
        } catch (java.io.IOException error) {
            throw new BizException(500, "无法创建测试图");
        }
    }

    private ChatResponse vision(ModelInstanceRuntime model) {
        String digits =
                Integer.toString(
                        java.util.concurrent.ThreadLocalRandom.current().nextInt(1000, 10000));
        ChatRequest request =
                ChatRequest.builder()
                        .messages(
                                List.of(
                                        ChatRequest.ChatMessage.builder()
                                                .role("user")
                                                .content(
                                                        "Read the four digits in this image. Only"
                                                            + " output the digits.")
                                                .imageUrls(
                                                        List.of(
                                                                "data:image/png;base64,"
                                                                        + sample(digits)))
                                                .build()))
                        .build();
        return client.verifyImage(model, request, digits);
    }
}
