package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.common.analytics.MetricSelection;
import com.enterprise.ai.common.analytics.MetricSelection.Match;
import com.enterprise.ai.common.analytics.VerifiedReadPages;
import com.enterprise.ai.runtime.execution.interaction.ReadInputPeriod;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.YearMonth;
import java.util.*;
import java.util.regex.Pattern;

/** Lives for one turn. Only service-returned, versioned semantic cards can select an evidence path. */
final class BusinessMetricChecks {
    private final Map<String,Map<?,?>> cards = new LinkedHashMap<>();
    private final Map<String,Map<String,String>> calendarHints = new LinkedHashMap<>();
    private final Map<String,String> systems = new LinkedHashMap<>();
    private final Set<String> unresolved = new HashSet<>();

    void remember(String name, String system, Map<String,Object> tool) {
        cards.remove(name);
        calendarHints.remove(name);
        systems.remove(name);
        unresolved.remove(name);
        if (!"READ".equals(tool.get("riskLevel")) || !tool.containsKey("revision")
                || Boolean.TRUE.equals(tool.get("requiresApproval"))
                || !(tool.get("semanticCard") instanceof Map<?,?> card)) return;
        // Legacy READ descriptions can narrow a declared input but never establish metric evidence.
        // Control only attaches semanticRevision when at least one verified metric binding exists.
        if (card.get("argHints") instanceof List<?> rows) {
            var hints = new HashMap<String,String>();
            for (var row : rows) if (row instanceof Map<?,?> hint && hint.get("name") instanceof String key
                    && hint.get("description") instanceof String description) hints.put(key,description);
            if (!hints.isEmpty()) calendarHints.put(name,hints);
        }
        if (!(card.get("semanticRevision") instanceof Number)) return;
        cards.put(name, card);
        systems.put(name, system);
        if (Boolean.TRUE.equals(tool.get("unresolvedMetric"))) unresolved.add(name);
    }

    List<Match> select(String question, String name) {
        if (cards.isEmpty() || question == null || question.isBlank()) return List.of();
        var visible = new LinkedHashMap<String,Map<?,?>>();
        cards.forEach((key,card) -> {
            if (name == null || Objects.equals(systems.get(key), systems.get(name))) visible.put(key, card);
        });
        var matches = MetricSelection.select(List.of(question), visible);
        return name == null ? matches : matches.stream().filter(m -> m.name().equals(name)).toList();
    }

    static String decision(List<Match> matches) {
        if (matches.isEmpty()) return null;
        if (matches.stream().anyMatch(Match::eligible)) return "MATCHED";
        return matches.stream().anyMatch(m -> "AMBIGUOUS".equals(m.reason())) ? "AMBIGUOUS" : "SCOPE_MISMATCH";
    }

    String precondition(String name, List<Match> matches, String usage, Map<String,Object> arguments,
                        String question, YearMonth currentMonth, Object bindings, boolean confirmedInput) {
        if (matches.isEmpty()) return null;
        if (unresolved.contains(name)) return "AMBIGUOUS";
        String decision = decision(matches);
        if (!"MATCHED".equals(decision)) return decision;
        boolean applicable = false;
        for (var match : matches) {
            if (!match.eligible() || match.usageKey() != null && !match.usageKey().equals(usage)) continue;
            applicable = true;
            var requested = singleMonth(question,currentMonth);
            if (requested != null && cards.get(name).get("fieldSemantics") instanceof List<?> fields) {
                for (var field : fields) if (field instanceof Map<?,?> row && match.path().equals(row.get("path"))
                        && "MONTH".equals(row.get("timeGrain")) && row.get("timeArg") instanceof String path) {
                    Object actual = at(arguments,path);
                    if (actual == null) return "MISSING_ARGUMENT";
                    var supplied = YEAR_MONTH.matcher(actual.toString().strip());
                    if (!supplied.matches() || !requested.equals(month(supplied))) return "SCOPE_MISMATCH";
                }
            }
            if (requested == null && currentMonth == null && question != null
                    && question.toLowerCase(Locale.ROOT).matches("(?s).*(上个月|上月|上一个自然月|上一自然月|本月|这个月|last month|previous month|this month).*"))
                return "MISSING_ARGUMENT";
            var display = display(cards.get(name), match);
            if (display == null || !(display.get("parameters") instanceof List<?> parameters)) continue;
            for (var param : parameters) {
                if (!(param instanceof Map<?,?> row) || !(row.get("name") instanceof String path)) continue;
                Object value = at(arguments,path);
                String origin = Objects.toString(row.get("source"), "");
                if ("DEFAULT".equals(origin) && value == null) continue;
                if (value == null || value instanceof String s && s.isBlank()) return "MISSING_ARGUMENT";
                if ("UPSTREAM".equals(origin) && (!(bindings instanceof Map<?,?> links) || !links.containsKey(path)))
                    return "MISSING_ARGUMENT";
                // A page title, field label or model-proposed filter is not a verified selection.
                if (Set.of("USER","PAGE","DEFAULT").contains(origin) && !confirmedInput
                        && !explicitValue(question,value)) return "MISSING_ARGUMENT";
                if ("FIXED".equals(origin) && usage == null) return "SCOPE_MISMATCH";
            }
        }
        return applicable ? null : "SCOPE_MISMATCH";
    }

