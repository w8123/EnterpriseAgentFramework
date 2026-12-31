package com.enterprise.ai.common.analytics;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Local, deterministic preference for exact, contract-attested fields. Inputs are already scoped
 * by the caller. No discovery, grants, network access or model-generated parameter values here.
 */
public final class MetricSelection {
    private MetricSelection() {}

    public record Match(String name, String termKey, String path, String displayKey, String usageKey,
                        String unit, String reason) {
        public boolean eligible() { return "DISPLAY_MATCH".equals(reason) || "FIELD_MATCH".equals(reason); }
        public Map<String,Object> diagnostic() {
            var row = new LinkedHashMap<String,Object>();
            row.put("name", name);
            row.put("reason", reason);
            row.put("termKey", termKey);
            row.put("path", path);
            if (displayKey != null) row.put("displayKey", displayKey);
            return row;
        }
    }

    private record Candidate(String name, Map<?,?> field, Map<?,?> display, boolean clarify, int score) {
        String property(String key) { return Objects.toString(display.get(key), Objects.toString(field.get(key), "")); }
        List<String> scope() {
            return List.of(property("termKey"), property("object"), property("unit"), property("timeGrain"),
                    property("timeScope"), property("scope"), property("aggregation"), property("purpose"),
                    Objects.toString(display.get("usageKey"), ""));
        }
        Match match(String reason) {
            return new Match(name, property("termKey"), property("path"), (String) display.get("key"),
                    (String) display.get("usageKey"), property("unit"), reason);
        }
    }

    private static final Pattern SPACES = Pattern.compile("[\\s\\p{Z}]+");
    private static final Pattern EXPLICIT_SCOPE = Pattern.compile("(?:统计范围|查询范围|范围|scope)\\s*(?:为|是|[:：=])\\s*([^\\s,，。?？、]{1,80})");
    private static final Pattern MONTH = Pattern.compile("(?:^|[^0-9])(?:20\\d\\d[-/]\\d{1,2}|\\d{1,2}月)");
    private static String norm(Object value) {
        return value instanceof String s ? SPACES.matcher(s.strip().toLowerCase(Locale.ROOT)).replaceAll(" ") : "";
    }

    private static boolean contains(String q, String value) {
        if (value.length() < 2) return false;
        // Avoid matching a short English name in an unrelated word.
        for (int i = q.indexOf(value); i >= 0; i = q.indexOf(value, i + 1)) {
            int end = i + value.length();
            if (i > 0 && word(value.charAt(0)) && word(q.charAt(i - 1))) continue;
            if (end < q.length() && word(value.charAt(value.length() - 1)) && word(q.charAt(end))) continue;
            return true;
        }
        return false;
    }

    private static boolean word(char c) { return c < 128 && Character.isLetterOrDigit(c); }

    private static boolean any(String q, String... words) {
        for (var word : words) if (contains(q, word)) return true;
        return false;
    }

    private static List<?> list(Object value) { return value instanceof List<?> rows ? rows : List.of(); }

    public static List<Match> select(Collection<String> topics, Map<String,? extends Map<?,?>> visibleCards) {
        var result = new LinkedHashSet<Match>();
        if (visibleCards.isEmpty()) return List.of();
        for (var topic : topics) {
            var q = norm(topic);
            if (q.isEmpty()) continue;
            var byPhrase = new LinkedHashMap<String,List<Candidate>>();
            visibleCards.forEach((name, card) -> {
                if (!(card.get("semanticRevision") instanceof Number)) return;
                var indexed = new HashMap<Object,List<Map<?,?>>>();
                for (var item : list(card.get("displayItems"))) if (item instanceof Map<?,?> row)
                    indexed.computeIfAbsent(row.get("path"), ignored -> new ArrayList<>()).add(row);
                for (var field : list(card.get("fieldSemantics"))) {
                    if (!(field instanceof Map<?,?> f) || !(f.get("termKey") instanceof String key)
                            || !(f.get("path") instanceof String path) || !f.containsKey("metricName")) continue;
                    var displays = indexed.get(path);
                    if (displays == null) add(byPhrase, q, name, f, Map.of());
                    else for (var display : displays)
                        if (key.equals(display.get("termKey"))) add(byPhrase, q, name, f, display);
                }
            });
            // A shorter label nested in a more specific metric is not a second requested fact.
            for (var entry : byPhrase.entrySet()) {
                String label = entry.getKey();
                boolean nested = byPhrase.keySet().stream().anyMatch(other -> other.length() > label.length()
                        && other.contains(label) && !contains(q.replace(other, " "), label));
                var candidates = entry.getValue();
                int best = candidates.stream().mapToInt(Candidate::score).max().orElse(-1);
                boolean ambiguous = candidates.stream().filter(c -> c.score == best)
                        .map(Candidate::scope).distinct().limit(2).count() > 1;
                for (var c : candidates) result.add(c.match(nested || c.score < 0 || c.score != best
                        ? "SCOPE_MISMATCH" : ambiguous || c.clarify ? "AMBIGUOUS" : c.display.isEmpty() ? "FIELD_MATCH" : "DISPLAY_MATCH"));
            }
        }
        return List.copyOf(result);
    }

