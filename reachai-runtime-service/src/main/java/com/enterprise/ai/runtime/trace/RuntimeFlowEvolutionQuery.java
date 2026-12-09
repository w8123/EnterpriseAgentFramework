package com.enterprise.ai.runtime.trace;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** Read-only trace facts for the Flow Evolution heatmap & multi-step pattern miner, owned by Trace. */
public interface RuntimeFlowEvolutionQuery {
    List<Map<String, Object>> findEvolutionEmbedRuns(String projectCode, LocalDateTime since, int limit);

    /** Indexed batch span lookup (PROJECT_CAPABILITY + WORKFLOW_TOOL) for the selected EMBED trace IDs. */
    List<Map<String, Object>> findEvolutionSpansByTraceIds(Collection<String> traceIds);
}
