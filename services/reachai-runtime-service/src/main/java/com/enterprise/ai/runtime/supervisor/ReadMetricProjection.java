package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.common.analytics.MetricConditions;
import com.enterprise.ai.runtime.execution.interaction.ReadPaths;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** One pinned read. The planner receives only fields, never the reference, its values or the final result. */
record ReadMetricProjection(String reference, List<String> fields) {
    record Column(String term, String timeArg) {}
    record Pair(String operation, String currentPath, String name, String path) {
        boolean matches(JsonNode args) {
            return operation.equals(args.path("operation").asText()) && currentPath.equals(args.at("/current/path").asText())
                    && name.equals(args.at("/baseline/name").asText()) && path.equals(args.at("/baseline/path").asText());
        }
    }

    // Local-only metadata. An ambiguous declaration must never authorize another query.
    static Map<String,Column> columns(Object card) {
        if (!(card instanceof Map<?,?> metadata) || !(metadata.get("fieldSemantics") instanceof List<?> declarations))
            return Map.of();
        var columns = new LinkedHashMap<String,Column>();
        var seen = new java.util.HashSet<String>();
        for (var declaration : declarations) {
            if (!(declaration instanceof Map<?,?> row) || !(row.get("path") instanceof String path) || !safePath(path)) continue;
            if (!seen.add(path)) { columns.remove(path); continue; }
            if (!(row.get("termKey") instanceof String term) || term.isBlank()) continue;
            String time = row.get("timeArg") instanceof String value ? value : null;
            if (row.containsKey("timeArg") && (time == null || !safePath(time) || time.contains("[]"))) continue;
            if (columns.size() < 128) columns.put(path, new Column(term,time));
        }
        return Map.copyOf(columns);
    }

    // An ordinary lookup mentioning a date or a goal must not grant another read. These phrases only narrow
    // the available operations. Authorization and exact pair matching are independent of user or model text.
    private static final Pattern INTERACTION = Pattern.compile(
            "表格|卡片|明细|图表|柱形图|条形图|柱状图|折线图|不要|不需要|无需|不用|"
                    + "\\b(?:table|card|chart|details|without|skip|avoid|not)\\b");
    private static final Pattern CHANGE = Pattern.compile(
            "变化|变动|增减|增幅|降幅|差值|相差|差(?:了)?多少|[多少]了多少|对比|比较|"
                    + "\\b(?:change|compare|difference|versus|vs)\\b");
    private static final Pattern PREVIOUS = Pattern.compile(
            "上(?:一)?(?:个)?(?:月|季|日|期)|前一期|昨日|昨天|\\b(?:last|previous) (?:month|quarter|day|period)\\b");
    private static final Pattern PRIOR_YEAR = Pattern.compile("去年同期|上年同期|\\b(?:last year|year ago)\\b");
    private static final Pattern GOAL = Pattern.compile(
            "达标|达成|完成率|完成度|完成进度|还差|缺口|目标.{0,24}(?:差|完成|进度|实现|对比|相比)|"
                    + "(?:距离|达到|完成|实现|能否达到).{0,24}目标|\\b(?:progress|(?:meet|against|reach|towards?).{0,24}(?:target|goal))\\b");
    private static final Pattern FORECAST = Pattern.compile(
            "预计|预测|预估|估计|推算|测算|年末|年底|能否|能不能|能达标|\\b(?:project|forecast|estimate|will)\\b");

    static List<String> comparisons(String question) {
        if (question == null) return List.of();
        String q = question.toLowerCase(java.util.Locale.ROOT);
        if (INTERACTION.matcher(q).find()) return List.of();
        var result = new java.util.ArrayList<String>();
        boolean change = CHANGE.matcher(q).find();
        boolean compared = change || q.contains("相比") || q.matches("(?s).*(?:比|较)\\s*(?:上|前|昨|去年).*");
        if (q.contains("同比") || q.matches("(?s).*\\b(?:yoy|year[- ]over[- ]year)\\b.*")
                || compared && PRIOR_YEAR.matcher(q).find()) result.add("YOY");
        if (q.contains("环比") || q.matches("(?s).*\\b(?:mom|qoq|month[- ]over[- ]month)\\b.*")
                || compared && PREVIOUS.matcher(q).find()) result.add("MOM");
        if (GOAL.matcher(q).find()) {
            result.add("PROGRESS");
            if (FORECAST.matcher(q).find()) result.add("PROJECT");
        } else if (change && result.isEmpty()) result.add("CHANGE");
        return result;
    }

    // Compare before executing. Only a published time argument can be excluded from either filter set.
    static boolean sameScope(Map<String,Object> first, Column current, Map<String,Object> next, Column baseline) {
        if (current == null || baseline == null) return false;
        var left = filters(first,current.timeArg());
        var right = filters(next,baseline.timeArg());
        return left != null && left.equals(right);
    }

