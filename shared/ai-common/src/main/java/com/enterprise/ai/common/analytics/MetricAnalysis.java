package com.enterprise.ai.common.analytics;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure calculations on already authorized, complete source columns. The caller owns extraction,
 * source verification and visibility. No model-supplied observations or formula expressions.
 */
public final class MetricAnalysis {
    private MetricAnalysis() {}

    public record Point(BigDecimal value, String time, String label, String scope) {}
    public record Series(String metric, String unit, String measureKind, String changeMode, String polarity,
                         String timeGrain, String timeScope, List<Point> points) {}

    private static final Set<String> KINDS = Set.of("FLOW", "STOCK", "RATIO");
    private static final Set<String> MODES = Set.of("PERCENTAGE_POINT", "RELATIVE_PERCENT", "ABSOLUTE");
    private static final Set<String> POLARITIES = Set.of("HIGHER_BETTER", "LOWER_BETTER", "NEUTRAL");
    private static final Set<String> GRAINS = Set.of("DAY", "MONTH", "QUARTER", "YEAR");
    private static final Set<String> SCOPES = Set.of("PERIOD", "CUMULATIVE", "END", "ROLLING");
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final int LIMIT = 800;

    public static Map<String,Object> analyze(String operation, Series current, Series baseline, Map<String,Object> options) {
        var args = options == null ? Map.<String,Object>of() : options;
        if (operation == null) throw error("OPERATION", "请指定支持的分析方式。");
        var allowed = switch (operation) {
            case "RANK" -> Set.of("order");
            case "STREAK" -> Set.of("threshold", "condition", "minPeriods");
            case "PROJECT" -> Set.of("window", "periodsRemaining", "assumptionPercent");
            case "CHANGE", "MOM", "YOY", "TREND", "SUM", "PROGRESS" -> Set.<String>of();
            default -> throw error("OPERATION", "请改用已支持的分析方式。");
        };
        for (String key : args.keySet()) {
            if (key == null || !allowed.contains(key)) throw error("OPTIONS", "请只传本项允许的比较条件和假设。");
        }
        boolean comparison = Set.of("CHANGE", "MOM", "YOY").contains(operation);
        boolean progress = "PROGRESS".equals(operation);
        boolean project = "PROJECT".equals(operation);
        boolean ranking = "RANK".equals(operation);
        if (("CHANGE".equals(operation) || progress) && baseline == null)
            throw error("BASELINE_REQUIRED", "请补查对应基期或目标的单个数值和时间。");
        if (baseline != null && !comparison && !progress && !project)
            throw error("UNEXPECTED_BASELINE", "请仅使用一个完整序列。");

        // A cumulative series can cross a year boundary only to compare matching year-to-date cutoffs.
        var data = validate(current, ranking, baseline == null && "YOY".equals(operation));
        var out = new LinkedHashMap<String,Object>();
        out.put("operation", operation);
        out.put("metric", current.metric());
        out.put("unit", current.unit());
        out.put("timeGrain", current.timeGrain());
        out.put("timeScope", current.timeScope());
        out.put("count", data.size());
        out.put("from", data.get(0).point.time());
        out.put("to", last(data).point.time());
        Sample reference = null;
        if (baseline != null) {
            var base = validate(baseline, false, false);
            requireSingle(base);
            reference = base.get(0);
            if (!current.unit().equals(baseline.unit()) || !current.measureKind().equals(baseline.measureKind()))
                throw error("UNIT_MISMATCH", "请补查计量单位、数值类型一致的数据，先在业务侧完成换算。");
            if (!reference.point.scope().equals(data.get(0).point.scope()))
                throw error("SCOPE_MISMATCH", "请用相同的组织、对象和筛选条件重新查询。");
        }
        switch (operation) {
            case "CHANGE", "MOM", "YOY" -> {
                if (reference != null) {
                    requireSingle(data);
                    compare(operation, current, baseline, data.get(0), reference, out);
                } else {
                    if (data.size() < 2) throw error("BASELINE_REQUIRED", "请补查上一期或上年同期的数据。");
                    var now = last(data);
                    var prior = "MOM".equals(operation) ? data.get(data.size() - 2)
                            : data.stream().filter(point -> point.date.equals(now.date.minusYears(1)))
                                    .findFirst().orElseThrow(() -> error("BASELINE_PERIOD", "请补查对应上年同期的数据。"));
                    compare(operation, current, current, now, prior, out);
                    out.put("sourceCount", data.size());
                    out.put("count", 2);
                    out.put("from", prior.point.time());
                    out.put("baselineSource", "SAME_SERIES");
                }
            }
            case "TREND" -> trend(current, data, out);
            case "RANK" -> rank(current, data, args, out);
            case "STREAK" -> streak(data, args, out);
            case "SUM" -> {
                requireAdditive(current);
                out.put("sum", sum(data));
            }
            case "PROGRESS" -> progress(current, data, baseline, reference, out);
            case "PROJECT" -> project(current, data, baseline, reference, args, out);
            default -> throw new IllegalStateException();
        }
        return out;
    }

