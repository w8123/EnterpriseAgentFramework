package com.enterprise.ai.pipeline.chunk.impl;

import com.enterprise.ai.pipeline.chunk.ChunkStrategy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 语义感知切分策略：优先按句子边界合并到 chunkSize 内；
 * 当单个无标点长句超过 chunkSize 时，按带 overlap 的滑动窗口回退切分，避免产生超长失控片段。
 */
@Slf4j
@Component
public class SemanticChunkStrategy implements ChunkStrategy {

    private static final Pattern SENTENCE_END = Pattern.compile("[。！？.!?]+");

    @Override
    public List<String> split(String text, int chunkSize, int overlap) {
        List<String> chunks = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return chunks;
        }
        int effectiveSize = Math.max(chunkSize, 1);
        int effectiveOverlap = Math.max(0, Math.min(overlap, effectiveSize - 1));
        int step = Math.max(effectiveSize - effectiveOverlap, 1);

        List<String> sentences = splitBySentence(text);
        StringBuilder buffer = new StringBuilder();

        for (String sentence : sentences) {
            if (sentence.isEmpty()) {
                continue;
            }
            if (sentence.length() > effectiveSize) {
                if (!buffer.isEmpty()) {
                    String flushed = buffer.toString().trim();
                    if (!flushed.isEmpty()) {
                        chunks.add(flushed);
                    }
                    buffer.setLength(0);
                }
                for (int i = 0; i < sentence.length(); i += step) {
                    int end = Math.min(i + effectiveSize, sentence.length());
                    String slice = sentence.substring(i, end).trim();
                    if (!slice.isEmpty()) {
                        chunks.add(slice);
                    }
                    if (end >= sentence.length()) {
                        break;
                    }
                }
                continue;
            }

            if (buffer.length() + sentence.length() > effectiveSize && !buffer.isEmpty()) {
                String bufferStr = buffer.toString();
                String flushed = bufferStr.trim();
                if (!flushed.isEmpty()) {
                    chunks.add(flushed);
                }
                buffer.setLength(0);
                if (effectiveOverlap > 0 && bufferStr.length() > effectiveOverlap) {
                    buffer.append(bufferStr.substring(bufferStr.length() - effectiveOverlap));
                }
                if (buffer.length() + sentence.length() > effectiveSize) {
                    buffer.setLength(0);
                }
            }
            buffer.append(sentence);
        }

        if (!buffer.isEmpty()) {
            String tail = buffer.toString().trim();
            if (!tail.isEmpty()) {
                chunks.add(tail);
            }
        }

        return chunks;
    }

    @Override
    public String getStrategyName() {
        return "semantic";
    }

    private List<String> splitBySentence(String text) {
        List<String> sentences = new ArrayList<>();
        int start = 0;
        var matcher = SENTENCE_END.matcher(text);
        while (matcher.find()) {
            int end = matcher.end();
            sentences.add(text.substring(start, end));
            start = end;
        }
        if (start < text.length()) {
            sentences.add(text.substring(start));
        }
        return sentences;
    }
}