    private static boolean explicitValue(String q,Object value) {
        if (q == null || !(value instanceof String || value instanceof Number || value instanceof Boolean)) return false;
        String label = value.toString();
        if (label.isBlank() || label.length() > 200) return false;
        if (!label.matches("[a-zA-Z0-9_-]+")) return q.contains(label);
        return Pattern.compile("(?<![a-zA-Z0-9_-])" + Pattern.quote(label) + "(?![a-zA-Z0-9_-])").matcher(q).find();
    }

    private static final Pattern YEAR_MONTH = Pattern.compile("(?<!\\d)(\\d{4})[-年/.]?(1[0-2]|0?[1-9])月?(?!\\d)");
    // An event day is not a reporting month. Remove it before looking for a separate,
    // explicit period (e.g. a December shipment posted against November's report).
    private static final Pattern EVENT_DAY = Pattern.compile(
            "(?<!\\d)\\d{4}\\s*[-/.]\\s*\\d{1,2}\\s*[-/.]\\s*\\d{1,2}(?!\\d)"
            + "|(?<!\\d)(?:\\d{4}\\s*年\\s*)?\\d{1,2}\\s*月\\s*\\d{1,2}\\s*[日号]"
            + "|(?:上(?:一)?个?|本|这个)(?:自然)?月\\s*\\d{1,2}\\s*[日号]");
    private static YearMonth month(java.util.regex.Matcher match) {
        return YearMonth.of(Integer.parseInt(match.group(1)),Integer.parseInt(match.group(2)));
    }

    // Use the server's instant; a valid timezone only changes the interpretation of a relative date.
    // Without a zone, avoid silently choosing either side of an international month boundary.
    static YearMonth currentMonth(Map<String,Object> input, java.time.Instant instant) {
        if (input != null && input.get("timezone") instanceof String zone && !zone.isBlank()) {
            if (zone.length() > 64) return null;
            try { return YearMonth.from(instant.atZone(java.time.ZoneId.of(zone))); }
            catch (java.time.DateTimeException invalid) { return null; }
        }
        var earliest = YearMonth.from(instant.atOffset(java.time.ZoneOffset.ofHours(-12)));
        var latest = YearMonth.from(instant.atOffset(java.time.ZoneOffset.ofHours(14)));
        return earliest.equals(latest) ? earliest : null;
    }

