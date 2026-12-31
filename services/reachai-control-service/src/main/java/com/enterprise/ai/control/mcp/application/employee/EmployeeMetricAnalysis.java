package com.enterprise.ai.control.mcp.application.employee;

import com.enterprise.ai.common.analytics.MetricEvidence;
import com.enterprise.ai.common.analytics.VerifiedReadPages;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.*;
import com.enterprise.ai.control.mcp.application.protocol.McpProtocolApplicationService.McpToolCallResult;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import java.util.*;

/** MCP connections have no Runtime turn. Resolve and execute the permitted reads within this request only. */
final class EmployeeMetricAnalysis {
    static final String NAME = "reachai_analyze_metrics";
    private final EmployeeOperationService operations;
    private final AssistantSemanticContext semantics;
    private final ObjectMapper json;

    EmployeeMetricAnalysis(EmployeeOperationService operations, AssistantSemanticContext semantics, ObjectMapper json) {
        this.operations = operations;
        this.semantics = semantics;
        this.json = json;
    }

    private record Source(ExposedTool target, Map<String,Object> hints, Object schema) {}
    private record Query(String name, Map<String,Object> args, String path, Source source) {}
    private record Read(String name, Map<String,Object> args) {}

    private Map<String,Source> available(EmployeeSession session, List<Map<String,Object>> tools) {
        var sources = new LinkedHashMap<String,Source>();
        if (session.exposed().containsKey(NAME)) return sources;
        for (var system : session.systems()) {
            var reads = tools.stream().filter(tool -> {
                var target = session.exposed().get(tool.get("name"));
                return target != null && target.system() == system && target.tool().hasTrustedRiskContract()
                        && "READ".equals(target.tool().riskLevel()) && !EmployeeOperationService.needsApproval(target)
                        && AssistantCapabilityService.readOnly(tool);
            }).toList();
            if (reads.isEmpty()) continue;
            var snapshot = semantics.forSearch(new EmployeeSession(session.connection(),List.of(system),session.exposed()), reads);
            if (snapshot == null) continue;
            for (var read : reads) {
                String name = (String) read.get("name");
                var target = session.exposed().get(name);
                var op = target.tool();
                var card = AssistantSemanticContext.card(snapshot,op.sourceKind().name(),op.sourceRef(),op.capabilityContractHash());
                var hints = AssistantSemanticContext.verifiedHints(snapshot,card);
                if (hints.containsKey("metricTerms")) sources.put(name,new Source(target,hints,read.get("inputSchema")));
            }
        }
        return sources;
    }

    void describe(EmployeeSession session, List<Map<String,Object>> tools) {
        var sources = available(session,tools);
        if (sources.isEmpty()) return;
        for (var row : tools) {
            var src = sources.get(row.get("name"));
            if (src == null) continue;
            var description = new StringJoiner("，");
            for (var entry : (List<?>) src.hints.get("fieldSemantics"))
                if (entry instanceof Map<?,?> field && field.containsKey("termKey"))
                    description.add(field.get("path")+" ("+field.get("termKey")+")");
            String detail = description.toString();
            row.put("description",row.get("description")+" 可供 "+NAME+" 计算的指标路径 "
                    + (detail.length()>1200 ? detail.substring(0,1200)+"…" : detail));
        }
        tools.add(Map.of("name",NAME,"description",
                "在本次请求内以员工身份重新查询并分析已列出指标的只读工具。current 和 baseline 指定 tool、arguments 和指标 path，不传业务数字。"
                +"CHANGE/MOM/YOY 比较基期，PROGRESS 使用登记目标。TREND/SUM/RANK/STREAK/PROJECT 使用完整时间或对象序列。"
                +"分页时按已发布契约传第一页和页大小（1–100），自动核对并读取每组最多 8 页、800 行。"
                +"仅在 options 中提供明确阈值及假设，区分事实、计算和测算，禁止编造原因。",
                "inputSchema",MetricEvidence.schema(true),
                "annotations",Map.of("readOnlyHint",true,"riskLevel","READ","sourceKind","BUILT_IN"),
                "_meta",Map.of("reachai/riskLevel","READ","reachai/sourceKind","BUILT_IN","reachai/requiresApproval",false)));
    }

    @SuppressWarnings("unchecked")
    private static Query query(Map<String,Source> sources, Object raw) {
        if (!(raw instanceof Map<?,?> m) || m.size()!=3 || !(m.get("tool") instanceof String name)
                || !(m.get("arguments") instanceof Map<?,?> args) || !(m.get("path") instanceof String path))
            throw refused();
        var source = sources.get(name);
        if (source == null || !(((List<?>)source.hints.get("fieldSemantics")).stream().anyMatch(
                f -> f instanceof Map<?,?> field && field.containsKey("termKey") && path.equals(field.get("path"))))) throw refused();
        return new Query(name,(Map<String,Object>)args,path,source);
    }

