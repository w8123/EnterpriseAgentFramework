package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.common.analytics.VerifiedReadPages;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;

import java.text.Normalizer;
import java.time.YearMonth;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Turn-local evidence for dependent filters when a source has no declared object binding.
 * Never fills parameters or confers authority. Only compare recognized, typed values; an
 * incidental number in prose or a date from a different object's row is not a mapping.
 */
final class BusinessArgumentDependencies {
    static final String CODE = "ARGUMENT_SOURCE_REQUIRED";
    private static final String UNKNOWN = "(?:没有|不知道|不清楚|不确定|未知|不记得|缺少|没提供|未提供|查不到)";
    private static final String PERIOD = "(?:月份?|季度|年月|日期|时间|期间)";
    private static final String IDENTIFIER = "(?:编号|编码|标识|ID)";
    private static final String GAP = "[^，,。！？；;\\n]{0,12}";
    private static final Pattern MISSING_PERIOD = Pattern.compile(UNKNOWN + GAP + PERIOD + "|" + PERIOD + GAP + UNKNOWN);
    private static final Pattern MISSING_ID = Pattern.compile(UNKNOWN + GAP + IDENTIFIER + "|" + IDENTIFIER + GAP + UNKNOWN,
            Pattern.CASE_INSENSITIVE);
    private static final Pattern LATEST = Pattern.compile("(?:最新|最近一次|最近一个有)" + GAP + "(?:月|季)|(?:月|季)" + GAP + "最新");
    private static final Pattern OFFSET = Pattern.compile("(前|后)(?:的)?第([1-9][0-9]?|[一二三四五六七八九十])个?(月|季度)");
    private static final Pattern IMPLICIT_CURRENT = Pattern.compile(
            "(?:默认|不传|未传|留空|为空|省略|缺省|default|omitted).{0,24}?(?:最近|最新|当前|本月|当月|今天|今日|latest|current|today)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern DATE = Pattern.compile("(?<!\\d)((?:19|20|21)\\d\\d)(?:年|[-./])(0?[1-9]|1[0-2])(?:月|(?=\\D|$))");
    private static final Pattern QUARTER = Pattern.compile("(?i)((?:19|20|21)\\d\\d)(?:年|[-./])?(?:Q([1-4])|第?([1-4一二三四])季度?)");
    private static final Pattern CALENDAR_FIELD = Pattern.compile(
            ".*(?:date|month|quarter|period|time|年月|月份|日期|季度|时间|期间)(?:str|value|key|code|num)?|ym|yyyymm|月|季");
    private static final Pattern PERIOD_FORMAT = Pattern.compile(
            "(?:年月(?!日)|年季度|yyyy[-./]?(?:mm(?![-./]?dd)|q))", Pattern.CASE_INSENSITIVE);
    private static final int MAX_FACTS = 512;
    private static final ObjectReader ENVELOPE = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .readerFor(new TypeReference<Map<String,Object>>() {});

    // A scalar result from an SDK can itself be a serialized success envelope. Only
    // consider a complete top-level envelope. Never scan prose for embedded values or
    // reinterpret arbitrary business JSON as an authorized result or an object binding.
    static Map<?,?> evidence(Map<?,?> output) {
        if (VerifiedReadPages.incomplete(output)) return Map.of();
        if (output.size() != 1 || !(output.get("data") instanceof String raw)
                || raw.length() > 16_384 || !raw.stripLeading().startsWith("{")) return output;
        try {
            Map<String,Object> body = ENVELOPE.readValue(raw);
            if (!Boolean.TRUE.equals(body.get("success")) || !body.containsKey("data")
                    || body.containsKey("code") && !Set.of("0","200","SUCCESS").contains(String.valueOf(body.get("code")))
                    || VerifiedReadPages.incomplete(body) || Boolean.TRUE.equals(body.get("approvalPending"))
                    || Boolean.TRUE.equals(body.get("_defaultFiltersApplied"))) return Map.of();
            if (body.get("data") instanceof Map<?,?> nested && VerifiedReadPages.incomplete(nested)) return Map.of();
            if (Boolean.FALSE.equals(VerifiedReadPages.describe(body, Map.of()).get("complete"))) return Map.of();
            return body.get("data") == null ? Map.of() : Map.of("data",body.get("data"));
        } catch (java.io.IOException | RuntimeException invalid) {
            return Map.of();
        }
    }

    private final BusinessIdentifierGuard identifiers;
    private final Set<Fact> facts = new HashSet<>();

    BusinessArgumentDependencies(BusinessIdentifierGuard identifiers) { this.identifiers = identifiers; }

    private record Need(String text, boolean periods, boolean ids, boolean named, int shift) {
        static Need of(String question) {
            if (question == null || question.isBlank()) return null;
            String normal = Normalizer.normalize(question, Normalizer.Form.NFKC);
            String compact = normal.replaceAll("\\s+", "");
            var offset = OFFSET.matcher(compact);
            int shift = 0;
            if (offset.find()) {
                shift = numeral(offset.group(2)) * ("前".equals(offset.group(1)) ? -1 : 1)
                        * ("季度".equals(offset.group(3)) ? 3 : 1);
            }
            boolean named = BusinessIdentifierGuard.named(normal);
            boolean periods = MISSING_PERIOD.matcher(compact).find() || LATEST.matcher(compact).find()
                    || shift != 0 && named;
            boolean ids = MISSING_ID.matcher(compact).find();
            return periods || ids ? new Need(normal, periods, ids, named, shift) : null;
        }
    }
    private record Period(YearMonth start, boolean quarter) {
        boolean supports(Period requested, Need need) {
            if (quarter != requested.quarter) return false;
            long months = start.until(requested.start, java.time.temporal.ChronoUnit.MONTHS);
            return months == 0 || months == need.shift()
                    || months == (quarter ? -3 : -1) && (need.text().contains("环比") || need.text().contains("上期")
                        || need.text().matches(quarter ? "(?s).*(?:上一?|前一)个?季度.*" : "(?s).*(?:上一?|前一)个?月.*"))
                    || months == -12 && (need.text().contains("同比") || need.text().contains("去年同期"));
        }
    }
    private record Fact(String scope, Set<BusinessIdentifierGuard.Reference> subjects, String field, Object value) {}

    // Omitting a date may itself select a period. Inspect the *resolved* arguments so that
    // an explicit binding or verified continuation is not mistaken for an omitted filter.
    static boolean implicitPeriod(String question, Map<String,Object> schema, Map<String,Object> resolved) {
        Need need = Need.of(question);
        if (need == null || !need.named() || need.shift() == 0
                || !(schema.get("properties") instanceof Map<?,?> fields)) return false;
        boolean periodFilter = false;
        boolean hasDate = false;
        for (var entry : fields.entrySet()) {
            if (!(entry.getKey() instanceof String key) || !CALENDAR_FIELD.matcher(key.toLowerCase(Locale.ROOT)).matches()
                    || !(entry.getValue() instanceof Map<?,?> field)) continue;
            Object value = resolved.get(key);
            if (value != null && !value.toString().isBlank()) {
                hasDate = true;
                continue;
            }
            String desc = String.valueOf(field.get("description"));
            if (IMPLICIT_CURRENT.matcher(desc).find()) return true;
            // An optional year-month filter still matters for a specific relative period.
            // Do not require a calendar on prerequisite lookups or infer one from a name alone.
            if (PERIOD_FORMAT.matcher(desc).find()
                    || PERIOD_FORMAT.matcher(String.valueOf(field.get("format"))).find()) periodFilter = true;
        }
        return periodFilter && !hasDate;
    }

    // Some published contracts describe an event time and a reporting period as
    // plain strings. Reject an evidenced transposition; never swap or fill values.
    static boolean misplacedDay(String question, Map<String,Object> schema, Map<String,Object> args) {
        if (question == null || question.isBlank() || args.isEmpty()) return false;
        return misplacedDay(Normalizer.normalize(question, Normalizer.Form.NFKC).replaceAll("\\s+", ""),
                schema, args, 0);
    }

    private static boolean misplacedDay(String text, Map<?,?> schema, Map<?,?> args, int depth) {
        if (depth > 8 || !(schema.get("properties") instanceof Map<?,?> properties)) return false;
        for (var entry : args.entrySet()) {
            if (!(properties.get(entry.getKey()) instanceof Map<?,?> spec)) continue;
            var value = entry.getValue();
            if (value instanceof Map<?,?> row && misplacedDay(text,spec,row,depth+1)) return true;
            if (value instanceof List<?> items && spec.get("items") instanceof Map<?,?> item) {
                for (var element : items)
                    if (element instanceof Map<?,?> row && misplacedDay(text,item,row,depth+1)) return true;
            }
            if (!(value instanceof String month) || !month.matches("[1-9][0-9]{3}-(0[1-9]|1[0-2])")
                    || !(spec.get("description") instanceof String description)
                    || spec.containsKey("format") || spec.containsKey("x-reachai-input")) continue;
            var label = EVENT_LABEL.matcher(description.strip());
            if (!label.matches()) continue;
            String prefix = Pattern.quote(label.group(1));
            for (var other : args.entrySet()) {
                if (!(other.getValue() instanceof String day) || !day.startsWith(month + "-") || day.length() != 10
                        || !(properties.get(other.getKey()) instanceof Map<?,?> sibling)
                        || !String.valueOf(sibling.get("description")).matches(".*(?:日期|时间|月份|年月).*")) continue;
                java.time.LocalDate date;
                try { date = java.time.LocalDate.parse(day); }
                catch (java.time.DateTimeException invalid) { continue; }
                String exact = prefix + "(?:日期|时间|日)(?:是|为|:|定在|改为|设为)?(?:" + date.getYear()
                        + "[年./-])?0?" + date.getMonthValue() + "[月./-]0?" + date.getDayOfMonth() + "(?![0-9])";
                if (Pattern.compile(exact).matcher(text).find()) return true;
            }
        }
        return false;
    }

    private static final Pattern EVENT_LABEL = Pattern.compile("([\\p{IsHan}]{2,18}?)(?:日期|时间|日)");

    boolean missing(String question, String scope, Map<String,Object> schema, Map<String,Object> supplied) {
        if (supplied.isEmpty()) return false;
        Need need = Need.of(question);
        if (need == null) return false;
        var declared = new HashSet<Period>();
        var text = need.text().replaceAll("\\s+", "");
        if (need.periods()) periods(text, declared, true);
        return missing(need, scope, schema, supplied, declared, Set.of(), 0);
    }

    private boolean missing(Need need, String scope, Map<?,?> schema, Map<?,?> supplied, Set<Period> declared,
                            Set<BusinessIdentifierGuard.Reference> parent, int depth) {
        if (depth > 8 || !(schema.get("properties") instanceof Map<?,?> properties)) return false;
        var subjects = subjects(need, scope, schema, supplied, parent);
        var periods = new HashSet<Period>();
        for (var entry : supplied.entrySet()) {
            if (!(entry.getKey() instanceof String key) || !(properties.get(key) instanceof Map<?,?> spec)) continue;
            Object value = entry.getValue();
            if (value instanceof Map<?,?> row && missing(need, scope, spec, row, declared, subjects, depth + 1)) return true;
            if (value instanceof List<?> rows && spec.get("items") instanceof Map<?,?> item) {
                for (Object element : rows) if (element instanceof Map<?,?> row
                        && missing(need, scope, item, row, declared, subjects, depth + 1)) return true;
            }
            if (!scalar(value) || Boolean.TRUE.equals(spec.get("writeOnly")) || Boolean.TRUE.equals(spec.get("x-sensitive"))) continue;
            if (need.periods()) calendar(key, value.toString(), supplied, periods);
            if (need.ids() && identifier(key) && subjects.stream().noneMatch(s -> s.field().equals(key))
                    && !supported(need, scope, subjects, key, value.toString())) return true;
        }
        for (var period : periods) {
            if (declared.stream().anyMatch(basis -> basis.supports(period, need))) continue;
            if (!supported(need, scope, subjects, null, period)) return true;
        }
        return false;
    }

    private boolean supported(Need need, String scope, Set<BusinessIdentifierGuard.Reference> subjects,
                              String field, Object value) {
        for (Fact fact : facts) {
            if (!fact.scope().equals(scope) || !java.util.Objects.equals(field, fact.field())) continue;
            if (need.named() && (fact.subjects().isEmpty() || !fact.subjects().containsAll(subjects))) continue;
            if (fact.value().equals(value) || value instanceof Period period
                    && fact.value() instanceof Period basis && basis.supports(period, need)) return true;
        }
        return false;
    }

    /** Called only after the caller checks read provenance, revision, defaults, completeness and visibility. */
    void observe(String question, String scope, Map<String,Object> schema, Map<String,Object> arguments, Map<?,?> output) {
        Need need = Need.of(question);
        if (need == null || scope == null || output.isEmpty()) return;
        capture(need, scope, evidence(output), subjects(need, scope, schema, arguments, Set.of()), 0);
    }

    private void capture(Need need, String scope, Map<?,?> row, Set<BusinessIdentifierGuard.Reference> parent, int depth) {
        if (depth > 8 || facts.size() >= MAX_FACTS) return;
        var subjects = subjects(need, scope, Map.of(), row, parent);
        var dates = new HashSet<Period>();
        for (var entry : row.entrySet()) {
            if (!(entry.getKey() instanceof String key)) continue;
            Object value = entry.getValue();
            if (value instanceof Map<?,?> child) capture(need, scope, child, subjects, depth + 1);
            if (value instanceof List<?> rows) {
                for (var element : rows) {
                    if (element instanceof Map<?,?> child) capture(need, scope, child, subjects, depth + 1);
                    else if (need.periods() && scalar(element) && (!need.named() || !subjects.isEmpty()))
                        observePeriod(key, element.toString(), row, dates);
                }
            }
            if (!scalar(value) || need.named() && subjects.isEmpty()) continue;
            if (need.periods()) observePeriod(key, value.toString(), row, dates);
            if (need.ids() && identifier(key) && facts.size() < MAX_FACTS) facts.add(new Fact(scope, subjects, key, value.toString()));
        }
        for (var date : dates) if (facts.size() < MAX_FACTS) facts.add(new Fact(scope, subjects, null, date));
    }

    private Set<BusinessIdentifierGuard.Reference> subjects(Need need, String scope, Map<?,?> schema,
                                                             Map<?,?> row, Set<BusinessIdentifierGuard.Reference> parent) {
        if (!need.named()) return Set.of();
        var matched = identifiers.references(need.text(), scope, schema, row);
        for (var inherited : parent) {
            if (row.containsKey(inherited.field())) continue;
            Object generic = row.get("id");
            if (generic != null && !inherited.value().equals(generic.toString())) continue;
            matched.add(inherited);
        }
        return Set.copyOf(matched);
    }

    private static boolean identifier(String key) {
        return BusinessIdentifierGuard.qualified(key) && !key.matches("(?i).*(?:token|password|secret|credential|accessKey).*");
    }

    private static boolean scalar(Object value) {
        return (value instanceof String || value instanceof Number) && !value.toString().isBlank() && value.toString().length() <= 80;
    }

    private static void observePeriod(String key, String raw, Map<?,?> row, Set<Period> dates) {
        if (Set.of("data","value","result","items","rows","records","list").contains(key)) periods(raw,dates,false);
        else calendar(key, raw, row, dates);
    }

    private static void calendar(String key, String raw, Map<?,?> row, Set<Period> dates) {
        String field = key.toLowerCase(Locale.ROOT);
        if (!CALENDAR_FIELD.matcher(field).matches()) return;
        if (raw.matches("0?[1-9]|1[0-2]|[Qq][1-4]")) {
            Object year = row.get("year");
            if (year != null && year.toString().matches("(19|20|21)\\d\\d")) {
                boolean quarter = field.contains("quarter") || field.contains("季");
                periods(year + (quarter && !raw.matches("[Qq].") ? "Q" : "-") + raw, dates, false);
            }
        } else periods(raw, dates, false);
    }

    private static void periods(String value, Set<Period> dates, boolean question) {
        if (!question && value.matches("\\d{6}")) value = value.substring(0,4) + "-" + value.substring(4);
        var months = DATE.matcher(value);
        while (months.find()) {
            if (!question && (months.start() != 0 || !value.substring(months.end()).matches("(?:[-./]?\\d{1,2}日?(?:[ T].*)?)?"))) continue;
            dates.add(new Period(YearMonth.of(Integer.parseInt(months.group(1)), Integer.parseInt(months.group(2))), false));
        }
        var quarters = QUARTER.matcher(value);
        while (quarters.find()) {
            if (!question && (quarters.start() != 0 || quarters.end() != value.length())) continue;
            dates.add(new Period(YearMonth.of(Integer.parseInt(quarters.group(1)),
                    (numeral(quarters.group(2) == null ? quarters.group(3) : quarters.group(2)) - 1) * 3 + 1), true));
        }
    }

    private static int numeral(String value) {
        int i = "一二三四五六七八九十".indexOf(value);
        return i < 0 ? Integer.parseInt(value) : i + 1;
    }
}