    private record Sample(Point point, LocalDate date) {}

    private static List<Sample> validate(Series series, boolean rank, boolean allowYearReset) {
        if (series == null || !text(series.metric()) || !text(series.unit()) || !one(series.measureKind(), KINDS)
                || !one(series.timeGrain(), GRAINS) || !one(series.timeScope(), SCOPES)
                || series.changeMode() != null && !one(series.changeMode(), MODES)
                || series.polarity() != null && !one(series.polarity(), POLARITIES))
            throw error("SEMANTICS_REQUIRED", "请核对指标、单位、数值类型、时间粒度及统计口径。");
        if ("PERCENTAGE_POINT".equals(series.changeMode()) && !percentage(series))
            throw error("PERCENTAGE_UNIT", "百分点变化需要百分数口径的比率，请先核对单位和比例尺度。");
        if (series.points() == null || series.points().isEmpty() || series.points().size() > LIMIT)
            throw error("SERIES_SIZE", "请补查完整的非空数据，单个序列最多 800 个值。");
        var data = new ArrayList<Sample>();
        var labels = new HashSet<String>();
        for (var point : series.points()) {
            if (point == null || point.value() == null) throw error("MISSING_VALUE", "请补查缺失的值，不能用零代替。");
            requireNumber(point.value());
            var date = date(point.time(), series.timeGrain());
            if (rank) {
                if (!text(point.label()) || !labels.add(point.label().strip()))
                    throw error("RANK_LABEL", "请补查唯一的排名对象名称或标识。");
                if (!data.isEmpty() && !date.equals(data.get(0).date))
                    throw error("PERIOD_MISMATCH", "请在同一统计期内查询所有排名对象。");
            } else if (!text(point.scope()) || !data.isEmpty() && !point.scope().equals(data.get(0).point.scope())) {
                throw error("SCOPE_MISMATCH", "请先确认所有记录属于同一个查询范围。");
            }
            data.add(new Sample(point, date));
        }
        if (!rank) {
            data.sort(Comparator.comparing(Sample::date));
            for (int i = 1; i < data.size(); i++) {
                var prior = data.get(i - 1).date;
                var date = data.get(i).date;
                if (date.equals(prior)) throw error("DUPLICATE_PERIOD", "请核对重复期次，每期只保留一个已确认的值。");
                if (!next(prior, series.timeGrain()).equals(date))
                    throw error("MISSING_PERIOD", "请补查中间缺失的期次，不能跳期或用零填充。");
                if (!allowYearReset && "CUMULATIVE".equals(series.timeScope()) && date.getYear() != prior.getYear())
                    throw error("CUMULATIVE_RESET", "跨年累计可能重置，请查询同一年或各期独立数值。");
            }
        }
        return data;
    }

    private static boolean one(String value, Set<String> options) { return value != null && options.contains(value); }
    private static boolean text(String value) {
        return value != null && !value.isBlank() && value.length() <= 256 && value.chars().noneMatch(Character::isISOControl);
    }

    private static void requireNumber(BigDecimal value) {
        if (value.precision() > 120 || Math.abs((long)value.scale()) > 120)
            throw error("NUMBER_RANGE", "请核对数值的精度和数量级。");
    }

