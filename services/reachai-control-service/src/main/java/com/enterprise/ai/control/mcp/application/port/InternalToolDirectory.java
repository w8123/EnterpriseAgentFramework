package com.enterprise.ai.control.mcp.application.port;

import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** A provider's authorization for its own embedded assistants. No employee or client MCP publication is consulted. */
public interface InternalToolDirectory {
    record Release(long projectId, String projectCode, int revision, boolean pagesEnabled,
                   List<McpToolProjection> tools, Map<String, Integer> pinRevisions) {
    }

    record Application(String kind, String id) {}
    record Source(long projectId, String projectCode, String name) {}

    Optional<Release> active(String projectCode);

    Optional<Release> active(Application app, String projectCode);

    /** Resolve only the named operation against the current release and owner facts. Null app means the owner. */
    Optional<Release> activeOperation(Application app, String projectCode, String operation);

    List<Source> sources(Application app);

    /** Separate from both read discovery and the provider's own assistants. */
    enum WritePolicy {
        BLOCK, DIRECT, CONFIRM, APPROVAL, CONFIRM_APPROVAL, APPROVAL_RESUME, CONFIRM_APPROVAL_RESUME;
        public boolean confirmation() { return this == CONFIRM || this == CONFIRM_APPROVAL || this == CONFIRM_APPROVAL_RESUME; }
        public boolean approval() { return this != BLOCK && this != DIRECT && this != CONFIRM; }
        public boolean resume() { return this == APPROVAL_RESUME || this == CONFIRM_APPROVAL_RESUME; }
    }

    /** Only target-approved field projections. No URLs, expressions or employee-supplied read requests. */
    record ConditionRead(String projectCode, String sourceKind, String sourceRef, Map<String,String> bindings,
                         String resultPath, List<String> unchangedPaths, String version) {
        public String key() { return sourceKind + ":" + sourceRef; }
    }
    /** The write value must equal the positive read result or the positive difference of both reads. */
    record WriteCondition(String writePath, ConditionRead primary, ConditionRead subtract) {
        public String description() {
            // The target reviewer and the current host need not be allowed to see other projects' catalogs.
            boolean market = "MARKET_API".equals(primary.sourceKind())
                    || subtract != null && "MARKET_API".equals(subtract.sourceKind());
            return writePath + (subtract == null ? " 必须等于指定查询的结果" : " 必须等于两次指定查询的差额")
                    + "，且大于零。派发前将复查，条件变化时停止。"
                    + (market ? "本步依赖 API 市场的固定请求，不会发送你填写的参数。" : "");
        }
    }

    record Write(long projectId, String projectCode, int revision, String version, McpToolProjection tool,
                 String candidateDigest, WritePolicy policy, Set<String> channels, WriteCondition condition) {
        public Write {
            if (candidateDigest == null || !candidateDigest.matches("[a-f0-9]{64}") || policy == null
                    || channels == null || channels.isEmpty()) throw new IllegalArgumentException("缺少候选版本或授权范围");
            channels = Set.copyOf(channels);
        }
        public boolean permits(String channel) {
            return policy != WritePolicy.BLOCK && channels.contains(channel);
        }
    }

    List<Write> writes(String agentId, String agentVersion, String projectCode);

    Optional<Write> selectedWrite(String agentId, String agentVersion, String projectCode, String kind, String ref);
}
