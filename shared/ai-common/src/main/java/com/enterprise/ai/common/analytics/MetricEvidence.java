package com.enterprise.ai.common.analytics;

import com.enterprise.ai.common.analytics.MetricAnalysis.Point;
import com.enterprise.ai.common.analytics.MetricAnalysis.Series;
import java.math.BigDecimal;
import java.util.*;

/**
 * One turn, or one authenticated MCP request. Store just the verified numeric projections.
 * A reference never resolves an arbitrary model-supplied JSON path or another system's rows.
 */
public final class MetricEvidence {
    public static final String TOOL = "analyze_business_metrics";
    public static final List<String> OPERATIONS = List.of("CHANGE","MOM","YOY","TREND","RANK","STREAK","SUM","PROGRESS","PROJECT");
    private static final int MAX_VALUES = 12_000;
    private static final int MAX_SERIES = 128;
    private final Map<String,Map<String,Fact>> reads = new LinkedHashMap<>();
    private final Map<List<?>,String> scopes = new HashMap<>();
    private int values;
    private int nextReference;
    private static final java.util.regex.Pattern UNIT_FIELD = java.util.regex.Pattern.compile(
            "(?i)(.*[_-])?(unit|uom|currency|currencyCode|unitCode|unitName|币种|单位)|.*(Unit|Currency|Uom|单位|币种)(Name|Code)?");
    private record Fact(String system, Object revision, String source, Series series, String target, boolean additive,
                        String reasonPath, List<Integer> reasonRows) {}

    public static Map<String,Object> schema(boolean mcp) {
        var text = Map.of("type","string","minLength",1,"maxLength",300);
        var ref = Map.of("type","object","properties", mcp
                ? Map.of("tool",text,"arguments",Map.of("type","object","additionalProperties",true),"path",text)
                : Map.of("resultRef",text,"path",text),
                "required",mcp ? List.of("tool","arguments","path") : List.of("resultRef","path"),"additionalProperties",false);
        var options = Map.of("type","object","additionalProperties",false,"properties",Map.of(
                "condition", Map.of("type","string","enum",List.of("GE","GT","LE","LT")),
                "order", Map.of("type","string","enum",List.of("ASC","DESC")),
                "threshold", Map.of("type","number","description","Explicit comparison threshold only"),
                "minPeriods",Map.of("type","integer","minimum",1),
                "periodsRemaining",Map.of("type","integer","minimum",1),
                "window",Map.of("type","integer","minimum",2),
                "assumptionPercent", Map.of("type","number","description","Explicit hypothetical change in percent, e.g. -10")));
        return Map.of("type","object","properties",Map.of("operation",Map.of("type","string","enum",OPERATIONS),
                "current",ref,"baseline",ref,"options",options),
                "required",List.of("operation","current"),"additionalProperties",false);
    }

    /** The caller supplies only trusted response metadata and the actual bound arguments of a successful READ. */
    public void capture(String system, String source, Map<String,Object> hints, Map<String,Object> arguments,
                        Map<String,Object> output, String originalList, boolean complete, Map<String,Object> payload) {
        if (!complete || system == null || source == null || hints == null || output == null || reads.size() >= 12
                || !completeRead(arguments,output)
                || !(hints.get("semanticRevision") instanceof Number revision)
                || !(hints.get("metricTerms") instanceof List<?> terms)
                || !(hints.get("fieldSemantics") instanceof List<?> fields)) return;
        var definitions = new HashMap<String,Map<?,?>>();
        for (Object t : terms) if (t instanceof Map<?,?> term && term.get("key") instanceof String key)
            definitions.put(key,term);
        var facts = new LinkedHashMap<String,Fact>();
        var paths = new HashSet<String>();
        for (var f : fields) {
            if (!(f instanceof Map<?,?> field) || !(field.get("termKey") instanceof String key)
                    || !(field.get("path") instanceof String path) || !definitions.containsKey(key)) continue;
            if (!paths.add(path)) { facts.remove(path); continue; }
            if (facts.size() >= MAX_SERIES || values >= MAX_VALUES) break;
            try {
                var fact = extract(system, source, revision, key, definitions.get(key), field, arguments, output, originalList, path);
                if (fact != null) {
                    facts.put(path, fact);
                    values += fact.series.points().size();
                }
            } catch (IllegalArgumentException ignored) {
                // An optional unusable projection never invalidates the successful business read.
            }
        }
        if (facts.isEmpty()) return;
        String ref = payload.get("_resultRef") instanceof String existing ? existing : "metrics-" + (++nextReference);
        if (reads.putIfAbsent(ref, facts) != null) return;
        payload.put("_resultRef",ref);
        payload.put("_metricFields", facts.keySet());
        var reasons = new ArrayList<Map<String,Object>>();
        facts.forEach((path,fact) -> {
            if (!fact.reasonRows.isEmpty()) reasons.add(Map.of("factType","RECORDED_REASON","path",path,
                    "reasonPath",fact.reasonPath,"rowIndexes",fact.reasonRows));
        });
        if (!reasons.isEmpty()) payload.put("_metricReasons",reasons);
    }

