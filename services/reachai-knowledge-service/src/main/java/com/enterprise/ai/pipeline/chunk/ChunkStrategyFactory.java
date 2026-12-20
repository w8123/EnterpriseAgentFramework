package com.enterprise.ai.pipeline.chunk;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 切分策略工厂 — 根据策略名称或知识库 splitType（FIXED / PARAGRAPH / SEMANTIC）获取对应的 {@link ChunkStrategy} 实现。
 */
@Slf4j
@Component
public class ChunkStrategyFactory {

    private final Map<String, ChunkStrategy> strategyMap = new HashMap<>();
    private static final String DEFAULT_STRATEGY = "fixed_length";

    public ChunkStrategyFactory(List<ChunkStrategy> strategies) {
        for (ChunkStrategy strategy : strategies) {
            strategyMap.put(strategy.getStrategyName(), strategy);
            log.debug("注册切分策略: {} → {}", strategy.getStrategyName(), strategy.getClass().getSimpleName());
        }
    }

    public ChunkStrategy getStrategy(String strategyName) {
        String canonical = canonicalName(strategyName);
        ChunkStrategy strategy = strategyMap.get(canonical);
        if (strategy == null) {
            log.warn("未找到切分策略: {}, 使用默认策略: {}", strategyName, DEFAULT_STRATEGY);
            return strategyMap.get(DEFAULT_STRATEGY);
        }
        return strategy;
    }

    public static String canonicalName(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_STRATEGY;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "fixed", "fixed_length" -> "fixed_length";
            case "paragraph" -> "paragraph";
            case "semantic" -> "semantic";
            default -> normalized;
        };
    }
}