    private static LocalDate date(String time, String grain) {
        if (time != null && time.length() <= 10 && !time.startsWith("0000")) {
            try {
                if ("DAY".equals(grain) && time.matches("\\d{4}-\\d{2}-\\d{2}")) return LocalDate.parse(time);
                if ("MONTH".equals(grain) && time.matches("\\d{4}-\\d{2}")) return YearMonth.parse(time).atDay(1);
                if ("QUARTER".equals(grain) && time.matches("\\d{4}-Q[1-4]"))
                    return LocalDate.of(Integer.parseInt(time.substring(0, 4)), 1 + 3 * (time.charAt(6) - '1'), 1);
                if ("YEAR".equals(grain) && time.matches("\\d{4}")) return LocalDate.of(Integer.parseInt(time), 1, 1);
            } catch (DateTimeException invalid) {
                // A provider value must not escape through the parsed exception.
            }
        }
        throw error("TIME_REQUIRED", "请补查与粒度一致的日期、月份、季度或年份。");
    }

    private static LocalDate next(LocalDate date, String grain) {
        return switch (grain) {
            case "DAY" -> date.plusDays(1);
            case "MONTH" -> date.plusMonths(1);
            case "QUARTER" -> date.plusMonths(3);
            default -> date.plusYears(1);
        };
    }

    private static void requireSingle(List<Sample> data) {
        if (data.size() != 1) throw error("SINGLE_POINT_REQUIRED", "请将实际值和比较值各限定到一个已核实的期次。");
    }

    private static void requireAdditive(Series s) {
        if (!"FLOW".equals(s.measureKind()) || !"PERIOD".equals(s.timeScope()))
            throw error("NON_ADDITIVE", "请补查独立期间的流量，不能直接相加存量、比率、累计或滚动值。");
    }

    private static boolean percentage(Series s) {
        return "RATIO".equals(s.measureKind()) && Set.of("%", "％", "百分比", "百分数").contains(s.unit());
    }

    private static void compare(String op, Series s, Series base, Sample now, Sample then, Map<String,Object> out) {
        if (!s.metric().equals(base.metric()) || !s.timeScope().equals(base.timeScope())
                || !s.timeGrain().equals(base.timeGrain()) || !java.util.Objects.equals(s.changeMode(), base.changeMode())
                || s.polarity() != null && base.polarity() != null && !s.polarity().equals(base.polarity()))
            throw error("METRIC_MISMATCH", "请查询相同指标、时间粒度、变化方式和统计口径的基期。");
        boolean sameCalendarPeriod = now.date.getMonthValue() == then.date.getMonthValue()
                && now.date.getDayOfMonth() == then.date.getDayOfMonth();
        if (!then.date.isBefore(now.date)
                || "YOY".equals(op) && (now.date.getYear() != then.date.getYear() + 1 || !sameCalendarPeriod)
                || "MOM".equals(op) && ("YEAR".equals(s.timeGrain()) || !next(then.date, s.timeGrain()).equals(now.date))
                || "CUMULATIVE".equals(s.timeScope()) && !sameCalendarPeriod)
            throw error("BASELINE_PERIOD", "请补查对应上一期或上年同期，累计值需对齐截止期。");
        out.put("baselineTime", then.point.time());
        out.put("baseline", then.point.value());
        out.put("current", now.point.value());
        change(s, now.point.value(), then.point.value(), out);
    }

    private static void change(Series s, BigDecimal now, BigDecimal then, Map<String,Object> out) {
        if (s.changeMode() == null) throw error("CHANGE_MODE_REQUIRED", "请核对本指标适用差值、相对变化还是百分点。");
        var difference = now.subtract(then);
        BigDecimal change = difference;
        String unit = s.unit();
        if ("RELATIVE_PERCENT".equals(s.changeMode())) {
            if (then.signum() <= 0) throw error("INVALID_DENOMINATOR", "基期为零或负值，请核对变化口径或改查绝对差值。");
            change = divide(difference.multiply(HUNDRED), then);
            unit = "%";
            out.put("relativePercent", change);
        } else if ("PERCENTAGE_POINT".equals(s.changeMode())) {
            unit = "百分点";
            out.put("percentagePoints", change);
        }
        out.put("difference", difference);
        out.put("changeMode", s.changeMode());
        out.put("change", change);
        out.put("changeUnit", unit);
        if (directional(s)) {
            int sign = difference.signum() * ("LOWER_BETTER".equals(s.polarity()) ? -1 : 1);
            out.put("assessment", sign > 0 ? "IMPROVED" : sign < 0 ? "WORSENED" : "UNCHANGED");
        }
    }