    private static void add(Map<String,List<Candidate>> target, String q, String name, Map<?,?> field, Map<?,?> display) {
        var labels = new ArrayList<>(list(field.get("metricAliases")).stream().map(MetricSelection::norm).toList());
        labels.add(norm(field.get("metricName")));
        labels.add(norm(field.get("label")));
        String phrase = labels.stream().filter(label -> contains(q, label))
                .max(Comparator.comparingInt(String::length)).orElse("");
        String title = norm(display.get("title"));
        if (phrase.isEmpty() && contains(q, title)) phrase = title;
        if (phrase.isEmpty()) return;
        String rest = q.replace(phrase, " ");
        String purpose = Objects.toString(display.get("purpose"), "");
        String aggregation = norm(display.get("aggregation"));
        boolean page = any(rest, "卡片", "页面", "看板", "大屏", "dashboard", "card");
        boolean list = any(rest, "列表", "明细", "list");
        boolean avg = any(rest, "平均", "均值", "月均", "average", "mean");
        boolean meanSource = any(aggregation, "avg","average","mean","平均","均值","月均");
        boolean implicitMean = meanSource && !avg && !list && !any(phrase,"平均","均值","月均","average","mean");
        boolean cumulative = any(rest, "累计", "累积", "cumulative");
        boolean monthly = MONTH.matcher(rest).find() || any(rest, "上月", "上个月", "上一个自然月", "上一自然月",
                "本月", "这个月", "当月", "月度", "last month", "previous month", "this month");
        boolean targetOnly = any(rest, "目标值", "目标数", "目标", "target value");
        boolean targetSource = "TARGET".equals(purpose) || Boolean.TRUE.equals(field.get("targetMetric"));
        boolean trend = any(rest, "走势", "趋势", "折线图", "柱状图", "trend");
        boolean yoy = any(rest, "同比", "yoy");
        boolean mom = any(rest, "环比", "mom");
        String scope = norm(display.get("scope"));
        var explicit = EXPLICIT_SCOPE.matcher(rest);
        boolean conflict = page && !list && !trend && !yoy && !mom && !targetOnly && !Set.of("VALUE","SUMMARY").contains(purpose)
                || (list && !"LIST".equals(purpose))
                || (avg && !meanSource)
                || trend != "TREND".equals(purpose)
                || !trend && (yoy || mom) && !(yoy && "YOY".equals(purpose) || mom && "MOM".equals(purpose))
                || !yoy && "YOY".equals(purpose) || !mom && "MOM".equals(purpose)
                || !targetOnly && targetSource && !any(phrase, "目标","target")
                || explicit.find() && !scope.equals(explicit.group(1))
                || monthly && field.containsKey("timeGrain") && !"MONTH".equals(field.get("timeGrain"))
                || !cumulative && "CUMULATIVE".equals(field.get("timeScope")) && !any(phrase,"累计","累积","cumulative")
                || cumulative && !"CUMULATIVE".equals(field.get("timeScope"))
                || targetOnly && !targetSource;
        int score = contains(q, title) && !phrase.equals(title) ? 4 : 0;
        if (contains(q, scope)) score += 8;
        if (contains(q, norm(display.get("pageTitle")))) score += 8;
        if (contains(q, aggregation)) score += 4;
        if (list(field.get("objectNames")).stream().map(MetricSelection::norm).anyMatch(n -> contains(q,n))) score += 8;
        if (avg && !aggregation.isBlank()) score += 4;
        target.computeIfAbsent(phrase, ignored -> new ArrayList<>())
                .add(new Candidate(name, field, display, implicitMean, conflict ? -1 : score));
    }
}