    public void discard(Object ref) { if (ref instanceof String key) reads.remove(key); }

    /** Only a complete response or a normalized, verified page collection may become a series. */
    public static boolean completeRead(Map<String,Object> args, Map<String,Object> output) {
        if (output == null || !initial(args) || !complete(output)) return false;
        for (var value : args.values()) if (value instanceof Map<?,?> nested && !initial(nested)) return false;
        return !(output.get("data") instanceof Map<?,?> data) || complete(data);
    }

    private static boolean initial(Map<?,?> m) {
        for (String key : List.of("page","pageNo","pageNum","pageNumber","pageIndex"))
            if (m.containsKey(key) && !"1".equals(String.valueOf(m.get(key)))) return false;
        if (m.containsKey("current") && (m.containsKey("pageSize") || m.containsKey("size"))
                && !"1".equals(String.valueOf(m.get("current")))) return false;
        return m.keySet().stream().noneMatch(key ->
                String.valueOf(key).matches("(?i).*cursor.*|offset|startRow|pageToken|nextToken"));
    }

    private static boolean complete(Map<?,?> m) {
        if (!initial(m) || Boolean.FALSE.equals(m.get("complete")) || m.get("nextPageToken") != null
                || m.get("nextPage") != null || Boolean.TRUE.equals(m.get("hasNext"))
                || Boolean.TRUE.equals(m.get("hasMore")) || Boolean.TRUE.equals(m.get("partial"))
                || Boolean.TRUE.equals(m.get("truncated"))) return false;
        for (String key : List.of("items","list","rows","records")) if (m.get(key) instanceof List<?> rows) {
            boolean verified = false;
            for (String count : List.of("total","totalCount","totalElements")) if (m.containsKey(count)) {
                if (!(m.get(count) instanceof Number n) || !Integer.toString(rows.size()).equals(n.toString())) return false;
                verified = true;
            }
            if (!verified) return false;
        }
        return true;
    }

