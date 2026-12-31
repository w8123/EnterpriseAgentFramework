package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient.SopSample;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Proposals are reconstructed server-side. Neither the browser nor the model supplies a graph or evidence. */
@RestController
@RequiredArgsConstructor
public class ControlSopEvolutionController {
    private final RuntimeProxyClient runtime;
    private final RuntimeManagementAccess access;
    private final WorkflowSandboxBindingGuard sandbox;
    private final ObjectMapper json;
    private final SopCauseAnalysis analysis;

    public record Selection(String projectCode, String agentId, String workflowId, long workflowVersionId,
                            String toolName, String nodeId, String action, int days, String baseRevision,
                            String proposalId, JsonNode confirmed) {}

    public record Preview(String workflowId, long workflowVersionId, String nodeId, String nodeName, String action,
                          long count, String traceId, String summary, String benefit, String risk,
                          List<SopDraftOptimizer.Change> changes, List<SopDraftOptimizer.Comparison> historicalCases,
                          boolean canApply, String blockedReason, String baseRevision, String proposalId) {}
    public record Stats(long workflowVersionId, int runs, long changedRuns, Double successRate, Double changeRate,
                        Long avgLatencyMs, Long avgTokens) {}
    public record Effects(Stats baseline, Stats current, boolean sufficient, Long pinnedVersionId) {}
    private record Source(Map<?,?> copy, long currentVersion, String revision, List<SopSample> samples,
                          Long activeAgentVersion) {}
    private record Proposal(Preview preview, Map<String,Object> draft) {}

    @PostMapping("/api/flow-evolution/sop/preview")
    public Preview preview(@RequestBody Selection query) {
        return propose(query, read(query, false)).preview();
    }

    @PostMapping("/api/flow-evolution/sop/analyze")
    public SopCauseAnalysis.Result analyze(@RequestBody Selection query) {
        var actor = access.requireProject(PlatformPermissions.MODEL_READ, null, query.projectCode());
        var source = read(query, false);
        return analysis.analyze(actor, query.projectCode(), query.agentId(), source.activeAgentVersion(),
                query.action(), source.samples().stream()
                        .filter(sample -> sample.workflowVersionId() == query.workflowVersionId()).toList());
    }

    @PostMapping("/api/flow-evolution/sop/effects")
    public Effects effects(@RequestBody Selection query) {
        var source = read(query, false);
        var baseline = stats(source.samples(), query.workflowVersionId());
        var current = stats(source.samples(), source.currentVersion());
        Long pinned = null;
        var refs = checked(runtime.listWorkflowAgentReferences(query.workflowId()));
        if (query.workflowId().equals(refs.get("workflowId")) && refs.get("agents") instanceof List<?> agents) {
            for (var row : agents) {
                if (row instanceof Map<?,?> agent && query.agentId().equals(agent.get("agentId"))
                        && query.projectCode().equals(agent.get("projectCode"))
                        && query.toolName().equals(agent.get("toolName")) && Boolean.TRUE.equals(agent.get("agentEnabled"))
                        && agent.get("pinnedWorkflowVersionId") instanceof Number version
                        && agent.get("activeConfigVersionId") instanceof Number config
                        && Objects.equals(source.activeAgentVersion(), config.longValue())) {
                    pinned = version.longValue();
                    break;
                }
            }
        }
        return new Effects(baseline, current, Objects.equals(pinned, current.workflowVersionId())
                && baseline.workflowVersionId() != current.workflowVersionId()
                && baseline.runs() >= 5 && current.runs() >= 5, pinned);
    }