    private static void trend(Series s, List<Sample> data, Map<String,Object> out) {
        if (data.size() < 2) throw error("SERIES_TOO_SHORT", "请补查至少两个连续期次。");
        var first = data.get(0).point.value();
        var last = last(data).point.value();
        var peak = first;
        var trough = first;
        boolean up = false, down = false;
        for (int i = 1; i < data.size(); i++) {
            var value = data.get(i).point.value();
            int sign = value.compareTo(data.get(i - 1).point.value());
            up |= sign > 0;
            down |= sign < 0;
            peak = peak.max(value);
            trough = trough.min(value);
        }
        out.put("first", first);
        out.put("last", last);
        out.put("direction", up && down ? "MIXED" : up ? "UP" : down ? "DOWN" : "FLAT");
        out.put("peak", peak);
        out.put("peakTimes", periodsAt(data, peak));
        out.put("trough", trough);
        out.put("troughTimes", periodsAt(data, trough));
        if ("FLOW".equals(s.measureKind()) && "PERIOD".equals(s.timeScope())) {
            out.put("mean", divide(sum(data), BigDecimal.valueOf(data.size())));
            out.put("meanMethod", "各独立期间流量的算术平均。");
        }
        change(s, last, first, out);
    }

    private static List<String> periodsAt(List<Sample> data, BigDecimal value) {
        return data.stream().map(Sample::point).filter(p -> p.value().compareTo(value) == 0).map(Point::time).toList();
    }

    private static void rank(Series s, List<Sample> data, Map<String,Object> options, Map<String,Object> out) {
        if (data.size() < 2) throw error("SERIES_TOO_SHORT", "请补查至少两个可比较的排名对象。");
        Object order = options.get("order");
        if (!options.containsKey("order") && directional(s)) order = "HIGHER_BETTER".equals(s.polarity()) ? "DESC" : "ASC";
        if (!"ASC".equals(order) && !"DESC".equals(order))
            throw error("ORDER_REQUIRED", "请明确按数值升序还是降序排列。");
        var comparator = Comparator.comparing((Sample row) -> row.point.value());
        if ("DESC".equals(order)) comparator = comparator.reversed();
        data.sort(comparator.thenComparing(row -> row.point.label()));
        var result = new ArrayList<Map<String,Object>>();
        int rank = 0;
        for (int i = 0; i < data.size(); i++) {
            var point = data.get(i).point;
            if (i == 0 || point.value().compareTo(data.get(i - 1).point.value()) != 0) rank = i + 1;
            result.add(Map.of("rank", rank, "label", point.label(), "value", point.value()));
        }
        out.put("order", order);
        out.put("ranking", result);
    }

    private static void streak(List<Sample> data, Map<String,Object> args, Map<String,Object> out) {
        var threshold = decimal(args, "threshold");
        if (!(args.get("condition") instanceof String condition) || !Set.of("GT","GE","LT","LE").contains(condition))
            throw error("CONDITION_REQUIRED", "请明确连续判断条件是大于、大于等于、小于还是小于等于。");
        int minimum = positive(args, "minPeriods", 1);
        int length = 0;
        for (int i = data.size() - 1; i >= 0; i--) {
            int value = data.get(i).point.value().compareTo(threshold);
            boolean hit = switch (condition) {
                case "GT" -> value > 0;
                case "GE" -> value >= 0;
                case "LT" -> value < 0;
                default -> value <= 0;
            };
            if (!hit) break;
            length++;
        }
        boolean open = length == data.size();
        out.put("threshold", threshold);
        out.put("condition", condition);
        out.put("minPeriods", minimum);
        out.put("streak", length);
        out.put("atLeast", open);
        out.put("status", length >= minimum ? "MET" : open ? "UNKNOWN" : "NOT_MET");
        if (length > 0) out.put("since", data.get(data.size() - length).point.time());
        if (open) out.put("notice", "已查期次全部满足，只能确认至少连续这些期。请向前补查至首次不满足。");
    }