    private Fact extract(String system, String source, Object revision, String key, Map<?,?> term, Map<?,?> field,
                         Map<String,Object> args, Map<String,Object> output, String originalList, String path) {
        String unit = text(term,"unit");
        if (unit == null || text(term,"measureKind") == null || text(field,"timeGrain") == null
                || text(field,"timeScope") == null || field.containsKey("unit") && !unit.equals(field.get("unit"))) return null;
        String actual = path;
        if (originalList != null) {
            if (!path.startsWith(originalList+".")) return null;
            actual = "items[]" + path.substring(originalList.length());
        }
        int marker = actual.indexOf("[].");
        if (marker != actual.lastIndexOf("[].")) return null;
        Object data = marker < 0 ? List.of(output) : at(output, actual.substring(0,marker));
        if (!(data instanceof List<?> rows) || rows.isEmpty() || rows.size() > 800 || values + rows.size() > MAX_VALUES) return null;
        String column = marker < 0 ? actual : actual.substring(marker+3);
        boolean additive = true;
        String unitColumn = null;
        if (marker >= 0) {
            String list = actual.substring(0,marker);
            int dot = list.lastIndexOf('.');
            Object envelope = dot < 0 ? output : at(output,list.substring(0,dot));
            if (!(envelope instanceof Map<?,?> owner) || !complete(owner)) return null;
            for (String count : List.of("total","totalCount","totalElements")) {
                if (owner.containsKey(count) && !Integer.toString(rows.size()).equals(String.valueOf(owner.get(count)))) return null;
            }
            if (owner != output && owner.containsKey("_measures")) return null;
        }
        if (output.containsKey("_measures")) {
            String pointer = "/" + actual.replace("[]","").replace('.','/');
            if (!(output.get("_measures") instanceof Map<?,?> rules) || !(rules.get(pointer) instanceof Map<?,?> rule)
                    || !Boolean.TRUE.equals(rule.get("comparable")) || !unit.equals(rule.get("unit"))) return null;
            // This path only consumes native values. Never silently ignore a conversion contract.
            if (rule.containsKey("factors")) return null;
            if (rule.containsKey("unitPath")) {
                if (!(rule.get("unitPath") instanceof String p) || !p.matches("/[\\p{L}_][\\p{L}0-9_-]*")) return null;
                unitColumn = p.substring(1);
            }
            additive = Boolean.TRUE.equals(rule.get("additive"));
        }
        String timeArg = text(field,"timeArg");
        String date = timeArg == null ? null : scalar(at(args,timeArg));
        if (timeArg != null && date == null) return null;
        var filters = withoutDate(args,timeArg);
        var points = new ArrayList<Point>();
        String reasonPath = text(field,"reasonPath");
        var reasonRows = new ArrayList<Integer>();
        String object = Objects.toString(field.get("object"),"");
        var unitFields = new HashSet<String>();
        if (unitColumn != null) unitFields.add(unitColumn);
        for (var item : rows) if (item instanceof Map<?,?> row)
            for (Object k : row.keySet()) if (k instanceof String name && UNIT_FIELD.matcher(name).matches()) unitFields.add(name);
        for (var item : rows) {
            if (!(item instanceof Map<?,?> row)) return null;
            var value = decimal(at(row,column));
            String time = date;
            if (text(field,"timePath") != null) {
                time = scalar(at(row,text(field,"timePath")));
                if (date != null && !date.equals(time)) return null;
            }
            if (time == null) return null;
            String label = scalar(at(row,text(field,"labelPath")));
            String id = scalar(at(row,text(field,"scopePath")));
            if (field.containsKey("scopePath") && id == null || field.containsKey("labelPath") && label == null) return null;
            for (String k : unitFields) if (!unit.equals(row.get(k))) return null;
            if (reasonPath != null && at(row,reasonPath) instanceof String reason && !reason.isBlank()
                    && reasonRows.size() < 32) reasonRows.add(points.size());
            String scope = scopes.computeIfAbsent(List.of(system,object,filters,Objects.toString(id,"")),
                    unused -> "scope-" + scopes.size());
            points.add(new Point(value,time,label,scope));
        }
        var series = new Series(key,unit,text(term,"measureKind"),text(term,"changeMode"),text(term,"polarity"),
                text(field,"timeGrain"),text(field,"timeScope"),List.copyOf(points));
        return new Fact(system,revision,source,series,text(term,"targetTermKey"),additive,reasonPath,List.copyOf(reasonRows));
    }

    // All non-time filters contribute to scope. Never guess that a request field is a date.
    private static Map<?,?> withoutDate(Map<?,?> args, String path) {
        if (path == null) return args;
        int dot = path.indexOf('.');
        var result = new LinkedHashMap<Object,Object>(args);
        String key = dot < 0 ? path : path.substring(0,dot);
        var child = result.remove(key);
        if (dot >= 0 && child instanceof Map<?,?> map) {
            var nested = withoutDate(map,path.substring(dot+1));
            if (!nested.isEmpty()) result.put(key,nested);
        }
        return result;
    }

    private static String text(Map<?,?> map,String key) {
        return map.get(key) instanceof String s && !s.isBlank() ? s : null;
    }

    private static Object at(Map<?,?> map,String path) {
        if (path == null || path.isBlank() || path.length() > 300) return null;
        Object value = map;
        for (String name : path.split("\\.",-1)) {
            if (!(value instanceof Map<?,?> row) || name.isBlank()) return null;
            value = row.get(name);
        }
        return value;
    }

    private static String scalar(Object value) {
        if (!(value instanceof String || value instanceof Number)) return null;
        String s = value.toString().strip();
        return s.isEmpty() || s.length() > 160 ? null : s;
    }

