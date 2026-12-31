package com.enterprise.ai.runtime.execution.interaction;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.enterprise.ai.runtime.execution.interaction.ReadValidationException.Rule.INPUT_RANGE;

/** The browser submits canonical calendar values. Only a server-side contract chooses their wire format. */
public final class ReadInputPeriod {
    private ReadInputPeriod() {}
    private static final Pattern DATE = Pattern.compile("yyyy[-/.]?mm[-/.]?dd|年月日", Pattern.CASE_INSENSITIVE);
    private static final Pattern MONTH = Pattern.compile("yyyy[-/.]?mm(?![-/.]?dd)|年月(?!日)|年-月|所属月份|归属月份", Pattern.CASE_INSENSITIVE);
    private static final Pattern YEAR = Pattern.compile("yyyy(?![-/.]?(?:mm|q))|年份|年度或月份", Pattern.CASE_INSENSITIVE);
    private static final Pattern EITHER = Pattern.compile("(?:年-?月|月份)(?:/|或)年|年(?:度|份)?(?:/|或)(?:年-?)?月");
    private static final Pattern QUARTER = Pattern.compile("yyyy[-/]?q|季度", Pattern.CASE_INSENSITIVE);
    private static final Set<String> KINDS = Set.of("month", "date", "year", "quarter", "yearOrMonth");

    public static boolean calendar(String kind) { return KINDS.contains(kind); }

    public static String kind(String key, JsonNode schema) {
        String type = schema.path("type").asText("string");
        if (!"string".equals(type) && !"integer".equals(type)) return "";
        String format = schema.path("x-reachai-input").asText(schema.path("format").asText(""));
        String name = key.replace("_", "").toLowerCase(Locale.ROOT);
        String text = schema.path("description").asText("");
        String kind = switch (format.toLowerCase(Locale.ROOT)) {
            case "date", "yyyy-mm-dd", "yyyymmdd" -> "date";
            case "month", "year-month", "yyyy-mm", "yyyymm" -> "month";
            case "year", "yyyy" -> "year";
            case "yearormonth", "year-or-month" -> "yearOrMonth";
            case "quarter", "year-quarter", "yyyy-q" -> "quarter";
            case "" -> infer(name, text);
            default -> "";
        };
        if ("integer".equals(type) && !"year".equals(kind)
                && (!compact(schema) || !Set.of("date","month").contains(kind))) return "";
        return kind;
    }

    private static String infer(String name, String text) {
        if (text.matches("(?is).*(?:hh:mm|时分秒|时间戳|timestamp|相对月份).*")) return "";
        boolean month = MONTH.matcher(text).find(), year = YEAR.matcher(text).find();
        if (DATE.matcher(text).find()) return month || year ? "" : "date";
        if (EITHER.matcher(text).find()) return "yearOrMonth";
        if (month) return year ? "yearOrMonth" : "month";
        if (QUARTER.matcher(text).find()) return year ? "" : "quarter";
        if (year || name.matches("(?:start|end|from|to|begin)?year")) return "year";
        if (name.matches("(?:start|end|from|to|begin)?(?:yearmonth|yyyymm|ym)")) return "month";
        if (text.matches("(?:开始|结束|查询)?月份(?:[，,（(].*)?") && !text.matches(".*(?:传参为|仅月|1[-~至]12).*")) return "month";
        if (name.matches("(?:start|end|from|to|begin)?date")) return "date";
        return "";
    }

    public static boolean compact(JsonNode schema) {
        return schema.path("format").asText("").matches("(?i)yyyyMM(?:dd)?")
                || schema.path("description").asText("").matches("(?is).*\\byyyyMM(?:dd)?\\b.*");
    }

    public static void check(String kind, String text, Map<?,?> field) {
        try {
            if (!text.matches("(?!0000)[0-9]{4}(?:-[0-9]{2}(?:-[0-9]{2})?|-Q[1-4])?")) throw invalid();
            switch (kind) {
                case "date" -> LocalDate.parse(text);
                case "month" -> YearMonth.parse(text);
                case "yearOrMonth" -> { if (text.length() != 4) YearMonth.parse(text); }
                case "year" -> { if (text.length() != 4) throw invalid(); }
                case "quarter" -> { if (!text.matches("[0-9]{4}-Q[1-4]")) throw invalid(); }
                default -> throw invalid();
            }
        } catch (DateTimeException ex) {
            throw invalid();
        }
        if (field.get("min") instanceof String min && text.compareTo(min) < 0
                || field.get("max") instanceof String max && text.compareTo(max) > 0) throw invalid();
    }

    public static Object wire(String kind, String text, Map<?,?> field) {
        check(kind, text, field);
        if (Boolean.TRUE.equals(field.get("compact"))) text = text.replace("-", "");
        if (Boolean.TRUE.equals(field.get("numericQuarter"))) text = text.replace("-Q", "-");
        if ("integer".equals(field.get("type"))) return Long.valueOf(text);
        return text;
    }

    private static ReadValidationException invalid() { return new ReadValidationException(INPUT_RANGE); }
}
