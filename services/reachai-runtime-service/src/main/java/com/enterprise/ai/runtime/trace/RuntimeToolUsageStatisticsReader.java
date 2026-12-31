package com.enterprise.ai.runtime.trace;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class RuntimeToolUsageStatisticsReader implements RuntimeToolUsageStatisticsQuery {
    private static final Set<String> WORKFLOW_ORIGINS = Set.of(
            "AUTOMATION_WORKFLOW_NODE", "PROJECT_WORKFLOW_API_NODE", "WORKFLOW_EXTERNAL_API_NODE", "PERSONAL_APP_NODE");

    private final RuntimeToolUsageStatisticsMapper mapper;

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Summary summarizeSince(LocalDateTime from) {
        Objects.requireNonNull(from, "from");
        Long ceiling = mapper.maximumUsageId(from);
        if (ceiling == null) return new Summary(0, 0, 0, Map.of(), Map.of());
        // Exact Java keys preserve case, accents and surrounding whitespace independently of DB collation.
        Set<String> traces = new HashSet<>();
        Set<String> labeledTraces = new HashSet<>();
        Map<String, Long> intents = new LinkedHashMap<>();
        Map<String, Long> agents = new LinkedHashMap<>();
        int logCount = 0;
        LocalDateTime afterTime = null;
        Long afterId = null;
        while (true) {
            var page = mapper.findUsagePage(from, ceiling, afterTime, afterId);
            logCount = Math.addExact(logCount, page.size());
            for (var row : page) {
                if (StringUtils.hasText(row.traceId())) {
                    traces.add(row.traceId());
                    if (StringUtils.hasText(row.intentType()) && !WORKFLOW_ORIGINS.contains(row.intentType())) {
                        labeledTraces.add(row.traceId());
                    }
                }
                if (row.intentType() != null && !WORKFLOW_ORIGINS.contains(row.intentType())) {
                    count(intents, row.intentType());
                }
                count(agents, row.agentName());
            }
            if (page.size() < RuntimeToolUsageSql.PAGE_SIZE) break;
            var last = page.get(page.size() - 1);
            afterTime = last.createdAt();
            afterId = last.id();
        }
        return new Summary(logCount, traces.size(), labeledTraces.size(), intents, agents);
    }

    private void count(Map<String, Long> values, String value) {
        if (StringUtils.hasText(value)) values.merge(value, 1L, Math::addExact);
    }
}