    @PostMapping("/api/flow-evolution/sop/apply")
    public ResponseEntity<?> apply(@RequestBody Selection query) {
        if (query.confirmed() == null || !query.confirmed().isBoolean() || !query.confirmed().booleanValue()
                || !StringUtils.hasText(query.baseRevision()) || !StringUtils.hasText(query.proposalId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请先预览并明确确认这次草稿修改");
        }
        Source source = read(query, true);
        if (!source.revision().equals(query.baseRevision())) throw stale();
        Proposal proposal = propose(query, source);
        if (!proposal.preview().canApply() || !proposal.preview().proposalId().equals(query.proposalId())) throw stale();
        // Runtime holds its normal revision lock and rechecks editability. No version or Agent is published here.
        var saved = runtime.saveReviewedSopDraft(Map.of(
                "workflowId", query.workflowId(), "projectCode", query.projectCode(), "agentId", query.agentId(),
                "workflowVersionId", query.workflowVersionId(), "evidenceId", proposal.preview().proposalId(),
                "draft", proposal.draft()));
        if (!saved.getStatusCode().is2xxSuccessful()) return saved;
        var state = checked(saved);
        if (!query.workflowId().equals(state.get("workflowId")) || !query.projectCode().equals(state.get("projectCode"))
                || !(state.get("revision") instanceof String revision) || revision.isBlank()
                || !Boolean.TRUE.equals(state.get("hasUnpublishedChanges"))) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "请在 Studio 核对最新草稿后再操作");
        }
        return ResponseEntity.ok(Map.of("workflowId", query.workflowId(), "revision", revision, "evidenceId", proposal.preview().proposalId()));
    }

    private Source read(Selection q, boolean write) {
        if (!identifier(q.projectCode()) || !identifier(q.agentId()) || !identifier(q.workflowId())
                || !identifier(q.toolName()) || !identifier(q.nodeId()) || !identifier(q.action())
                || q.workflowVersionId() < 1 || !Set.of(7, 30, 90).contains(q.days())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择有效的建议与统计周期");
        }
        access.requireProject(PlatformPermissions.AGENT_READ, null, q.projectCode());
        access.requireProject(PlatformPermissions.WORKFLOW_READ, null, q.projectCode());
        if (write) access.requireProject(PlatformPermissions.WORKFLOW_WRITE, null, q.projectCode());
        var agent = checked(runtime.getAgent(q.agentId()));
        if (!q.agentId().equals(agent.get("id")) || !q.projectCode().equals(agent.get("projectCode"))) throw stale();
        var copy = checked(runtime.workflowWorkingCopy(q.workflowId()));
        if (!q.workflowId().equals(copy.get("workflowId")) || !q.projectCode().equals(copy.get("projectCode"))
                || !Objects.equals(agent.get("projectId"), copy.get("projectId"))
                || !(copy.get("revision") instanceof String revision) || revision.isBlank()
                || !(copy.get("activeVersion") instanceof Map<?,?> version)
                || !(version.get("id") instanceof Number current) || current.longValue() < 1) throw stale();
        var samples = runtime.sopSamples(q.projectCode(), Map.of("agentId", q.agentId(), "workflowId", q.workflowId(),
                "baselineVersion", q.workflowVersionId(), "currentVersion", current.longValue(),
                "toolName", q.toolName(), "nodeId", q.nodeId(), "action", q.action(), "days", q.days()));
        if (samples == null || samples.stream().noneMatch(s -> s.workflowVersionId() == q.workflowVersionId()
                && s.changed())) throw stale();
        Long active = agent.get("activeConfigVersionId") instanceof Number n && n.longValue() > 0
                && Boolean.TRUE.equals(agent.get("enabled")) ? n.longValue() : null;
        return new Source(copy, current.longValue(), revision, samples, active);
    }

    private Proposal propose(Selection q, Source source) {
        var history = source.samples().stream().filter(s -> s.workflowVersionId() == q.workflowVersionId()).toList();
        var adjusted = history.stream().filter(SopSample::changed).toList();
        var copy = source.copy();
        SopDraftOptimizer.Candidate candidate;
        if (q.workflowVersionId() != source.currentVersion()) {
            candidate = SopDraftOptimizer.blocked(q.nodeId(), "当前生效版本已变化，仅可查看历史效果。");
        } else if (!Boolean.FALSE.equals(copy.get("hasUnpublishedChanges"))) {
            candidate = SopDraftOptimizer.blocked(q.nodeId(), "Studio 已有未发布修改，请先处理原草稿。");
        } else if (!"USER".equals(copy.get("definitionAuthority")) || "AI_QUICK_ACCESS".equals(copy.get("creationChannel"))) {
            candidate = SopDraftOptimizer.blocked(q.nodeId(), "此流程由其他入口维护，请从定义来源更新。");
        } else {
            JsonNode graph;
            try {
                graph = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                        .readTree((String) copy.get("graphSpecJson"));
            } catch (Exception invalid) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "工作流定义不可读，请在 Studio 核对");
            }
            candidate = SopDraftOptimizer.propose(graph, q.nodeId(), q.action(), history);
        }
        Map<String,Object> draft = new LinkedHashMap<>();
        if (candidate.allowed()) {
            draft.put("graphSpecJson", candidate.graph());
            draft.put("baseRevision", source.revision());
            for (String key : List.of("canvasJson", "extraJson", "executionEngine", "defaultModelInstanceId",
                    "inputSchemaJson", "outputSchemaJson", "defaultResourceConfigJson")) {
                if (copy.get(key) != null) draft.put(key, copy.get(key));
            }
            draft = sandbox.guardConsoleWorkflowPayload(access.currentRequest(), draft, q.projectCode(), q.workflowId());
            var validation = new LinkedHashMap<>(draft);
            validation.put("workflowId", q.workflowId());
            if (!Boolean.TRUE.equals(checked(runtime.validateWorkflowRuntime(validation)).get("valid"))) {
                candidate = SopDraftOptimizer.blocked(candidate.nodeName(), "修改未通过 Runtime 流程校验，请在 Studio 核对。");
            }
        }
        String proposalId = candidate.allowed() ? fingerprint(q, source, candidate) : "";
        return new Proposal(new Preview(q.workflowId(), q.workflowVersionId(), q.nodeId(), candidate.nodeName(),
                q.action(), adjusted.size(), adjusted.get(0).traceId(), candidate.summary(), candidate.benefit(),
                candidate.risk(), candidate.changes(), candidate.historicalCases(), candidate.allowed(),
                candidate.blockedReason(), source.revision(), proposalId), draft);
    }

    private static Stats stats(List<SopSample> samples, long version) {
        var rows = samples.stream().filter(row -> row.workflowVersionId() == version).toList();
        int n = rows.size();
        if (n == 0) return new Stats(version, 0, 0, null, null, null, null);
        long changed = rows.stream().filter(SopSample::changed).count();
        long completed = rows.stream().filter(row -> "COMPLETED".equals(row.status())).count();
        return new Stats(version, n, changed, 100.0 * completed / n, 100.0 * changed / n,
                Math.round(rows.stream().mapToLong(SopSample::latencyMs).average().orElseThrow()),
                Math.round(rows.stream().mapToLong(SopSample::tokens).average().orElseThrow()));
    }

    private static String fingerprint(Selection q, Source source, SopDraftOptimizer.Candidate candidate) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (Object part : List.of(q.projectCode(), q.agentId(), q.workflowId(), q.workflowVersionId(),
                    q.toolName(), q.nodeId(), q.action(), q.days(), source.revision(), source.samples(), candidate.graph())) {
                digest.update(part.toString().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Map<?,?> checked(ResponseEntity<?> response) {
        if (response != null && response.getStatusCode().is2xxSuccessful()
                && response.getBody() instanceof Map<?,?> row) return row;
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "无法核对流程改进数据");
    }

    private static boolean identifier(String value) {
        return value != null && value.matches("[\\p{L}\\p{N}_.:-]{1,128}") && !".".equals(value) && !"..".equals(value);
    }

    private static ResponseStatusException stale() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "流程版本、草稿或历史样本已变化，请刷新后重新预览");
    }
}