    private static void progress(Series s, List<Sample> data, Series target, Sample goal, Map<String,Object> out) {
        var cutoff = last(data);
        var value = cutoff.point.value();
        boolean annual = "YEAR".equals(target.timeGrain()) && !"YEAR".equals(s.timeGrain())
                && "FLOW".equals(s.measureKind()) && "PERIOD".equals(target.timeScope());
        if (annual) {
            sameYear(cutoff, goal);
            if ("CUMULATIVE".equals(s.timeScope())) requireSingle(data);
            else {
                requireAdditive(s);
                requireYearStart(data);
                value = sum(data);
            }
        } else {
            requireSingle(data);
            if (!s.timeScope().equals(target.timeScope()) || !s.timeGrain().equals(target.timeGrain())
                    || !goal.date.equals(cutoff.date)) throw error("TARGET_PERIOD", "请补查与实际值同周期、同口径的目标。");
        }
        var amount = goal.point.value();
        if (amount.signum() <= 0) throw error("INVALID_DENOMINATOR", "目标为零或负值，不能据此计算完成百分比。");
        out.put("actual", value);
        out.put("target", amount);
        out.put("targetTime", goal.point.time());
        out.put("gap", amount.subtract(value));
        out.put("gapUnit", percentage(s) ? "百分点" : s.unit());
        if (annual) calendar(s, cutoff, value, amount, out);
        else out.put("progressPercent", divide(value.multiply(HUNDRED), amount));
        if (directional(s)) out.put("met", met(s, value, amount));
    }

    // A natural-period scenario is independent of wall-clock time and of when a business day closes.
    private static int calendar(Series s, Sample cutoff, BigDecimal actual, BigDecimal target, Map<String,Object> out) {
        int yearSize;
        int elapsed;
        String unit;
        switch (s.timeGrain()) {
            case "MONTH" -> { yearSize = 12; elapsed = cutoff.date.getMonthValue(); unit = "月"; }
            case "QUARTER" -> { yearSize = 4; elapsed = (cutoff.date.getMonthValue() - 1) / 3 + 1; unit = "季度"; }
            case "DAY" -> { yearSize = cutoff.date.lengthOfYear(); elapsed = cutoff.date.getDayOfYear(); unit = "天"; }
            default -> throw error("TIME_GRAIN", "请按自然月、季度或天补查年初至今数据。");
        }
        var whole = BigDecimal.valueOf(yearSize);
        var used = BigDecimal.valueOf(elapsed);
        out.put("periodsElapsed",elapsed);
        out.put("periodsInYear",yearSize);
        out.put("periodsRemaining",yearSize - elapsed);
        out.put("timeProgressPercent",divide(used.multiply(HUNDRED), whole));
        out.put("timeProgressBasis","按自然年整" + unit + "口径，假设截止期完整，以 " + elapsed + "/" + yearSize
                + " 计算。未核实截止期是否已结束。");
        if (target != null && target.signum() > 0) {
            out.put("progressPercent",divide(actual.multiply(HUNDRED),target));
            // Subtract before rounding. A projected year-end amount never changes actual progress.
            out.put("progressGapPoints",divide(actual.multiply(whole).subtract(target.multiply(used)).multiply(HUNDRED),
                    target.multiply(whole)));
        }
        return yearSize - elapsed;
    }