    private static Map<?,?> filters(Map<?,?> arguments, String time) {
        if (time == null) return arguments;
        var copy = new LinkedHashMap<Object,Object>(arguments);
        int dot = time.indexOf('.');
        String name = dot < 0 ? time : time.substring(0,dot);
        Object removed = copy.remove(name);
        if (dot >= 0) {
            if (!(removed instanceof Map<?,?> child)) return null;
            var nested = filters(child,time.substring(dot+1));
            if (nested == null) return null;
            if (!nested.isEmpty()) copy.put(name,nested);
        } else if (!(removed instanceof String || removed instanceof Number)) return null;
        return copy;
    }

    private static final Pattern FIELD = Pattern.compile("[\\p{L}_][\\p{L}0-9_-]*(?:\\[\\])?");

    static ReadMetricProjection from(Map<String,Object> payload) {
        if (!Boolean.TRUE.equals(payload.get("success")) || Boolean.TRUE.equals(payload.get("approvalPending"))
                || Boolean.TRUE.equals(payload.get("truncated")) || !"OBSERVED".equals(payload.get("_factType"))
                || !(payload.get("_resultRef") instanceof String ref) || ref.isBlank()
                || !(payload.get("_metricFields") instanceof List<?> paths)) return null;
        var allowed = paths.stream().filter(String.class::isInstance).map(String.class::cast)
                .filter(ReadMetricProjection::safePath).distinct().limit(128).toList();
        return allowed.isEmpty() ? null : new ReadMetricProjection(ref, allowed);
    }

    private static boolean safePath(String path) {
        if (path.length() > 300) return false;
        for (var key : path.split("\\.", -1))
            if (!FIELD.matcher(key).matches() || ReadPaths.privateName(key)) return false;
        return true;
    }

    Map<String,Object> bind(ObjectMapper mapper, JsonNode args, String question, ReadMetricProjection baseline) {
        var call = new LinkedHashMap<String,Object>();
        call.put("operation", args.get("operation").textValue());
        for (String role : List.of("current","baseline")) {
            if (!args.has(role)) continue;
            String path = args.path(role).path("path").textValue();
            var source = "current".equals(role) ? this : baseline;
            if (source == null || path == null || !source.fields.contains(path)) return null;
            call.put(role, Map.of("resultRef", source.reference, "path", path));
        }
        if (args.has("options")) {
            var options = mapper.convertValue(args.get("options"), new TypeReference<Map<String,Object>>() {});
            if (!MetricConditions.matchesQuestion(options, question)) return null;
            call.put("options", options);
        }
        return call;
    }

    static String answer(ObjectMapper mapper, String output, String operation) {
        if (output == null) return null;
        try {
            JsonNode payload = mapper.readerFor(JsonNode.class).with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .readTree(output);
            var r = payload.path("result");
            String type = "PROJECT".equals(operation) ? "PROJECTION_WITH_ASSUMPTION" : "COMPUTED";
            if (!payload.path("success").asBoolean(false) || !type.equals(payload.path("factType").asText())
                    || !operation.equals(r.path("operation").asText())) return null;
            String unit = text(r, "unit");
            String to = text(r,"to"), from = r.has("baselineTime") ? to : text(r,"from");
            String header = text(r,"metric") + "（" + from + (from.equals(to) ? "" : " 至 " + to) + "）";
            return header + switch (operation) {
                case "SUM" -> "共 " + number(r,"count") + " 期，合计 " + number(r,"sum") + unit + "。";
                case "CHANGE", "MOM", "YOY" -> "本期 " + number(r,"current") + unit + "，基期 "
                        + text(r,"baselineTime") + " 为 " + number(r,"baseline") + unit + "，"
                        + ("MOM".equals(operation) ? "环比" : "YOY".equals(operation) ? "同比" : "")
                        + change(r,unit) + "。";
                case "TREND" -> trend(r, unit);
                case "RANK" -> ranking(r, unit);
                case "STREAK" -> streak(r, unit);
                case "PROGRESS" -> "实际 " + number(r,"actual") + unit + "，" + text(r,"targetTime")
                        + " 目标 " + number(r,"target") + unit + "，实际占目标 " + number(r,"progressPercent")
                        + "%，目标减实际为 " + number(r,"gap") + text(r,"gapUnit") + met(r) + "。" + calendar(r);
                case "PROJECT" -> project(r,unit);
                default -> throw new IllegalArgumentException();
            };
        } catch (IOException | IllegalArgumentException invalid) {
            return null;
        }
    }

    private static String change(JsonNode r, String unit) {
        return "变化 " + number(r,"change") + text(r,"changeUnit")
                + (r.has("relativePercent") ? "，净变化 " + number(r,"difference") + unit : "");
    }

    private static String trend(JsonNode r, String unit) {
        String direction = switch (text(r,"direction")) {
            case "UP" -> "上升";
            case "DOWN" -> "下降";
            case "MIXED" -> "有升有降";
            case "FLAT" -> "持平";
            default -> throw new IllegalArgumentException();
        };
        return "共 " + number(r,"count") + " 期，" + direction + "。首期 " + number(r,"first") + unit
                + "，末期 " + number(r,"last") + unit + "，首尾" + change(r,unit)
                + (r.has("mean") ? "。各期算术平均 " + number(r,"mean") + unit + "，" : "。")
                + "峰值 " + number(r,"peak") + unit
                + periods(r.path("peakTimes")) + "，谷值 " + number(r,"trough") + unit + periods(r.path("troughTimes")) + "。";
    }