    private static BigDecimal decimal(Object n) {
        if (!(n instanceof Number) || n.toString().length() > 80) throw new IllegalArgumentException("METRIC_NUMBER 请提供已核实的数值。");
        try {
            var value = new BigDecimal(n.toString());
            if (value.scale() >= -20 && value.scale() <= 20 && value.precision() <= 40) return value;
        } catch (NumberFormatException ignored) {}
        throw new IllegalArgumentException("METRIC_NUMBER 数值范围超限。");
    }

    /** Local admission check for a second pinned read. Never include this key in a model projection. */
    public String counterpartTerm(String reference, String path, boolean target) {
        var fact = reads.getOrDefault(reference,Map.of()).get(path);
        return fact == null ? null : target ? fact.target : fact.series.metric();
    }

    private Fact resolve(Object raw) {
        if (raw instanceof Map<?,?> m && m.size()==2 && m.get("resultRef") instanceof String ref
                && m.get("path") instanceof String path) {
            var fact = reads.getOrDefault(ref,Map.of()).get(path);
            if (fact != null) return fact;
        }
        throw new IllegalArgumentException("METRIC_SOURCE_REQUIRED 请补查本轮完整的只读结果，使用 _resultRef 及 _metricFields 中声明的字段。");
    }

    public Map<String,Object> analyze(Map<String,Object> request) {
        if (!Set.of("operation","current","baseline","options").containsAll(request.keySet())
                || !(request.get("operation") instanceof String op) || !OPERATIONS.contains(op))
            throw new IllegalArgumentException("METRIC_REQUEST 请核对分析方式和参数。");
        var current = resolve(request.get("current"));
        var base = request.containsKey("baseline") ? resolve(request.get("baseline")) : null;
        if (base != null && (!current.system.equals(base.system) || !current.revision.equals(base.revision)))
            throw new IllegalArgumentException("METRIC_SCOPE 请在同一业务系统同一语义版本下重新查询。");
        if (base != null && ("PROGRESS".equals(op) || "PROJECT".equals(op))
                && !base.series.metric().equals(current.target))
            throw new IllegalArgumentException("METRIC_TARGET_REQUIRED 请核实对应指标的目标来源，不能把其他统计值当作目标。");
        if (!current.additive && ("SUM".equals(op) || "PROJECT".equals(op)
                || "PROGRESS".equals(op) && current.series.points().size()>1))
            throw new IllegalArgumentException("METRIC_NOT_ADDITIVE 业务系统未允许对这组度量求和。");
        var options = options(request);
        var result = MetricAnalysis.analyze(op,current.series,base == null ? null : base.series,options);
        var response = new LinkedHashMap<String,Object>();
        response.put("success",true);
        response.put("factType", "PROJECT".equals(op) ? "PROJECTION_WITH_ASSUMPTION" : "COMPUTED");
        response.put("current",request.get("current"));
        response.put("source",current.source);
        if (base != null) {
            response.put("baseline",request.get("baseline"));
            response.put("baselineSource",base.source);
        }
        response.put("semanticRevision",current.revision);
        if (!options.isEmpty()) response.put("parameters",options);
        if (options.containsKey("threshold")) response.put("thresholdSource","EXPLICIT_COMPARISON_ONLY");
        if ("PROJECT".equals(op)) response.put("notice","按给定窗口和假设线性测算，不代表实际完成或承诺。");
        response.put("result",result);
        return response;
    }

    private static Map<String,Object> options(Map<String,Object> request) {
        var clean = new LinkedHashMap<String,Object>();
        if (!request.containsKey("options")) return clean;
        if (!(request.get("options") instanceof Map<?,?> opts)) throw new IllegalArgumentException("METRIC_OPTIONS 参数需要是对象。");
        for (var entry : opts.entrySet()) {
            String k = String.valueOf(entry.getKey());
            Object v = entry.getValue();
            switch (k) {
                case "threshold","assumptionPercent" -> clean.put(k,decimal(v));
                case "window","minPeriods","periodsRemaining" -> {
                    try { clean.put(k,decimal(v).intValueExact()); }
                    catch (ArithmeticException bad) { throw new IllegalArgumentException("METRIC_OPTIONS 期数必须为整数。"); }
                }
                case "order","condition" -> clean.put(k,v);
                default -> throw new IllegalArgumentException("METRIC_OPTIONS 只允许明确的阈值、假设及分析参数。");
            }
        }
        return clean;
    }
}