    private static void project(Series s, List<Sample> data, Series target, Sample goal,
                                Map<String,Object> args, Map<String,Object> out) {
        requireAdditive(s);
        requireYearStart(data);
        var cutoff = last(data);
        var observed = sum(data);
        int remaining = calendar(s, cutoff, observed, goal == null ? null : goal.point.value(), out);
        if (remaining == 0 || positive(args, "periodsRemaining", remaining) != remaining)
            throw error("REMAINING_PERIODS", "请按当年实际截止期核对年末前尚未完成的期数。");
        int window = positive(args, "window", data.size());
        if (window < 2 || window > data.size()) throw error("WINDOW", "请补查至少两个连续历史期，窗口不能超过已查期数。");
        var assumption = args.containsKey("assumptionPercent") ? decimal(args, "assumptionPercent") : BigDecimal.ZERO;
        if (assumption.compareTo(HUNDRED.negate()) < 0)
            throw error("ASSUMPTION_RANGE", "请核对假设比例，降幅不能超过百分之百。");
        var recent = sum(data.subList(data.size() - window, data.size()));
        var divisor = BigDecimal.valueOf(window);
        var adjusted = recent.multiply(BigDecimal.ONE.add(assumption.movePointLeft(2)));
        var numerator = observed.multiply(divisor).add(adjusted.multiply(BigDecimal.valueOf(remaining)));
        out.put("actual", observed);
        out.put("window", window);
        out.put("assumptionPercent", assumption);
        out.put("mean", divide(recent, divisor));
        out.put("projectedPerPeriod", divide(adjusted, divisor));
        out.put("projectedTotal", divide(numerator, divisor));
        out.put("method", "年初至今已查合计 + 最近窗口期均值 ×（1 + 假设百分比 ÷ 100）× 剩余期数。假设每期相同，不复利。");
        out.put("notice", "仅为按给定假设推算的年末情景，不能当作实际发生值。");
        if (goal != null) {
            if (!"YEAR".equals(target.timeGrain()) || !"PERIOD".equals(target.timeScope()))
                throw error("TARGET_PERIOD", "请补查同一自然年的年度流量目标。");
            sameYear(cutoff, goal);
            var amount = goal.point.value();
            out.put("target", amount);
            out.put("targetTime", goal.point.time());
            out.put("gap", divide(amount.multiply(divisor).subtract(numerator), divisor));
            out.put("requiredPerPeriod", divide(amount.subtract(observed), BigDecimal.valueOf(remaining)));
            if (directional(s)) {
                out.put("met", met(s, numerator, amount.multiply(divisor)));
                out.put("requiredCondition", "HIGHER_BETTER".equals(s.polarity()) ? "GE" : "LE");
            }
        }
    }

    private static void sameYear(Sample actual, Sample target) {
        if (actual.date.getYear() != target.date.getYear()) throw error("TARGET_PERIOD", "请补查同一年度的目标。");
    }

    private static void requireYearStart(List<Sample> data) {
        var start = data.get(0).date;
        if (start.getDayOfYear() != 1 || start.getYear() != last(data).date.getYear())
            throw error("INCOMPLETE_YEAR", "请补查从自然年第一期至截止期的完整明细。");
    }

    private static boolean directional(Series s) {
        return "HIGHER_BETTER".equals(s.polarity()) || "LOWER_BETTER".equals(s.polarity());
    }

    private static boolean met(Series s, BigDecimal actual, BigDecimal goal) {
        int comparison = actual.compareTo(goal);
        return "HIGHER_BETTER".equals(s.polarity()) ? comparison >= 0 : comparison <= 0;
    }

    private static Sample last(List<Sample> data) { return data.get(data.size() - 1); }
    private static BigDecimal sum(List<Sample> data) {
        return data.stream().map(row -> row.point.value()).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal divide(BigDecimal numerator, BigDecimal denominator) {
        return numerator.divide(denominator, MathContext.DECIMAL128);
    }

    private static BigDecimal decimal(Map<String,Object> args, String name) {
        if (!(args.get(name) instanceof BigDecimal value))
            throw error("NUMBER_REQUIRED", "请明确数值阈值或假设百分比。");
        requireNumber(value);
        return value;
    }

    private static int positive(Map<String,Object> args, String name, int fallback) {
        var value = args.getOrDefault(name, fallback);
        if (value instanceof Integer n && n > 0 && n <= LIMIT) return n;
        throw error("PERIOD_COUNT", "请明确提供正整数期数，不得超出可核对的序列长度限制。");
    }

    private static IllegalArgumentException error(String code, String instruction) {
        return new IllegalArgumentException("METRIC_" + code + " " + instruction);
    }
}