    EmployeeCallResult call(EmployeeSession session, Map<String,Object> arguments) {
        if (arguments == null || !Set.of("operation","current","baseline","options").containsAll(arguments.keySet())
                || !(arguments.get("operation") instanceof String op) || !MetricEvidence.OPERATIONS.contains(op)) throw refused();
        var sources = available(session,operations.businessTools(session));
        var current = query(sources,arguments.get("current"));
        var system = current.source.target.system();
        var requests = new LinkedHashMap<String,Query>();
        requests.put("current",current);
        if (arguments.containsKey("baseline")) {
            var other = query(sources,arguments.get("baseline"));
            if (other.source.target.system()!=system) throw refused();
            requests.put("baseline",other);
        }
        var evidence = new MetricEvidence();
        var input = new LinkedHashMap<>(arguments);
        var refs = new LinkedHashMap<Read,String>();
        var receipts = new LinkedHashMap<String,String>();
        var pageRuns = new LinkedHashMap<String,List<String>>();
        String run = null, trace = null;
        try {
            for (var entry : requests.entrySet()) {
                var q = entry.getValue();
                var key = new Read(q.name,q.args);
                String ref = refs.get(key);
                if (ref == null) {
                    var read = operations.callExposed(session,q.name,q.source.target,q.args);
                    var result = read.result();
                    if (!result.success()) return read;
                    if (read.system()!=system || !read.appliedDefaults().isEmpty()) throw refused();
                    run = result.runId();
                    trace = result.traceId();
                    var runs = new ArrayList<String>();
                    if (run != null) runs.add(run);
                    var output = result.output();
                    String originalList = null;
                    String list = VerifiedReadPages.listPath(output);
                    var filters = new LinkedHashMap<>(q.args);
                    if (list != null && q.path.startsWith(list + ".")) {
                        Map<String,Object> schema = json.convertValue(q.source.schema, new TypeReference<>() {});
                        if (!MetricEvidence.completeRead(q.args,output)) {
                            var pages = VerifiedReadPages.collect(json,VerifiedReadPages.Mode.METRIC,
                                    VerifiedReadPages.PAGE_LIMIT,schema,q.args,output,null,next -> {
                                // Only the verified page number changes. Never reuse the initial grant.
                                var following = operations.callExposed(session,q.name,q.source.target,next);
                                if (following.system()!=system || !following.appliedDefaults().isEmpty()) throw refused();
                                var response = following.result();
                                if (!response.success()) return null;
                                if (response.runId()!=null) runs.add(response.runId());
                                return response.output();
                            });
                            if (!pages.complete()) throw incomplete();
                            originalList = list;
                            output = VerifiedReadPages.normalizedList(output,pages);
                        }
                        // Transport keys are not business filters when comparing to a non-paged target.
                        VerifiedReadPages.removePaging(filters,schema);
                    }
                    if (!MetricEvidence.completeRead(q.args,output)) throw incomplete();
                    var payload = new LinkedHashMap<String,Object>();
                    evidence.capture(system.access().projectCode(),q.name,q.source.hints,filters,output,originalList,true,payload);
                    if (!(payload.get("_resultRef") instanceof String registered))
                        throw new IllegalArgumentException("METRIC_SOURCE_REQUIRED 请核实完整范围、单位和统计周期并重新查询。");
                    refs.put(key,ref = registered);
                    if (run != null) receipts.put(ref,run);
                    if (originalList != null) pageRuns.put(ref,List.copyOf(runs));
                }
                input.put(entry.getKey(), Map.of("resultRef",ref,"path",q.path));
            }
            var out = evidence.analyze(input);
            out.put("sourceRuns",receipts);
            if (!pageRuns.isEmpty()) out.put("sourcePageRuns",pageRuns);
            return new EmployeeCallResult(new McpToolCallResult(true,out,run,trace,null),system);
        } catch (IllegalArgumentException bad) {
            String reason = bad.getMessage();
            if (reason == null || !reason.startsWith("METRIC_")) reason = "METRIC_REQUEST 请核对分析参数。";
            return new EmployeeCallResult(new McpToolCallResult(false,Map.of("message",reason),
                    run,trace,reason.split(" ",2)[0]),system);
        }
    }

    private static IllegalArgumentException incomplete() {
        return new IllegalArgumentException("METRIC_INCOMPLETE_READ 未核实全部记录。请使用已声明的第一页和页大小，核对总数或缩小范围后重查。");
    }

    private static McpDomainException refused() {
        return new McpDomainException("MCP_METRIC_SOURCE_UNAVAILABLE","请使用同一业务系统中已授权的只读指标路径。");
    }
}