    private static String periods(JsonNode times) {
        if (!times.isArray() || times.isEmpty()) throw new IllegalArgumentException();
        var labels = new java.util.StringJoiner("、");
        for (int i = 0; i < Math.min(times.size(), 4); i++) labels.add(times.get(i).textValue());
        return "（" + labels + (times.size() > 4 ? " 等 " + times.size() + " 期" : "") + "）";
    }

    private static String ranking(JsonNode r, String unit) {
        var rows = r.path("ranking");
        if (!rows.isArray() || rows.isEmpty()) throw new IllegalArgumentException();
        var answer = new StringBuilder("按数值").append("ASC".equals(text(r,"order")) ? "升序" : "降序")
                .append("排列，共 ").append(rows.size()).append(" 项").append(rows.size() > 12 ? "，仅列出前 12 项。" : "。");
        for (int i = 0; i < Math.min(rows.size(), 12); i++) {
            var row = rows.get(i);
            answer.append("\n- 第 ").append(number(row,"rank")).append(" 名，").append(text(row,"label"))
                    .append("，").append(number(row,"value")).append(unit);
        }
        return answer.toString();
    }

    private static String streak(JsonNode r, String unit) {
        String result = switch (text(r,"status")) {
            case "MET" -> "已满足";
            case "NOT_MET" -> "未满足";
            case "UNKNOWN" -> "还需向前补查，尚不能确认是否满足";
            default -> throw new IllegalArgumentException();
        };
        return "按“" + condition(r,"condition") + " " + number(r,"threshold") + unit + "”这一比较条件，"
                + "截至末期" + (r.path("atLeast").asBoolean() ? "至少" : "") + "连续 " + number(r,"streak")
                + " 期符合，" + result + "连续 " + number(r,"minPeriods") + " 期的要求。该条件仅用于比较。";
    }

    private static String project(JsonNode r, String unit) {
        String body = "年初至今实际 " + number(r,"actual") + unit + "。假设剩余 " + number(r,"periodsRemaining")
                + " 期每期均在近 " + number(r,"window") + " 期均值 " + number(r,"mean") + unit
                + " 基础上调整 " + number(r,"assumptionPercent") + "%，不复利，预计每期 "
                + number(r,"projectedPerPeriod") + unit + "，年末预计合计 " + number(r,"projectedTotal") + unit + "。";
        if (r.has("target")) body += "年度目标 " + number(r,"target") + unit + "，目标减预计值为 "
                + number(r,"gap") + unit + "。若要达到目标，剩余各期均值需"
                + (r.has("requiredCondition") ? condition(r,"requiredCondition") : "等于")
                + " " + number(r,"requiredPerPeriod") + unit + "。";
        if (r.has("met")) body += r.path("met").asBoolean() ? "按此假设预计达标。" : "按此假设预计未达标。";
        if (r.has("progressPercent")) body += "实际占目标 " + number(r,"progressPercent") + "%。";
        return body + calendar(r) + "预测仅供情景分析，不代表实际完成或承诺。";
    }

    private static String calendar(JsonNode r) {
        if (!r.has("timeProgressPercent")) return "";
        return text(r,"timeProgressBasis") + "时间进度 " + number(r,"timeProgressPercent") + "%"
                + (r.has("progressGapPoints") ? "，实际占目标比例减时间进度为 " + number(r,"progressGapPoints") + " 个百分点" : "")
                + "。";
    }

    private static String condition(JsonNode r, String key) {
        return switch (text(r,key)) {
            case "GE" -> "大于等于";
            case "GT" -> "大于";
            case "LE" -> "小于等于";
            case "LT" -> "小于";
            default -> throw new IllegalArgumentException();
        };
    }

    private static String met(JsonNode r) {
        return !r.has("met") ? "" : r.path("met").asBoolean() ? "，达到目标" : "，未达到目标";
    }

    private static String number(JsonNode r, String key) {
        if (!r.path(key).isNumber()) throw new IllegalArgumentException();
        var value = r.get(key).decimalValue().stripTrailingZeros();
        if (value.scale() > 6 && !key.equals("threshold") && !key.equals("assumptionPercent"))
            return "约 " + value.round(new java.math.MathContext(10)).stripTrailingZeros().toPlainString();
        return value.toPlainString();
    }

    private static String text(JsonNode r, String key) {
        if (!r.path(key).isTextual()) throw new IllegalArgumentException();
        // Labels are untrusted row values. Do not let them create links, formatting, markup or new lines.
        return r.get(key).textValue().replaceAll("[\\p{C}\\p{Zl}\\p{Zp}]", " ")
                .replaceAll("([\\\\`*_\\[\\]<>~|])", "\\\\$1");
    }
}
