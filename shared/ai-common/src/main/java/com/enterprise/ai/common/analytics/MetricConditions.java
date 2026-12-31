package com.enterprise.ai.common.analytics;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Guard optional model-selected numbers against the current user message. These remain conditions, never observations. */
public final class MetricConditions {
    private MetricConditions() {}

    private static final Pattern PREFIX = Pattern.compile("(?:(?:[+负正-]\\s*)?百分之(?:\\s*[+负正-])?|[+负正-])$");
    private static final Pattern PERCENT = Pattern.compile("(?i)^(?:%|percent(?![a-z]|\\s+points?))");
    private static final Pattern PART_BEFORE = Pattern.compile("(?:[0-9][,eE]|[+负正-]|百分之)$");
    private static final Pattern PART_AFTER = Pattern.compile("^(?:,[0-9]|[eE][+-]?[0-9])");
    private static final Pattern PERIOD = Pattern.compile("(?i)^(个\\s*)?(季度|周期|星期|工作日|期|天|周|日|月|季|年"
            + "|(?:consecutive\\s+)?(?:days?|weeks?|months?|quarters?|years?|periods?)\\b)");
    private static final Pattern PERIOD_CONTEXT = Pattern.compile("(?:近|连续|过去|此前|前|后|最近的|过去的|至少|最少|每)$");
    private static final Pattern THRESHOLD = Pattern.compile(
            "(?i)(?:达到|达|大于|小于|高于|低于|少于|多于|等于|超过|超出|超|不足|至少|至多|下限|上限|阈值|门槛|[<>=≥≤]"
                    + "|\\b(?:at least|at most|above|below|over|under|greater than|less than|threshold(?: of)?))"
                    + "\\s*(?:设为|为|是|了|[:：])?$");
    private static final Pattern COMPARISON = Pattern.compile("^(?:%|[\\p{IsHan}]{0,3})\\s*(?:以上|以下|以内|以外)");
    private static final Pattern DROP = Pattern.compile(
            "(?iu)(?:下降|下调|减少|降低|下滑|降幅|回落|缩减|下跌|低|少|(?:decrease|drop|decline|reduce)(?:d)?(?: by)?)"
                    + "\\s*了?$");

    public static boolean matchesQuestion(Map<?,?> options, String question) {
        if (options == null || options.isEmpty()) return true;
        String input = question == null ? "" : MetricNumeral.normalize(question);
        for (String key : List.of("threshold","assumptionPercent","window","minPeriods")) {
            if (!options.containsKey(key)) continue;
            if (!(options.get(key) instanceof Number value) || value.toString().length() > 80) return false;
            try {
                if (!mentioned(input, new BigDecimal(value.toString()), key)) return false;
            } catch (NumberFormatException invalid) {
                return false;
            }
        }
        // The calendar, not a model-supplied observation, determines periodsRemaining.
        return true;
    }

    private static boolean mentioned(String input, BigDecimal value, String key) {
        var matches = MetricNumeral.TOKEN.matcher(input);
        while (matches.find()) {
            if (matches.end() - matches.start() > 62) continue;
            String before = input.substring(Math.max(0, matches.start() - 40), matches.start()).stripTrailing();
            var prefix = PREFIX.matcher(before);
            String modifier = prefix.find() ? prefix.group() : "";
            // 百 can mean 100 in 百分之百. The 百 introducing any percentage is never itself a threshold.
            String numeral = matches.group();
            if (modifier.contains("百分之") && numeral.equals("百")) numeral = "一百";
            var token = MetricNumeral.parse(numeral);
            if (token == null || value.abs().compareTo(token) != 0) continue;
            String after = input.substring(matches.end(), Math.min(input.length(), matches.end() + 24)).stripLeading();
            String sign = modifier.replace("百分之", "").strip();
            before = before.substring(0, before.length() - modifier.length()).stripTrailing();
            if (sign.length() > 1 || PART_BEFORE.matcher(before).find() || PART_AFTER.matcher(after).find()) continue;
            boolean percent = modifier.contains("百分之") || PERCENT.matcher(after).find();
            if (!fits(key, before, after, percent)) continue;
            boolean drop = "assumptionPercent".equals(key) && DROP.matcher(before).find();
            if (drop && ("+".equals(sign) || "正".equals(sign))) continue;
            if (drop || "-".equals(sign) || "负".equals(sign)) token = token.negate();
            if (value.compareTo(token) == 0) return true;
        }
        return false;
    }

    private static boolean fits(String key, String before, String after, boolean percent) {
        var period = PERIOD.matcher(after);
        if ("assumptionPercent".equals(key)) return percent && !period.find() && !after.startsWith("个百分点");
        if ("threshold".equals(key)) {
            if (period.find() || after.startsWith("体化")) return false;
            return THRESHOLD.matcher(before).find() || COMPARISON.matcher(after).find()
                    || before.isEmpty() && after.isEmpty();
        }
        if (percent || before.endsWith("第") || !period.find()) return false;
        // Bare calendar labels such as 三月、二季度 are not durations.
        return period.group(1) != null || switch (period.group(2)) {
            case "日", "月", "季", "季度", "年" -> PERIOD_CONTEXT.matcher(before).find();
            default -> true;
        };
    }
}