    // Compare a single unambiguous period only. The separate comparison planner may need a base period.
    static YearMonth singleMonth(String question, YearMonth current) {
        if (question == null) return null;
        String q = java.text.Normalizer.normalize(question,java.text.Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        q = EVENT_DAY.matcher(q).replaceAll(" ");
        if (q.matches("(?s).*(同比|环比|趋势|比较|对比|相比|同期|走势|截至|截止到|逐月|各月|每月|上上个?月|最新.{0,10}上个?月|yoy|mom|trend|compar).*")
                || q.matches("(?s).*月\\s*(?:和|及|与|、|到|至|-|~)\\s*(?:\\d|上|下|本|这|去|今).*")
                || q.matches("(?s).*(?:月|\\d)\\s*[至到~～]\\s*(?:上|下|本|今|去|这|\\d).*")) return null;
        var months = new HashSet<YearMonth>();
        var match = YEAR_MONTH.matcher(q);
        while (match.find()) {
            if (match.group().matches("\\d{5,6}") && q.substring(0,match.start()).matches("(?s).*(?:编号|编码|单号|序号|货号|id)\\s*[:=为是]?\\s*")) continue;
            months.add(month(match));
        }
        if (current != null && q.matches("(?s).*(上(?:一)?个?(?:自然)?月|last month|previous month).*"))
            months.add(current.minusMonths(1));
        if (current != null && q.matches("(?s).*(本月|这个月|this month).*")) months.add(current);
        return months.size() == 1 ? months.iterator().next() : null;
    }

    // Input time is independent of output metric bindings. Never infer a date from a six-digit
    // identifier or replace model inputs. Only verify a single, contract-backed calendar filter.
    record PeriodCheck(YearMonth expected, String error) {}

    PeriodCheck checkPeriod(String name, Map<String,Object> schema, Map<String,Object> args,
                            String question, YearMonth current, ObjectMapper mapper) {
        YearMonth expected = singleMonth(question,current);
        if (expected == null || !(schema.get("properties") instanceof Map<?,?> properties)) return null;
        var hints = calendarHints.getOrDefault(name,Map.of());
        String monthKey = null;
        String yearKey = null;
        for (var entry : properties.entrySet()) {
            if (!(entry.getKey() instanceof String key) || !(entry.getValue() instanceof Map<?,?> spec)) continue;
            String normalized = key.replace("_","").toLowerCase(Locale.ROOT);
            if (normalized.matches(".*(?:id|no|code|type|offset|count|size|flag|index)$")) continue;
            var field = mapper.valueToTree(spec);
            if (hints.containsKey(key) && field instanceof com.fasterxml.jackson.databind.node.ObjectNode obj)
                obj.put("description",(field.path("description").asText("")+" "+hints.get(key)).strip());
            String kind = ReadInputPeriod.kind(key,field);
            if ("year".equals(kind)) {
                if (yearKey != null) return null;
                yearKey = key;
            } else if ("month".equals(kind) || "yearOrMonth".equals(kind)
                    || normalized.equals("month") && kind.isEmpty() && !spec.containsKey("format")
                    && !spec.containsKey("x-reachai-input") && !spec.containsKey("enum")
                    && (String.valueOf(args.get(key)).matches("\\d{4}[-/.]?\\d{2}") || properties.containsKey("year"))) {
                if (monthKey != null || normalized.matches("(?:from|to|start|end|begin).*")) return null;
                monthKey = key;
            }
        }
        if (monthKey == null) return null;
        Object actual = args.get(monthKey);
        if (yearKey != null && !"month".equalsIgnoreCase(monthKey)) return null;
        if (actual == null || actual.toString().isBlank()) return new PeriodCheck(expected,"MISSING_ARGUMENT");
        String value = actual.toString().strip();
        if (yearKey != null && value.matches("\\d{1,2}")) {
            if (args.get(yearKey) == null) return new PeriodCheck(expected,"MISSING_ARGUMENT");
            value = args.get(yearKey) + "-" + value;
        } else if (yearKey != null) return null;
        var supplied = YEAR_MONTH.matcher(value);
        return new PeriodCheck(expected,supplied.matches() && expected.equals(month(supplied)) ? null : "SCOPE_MISMATCH");
    }

    private static Map<?,?> display(Map<?,?> card, Match match) {
        if (match.displayKey() == null || card == null || !(card.get("displayItems") instanceof List<?> items)) return null;
        for (var item : items) if (item instanceof Map<?,?> row && match.displayKey().equals(row.get("key"))
                && match.path().equals(row.get("path")) && match.termKey().equals(row.get("termKey"))) return row;
        return null;
    }

    /** A shared endpoint may serve several displays and several fixed argument combinations. */
    static Map<String,Object> applicableHints(Map<String,Object> hints, List<Match> selected, String usage) {
        if (hints == null || selected.isEmpty()) return hints;
        var applicable = selected.stream().filter(Match::eligible)
                .filter(m -> m.usageKey() == null || m.usageKey().equals(usage)).toList();
        var result = new LinkedHashMap<>(hints);
        if (hints.get("fieldSemantics") instanceof List<?> fields)
            result.put("fieldSemantics",fields.stream().filter(f -> f instanceof Map<?,?> row && applicable.stream()
                    .anyMatch(m -> m.path().equals(row.get("path")) && m.termKey().equals(row.get("termKey")))).toList());
        if (hints.get("metricTerms") instanceof List<?> terms)
            result.put("metricTerms",terms.stream().filter(t -> t instanceof Map<?,?> row && applicable.stream()
                    .anyMatch(m -> m.termKey().equals(row.get("key")))).toList());
        if (hints.get("displayItems") instanceof List<?> items)
            result.put("displayItems",items.stream().filter(d -> d instanceof Map<?,?> row && applicable.stream()
                    .anyMatch(m -> m.displayKey() != null && m.displayKey().equals(row.get("key")))).toList());
        return result;
    }

    private static Object at(Map<?,?> root, String path) {
        Object value = root;
        for (var key : path.split("\\.")) value = value instanceof Map<?,?> map ? map.get(key) : null;
        return value;
    }

    String verify(String name, List<Match> selected, String usage, Map<String,Object> hints, Map<String,Object> output,
                  boolean complete, String originalList, Set<?> evidence) {
        if (selected.isEmpty()) return null;
        var card = cards.get(name);
        if (card == null || hints == null || !Objects.equals(card.get("semanticRevision"), hints.get("semanticRevision")))
            return "SOURCE_CHANGED";
        if (output == null) return "SCHEMA_MISMATCH";
        if (!complete || incomplete(output)) return "INCOMPLETE";
        if (failedEnvelope(output)) return "FAILED";
        for (var match : selected) {
            if (!match.eligible() || match.usageKey() != null && !match.usageKey().equals(usage)) continue;
            if (!(hints.get("fieldSemantics") instanceof List<?> fields)
                    || fields.stream().noneMatch(f -> f instanceof Map<?,?> row && match.path().equals(row.get("path"))
                    && match.termKey().equals(row.get("termKey")) && row.containsKey("metricName")
                    && match.unit().equals(row.get("unit")))) return "SOURCE_CHANGED";
            if (match.displayKey() != null && !Objects.equals(display(card,match), display(hints,match))) return "SOURCE_CHANGED";
            String path = match.path();
            if (originalList != null && path.startsWith(originalList + ".")) path = "items[]" + path.substring(originalList.length());
            int marker = path.indexOf("[].");
            if (marker >= 0 && at(output,path.substring(0,marker)) instanceof List<?> rows && rows.isEmpty())
                return empty(output) ? "EMPTY" : "INCOMPLETE";
            if (!evidence.contains(match.path())) return "SCHEMA_MISMATCH";
            // A scalar in a nested object may carry its own unit, distinct from the envelope's.
            int dot = path.lastIndexOf('.');
            if (dot > 0 && marker < 0 && at(output,path.substring(0,dot)) instanceof Map<?,?> owner) {
                if (incomplete(owner)) return "INCOMPLETE";
                for (String key : List.of("unit","uom","currency","unitName","单位"))
                    if (owner.containsKey(key) && !match.unit().equals(owner.get(key))) return "SCOPE_MISMATCH";
            }
        }
        return "SUCCESS";
    }

    static List<Map<String,Object>> verified(Map<String,Object> hints, Object paths, List<Match> selected) {
        if (!(paths instanceof Collection<?> keys) || hints == null
                || !(hints.get("fieldSemantics") instanceof List<?> fields)) return List.of();
        var facts = new ArrayList<Map<String,Object>>();
        for (var item : fields) {
            if (!(item instanceof Map<?,?> field) || !keys.contains(field.get("path")) || !field.containsKey("termKey")) continue;
            var fact = new LinkedHashMap<String,Object>();
            for (String key : List.of("path","termKey","unit")) if (field.get(key) instanceof String s) fact.put(key,s);
            selected.stream().filter(m -> m.eligible() && m.path().equals(field.get("path")) && m.displayKey() != null)
                    .findFirst().ifPresent(m -> fact.put("displayKey",m.displayKey()));
            facts.add(fact);
            if (facts.size() == 8) break;
        }
        return facts;
    }

    static String outcome(boolean success, boolean pending, String error, Map<String,Object> output) {
        if (!success) return switch (Objects.toString(error,"")) {
            case "MCP_TOOL_ACL_DENIED", "ACCESS_DENIED", "PERMISSION_DENIED", "FORBIDDEN", "HTTP_403" -> "DENIED";
            case "MCP_TOOL_NOT_VISIBLE", "MCP_APPROVAL_TOOL_CHANGED", "CAPABILITY_VERSION_CHANGED" -> "SOURCE_CHANGED";
            default -> "FAILED";
        };
        if (pending) return "PENDING";
        if (output == null) return "INCOMPLETE";
        if (failedEnvelope(output)) return "FAILED";
        if (incomplete(output) || output.get("data") instanceof Map<?,?> data && incomplete(data)) return "INCOMPLETE";
        return empty(output) ? "EMPTY" : "SUCCESS";
    }

    private static boolean failedEnvelope(Map<?,?> output) {
        return Boolean.FALSE.equals(output.get("success"))
                || output.containsKey("code") && (output.containsKey("success") || output.containsKey("message"))
                && !Set.of("0","200","SUCCESS","OK").contains(String.valueOf(output.get("code")));
    }

    private static boolean incomplete(Map<?,?> data) {
        return VerifiedReadPages.incomplete(data) || Boolean.TRUE.equals(data.get("summaryOnly"))
                || Boolean.TRUE.equals(data.get("_summaryOnly")) || Boolean.FALSE.equals(data.get("complete"));
    }

    static boolean hasValues(Map<?,?> output) {
        if (output == null || output.isEmpty() || failedEnvelope(output) || incomplete(output)) return false;
        // A legacy SDK may wrap a JSON envelope as one scalar data field. Only a complete
        // success envelope can attest its period. Do not change the output or call status.
        Map<?,?> evidence = BusinessArgumentDependencies.evidence(output);
        Object body = evidence.containsKey("data") ? evidence.get("data") : evidence;
        if (body instanceof Map<?,?> values) return !values.isEmpty() && !empty(values)
                && !failedEnvelope(values) && !incomplete(values)
                && values.values().stream().anyMatch(BusinessMetricChecks::nonEmpty);
        return nonEmpty(body);
    }

    private static boolean nonEmpty(Object value) {
        if (value instanceof Collection<?> rows) return !rows.isEmpty();
        if (value instanceof Map<?,?> map) return !map.isEmpty();
        if (!(value instanceof String text)) return value != null;
        String scalar = text.strip();
        return !scalar.isEmpty() && !scalar.equalsIgnoreCase("null")
                && !scalar.startsWith("{") && !scalar.startsWith("[");
    }

    private static boolean empty(Map<?,?> output) {
        var body = output.get("data") instanceof Map<?,?> nested ? nested : output;
        int lists = 0;
        for (var entry : body.entrySet()) {
            String key = Objects.toString(entry.getKey(), "");
            if (Set.of("data","items","list","records","rows").contains(key) && entry.getValue() instanceof List<?> rows) {
                if (!rows.isEmpty()) return false;
                lists++;
            } else if (Set.of("total","totalCount","totalElements").contains(key)) {
                if (!"0".equals(Objects.toString(entry.getValue()))) return false;
            } else if (!Set.of("code","success","message","status","page","pageNo","pageSize","size","hasNext","hasMore",
                    "complete","nextCursor","nextPageToken","truncated","partial").contains(key)) return false;
        }
        return lists == 1;
    }

    static String notice(String outcome) {
        return switch (outcome) {
            case "DENIED" -> "业务系统明确拒绝本次访问，按允许披露的范围说明限制。";
            case "EMPTY" -> "本次查询范围内没有返回记录，不能推断数值为零。";
            case "AMBIGUOUS" -> "可用来源存在不同口径，请只追问会影响答案的范围、对象或统计方式。";
            case "MISSING_ARGUMENT" -> "缺少该指标要求的输入条件，请核实必要条件，不能猜测。";
            case "SCOPE_MISMATCH" -> "该查询与指定口径不符，不能代答。请核实口径或询问是否改查可用口径。";
            case "SOURCE_CHANGED" -> "本次无法核实原有来源或版本，请重新查找后核对。";
            case "SCHEMA_MISMATCH" -> "返回字段、时间、数值或单位未能核实，不能当作零或该口径的答案。";
            case "INCOMPLETE" -> "本次返回结果不完整或范围未核实，请勿作为完整统计结果。";
            case "FAILED", "UNAVAILABLE" -> "本次查询未完成，暂时无法核实结果。";
            default -> "";
        };
    }
}
