package com.enterprise.ai.common.analytics;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** A request-local page walk over one read contract. The caller authenticates and dispatches each fetch. */
public final class VerifiedReadPages {
    private VerifiedReadPages() {}

    public enum Mode { LIST, AGGREGATE, METRIC }
    public record Batch(List<Map<?,?>> rows, Map<String,Object> coverage, boolean complete) {}
    public static final int PAGE_LIMIT = 8;
    private static final int ROW_LIMIT = 800;
    private static final int CHAR_LIMIT = 512_000;
    private static final List<String> PAGES = List.of("pageNo", "pageNum", "pageNumber", "current", "page", "pageIndex");
    private static final List<String> SIZES = List.of("pageSize", "size", "limit");
    private static final List<String> ROWS = List.of("items", "records", "rows", "list");
    private static final List<String> TOTALS = List.of("total", "totalCount", "totalElements");

    public record Continuation(int page, long total) {}
    private static Map<String,Object> copyObject(Object value) {
        var result = new LinkedHashMap<String,Object>();
        if (value instanceof Map<?,?> map) map.forEach((key, item) -> result.put(String.valueOf(key), item));
        return result;
    }

    private record Page(String key, boolean wrapped, List<?> rows, Long total, Map<?,?> envelope) {}
    private record Paging(String container, String number, int start, int pageSize, int lastPage) {
        Map<String,Object> at(Map<String,Object> args, int nextPage) {
            var next = new LinkedHashMap<>(args);
            if (container == null) next.put(number, nextPage);
            else {
                var child = copyObject(args.get(container));
                child.put(number, nextPage);
                next.put(container, child);
            }
            return next;
        }
    }

    public static Map<String,Object> resumeArguments(Map<String,Object> schema, Map<String,Object> prior, Continuation cursor) {
        var paging = paging(schema, prior);
        if (paging == null || cursor == null || cursor.page <= paging.start || cursor.page > paging.lastPage
                || (long)(cursor.page - 1) * paging.pageSize >= cursor.total)
            throw new IllegalArgumentException("The previous page cannot be continued. Verify the scope.");
        return paging.at(prior, cursor.page);
    }

    public static void removePaging(Map<String,Object> args, Map<String,Object> schema) {
        // "size" and "current" can themselves be business filters. Remove only a verified page pair.
        var paging = paging(schema, args);
        if (paging == null) return;
        var target = paging.container == null ? args : copyObject(args.get(paging.container));
        target.remove(paging.number);
        target.remove(one(target, SIZES));
        if (paging.container != null) {
            if (target.isEmpty()) args.remove(paging.container);
            else args.put(paging.container, target);
        }
    }

    public static boolean permitted(Map<String,Object> schema, Map<String,Object> args, Continuation cursor) {
        var paging = paging(schema, args);
        return paging != null && paging.start == (cursor == null ? 1 : cursor.page);
    }

    private static long integer(Object value, long fallback) {
        if (!(value instanceof Number number)) return fallback;
        try { return new BigDecimal(number.toString()).longValueExact(); }
        catch (NumberFormatException | ArithmeticException e) { return fallback; }
    }

    private static String one(Map<?,?> map, List<String> names) {
        var found = names.stream().filter(map::containsKey).toList();
        return found.size() == 1 ? found.get(0) : null;
    }

    private static Page page(Map<String,Object> output) {
        if (output == null) return null;
        boolean nested = output.get("data") instanceof Map<?,?>;
        Map<?,?> data = nested ? (Map<?,?>)output.get("data") : output;
        if (nested && (ROWS.stream().anyMatch(output::containsKey) || TOTALS.stream().anyMatch(output::containsKey))) return null;
        String key = one(data, ROWS);
        if (key == null || !(data.get(key) instanceof List<?> rows)) return null;
        String total = one(data, TOTALS);
        long count = total == null ? -1 : integer(data.get(total), -1);
        return new Page(key, nested, rows, count < 0 ? null : count, data);
    }

    private static Paging paging(Map<String,Object> schema, Map<String,Object> args) {
        if (!(schema.get("properties") instanceof Map<?,?> fields)) return null;
        var found = new ArrayList<Paging>();
        if (!probe(null, schema, args, found)) return null;
        for (var item : args.entrySet()) {
            if (item.getValue() instanceof Map<?,?> nested && fields.get(item.getKey()) instanceof Map<?,?> input
                    && !probe(item.getKey(), input, nested, found)) return null;
        }
        return found.size() == 1 ? found.get(0) : null;
    }

    private static boolean probe(String container, Map<?,?> schema, Map<?,?> args, List<Paging> found) {
        if (args.keySet().stream().anyMatch(k -> String.valueOf(k).matches("(?i).*cursor.*|offset|startRow|pageToken|nextToken"))) return false;
        if (PAGES.stream().noneMatch(args::containsKey) && SIZES.stream().noneMatch(args::containsKey)) return true;
        var page = validatePaging(container, schema, args);
        if (page == null) return false;
        found.add(page);
        return true;
    }

    private static Paging validatePaging(String container, Map<?,?> schema, Map<?,?> args) {
        if (!(schema.get("properties") instanceof Map<?,?> fields)) return null;
        String page = one(fields, PAGES), size = one(fields, SIZES);
        if (page == null || size == null || !page.equals(one(args, PAGES)) || !size.equals(one(args, SIZES))
                || !(fields.get(page) instanceof Map<?,?> p)
                || !(fields.get(size) instanceof Map<?,?> s) || !"integer".equals(p.get("type"))
                || !"integer".equals(s.get("type")) || Boolean.TRUE.equals(p.get("readOnly"))
                || Boolean.TRUE.equals(s.get("readOnly")) || p.containsKey("enum")
                || p.containsKey("const") || p.containsKey("exclusiveMinimum")
                || p.containsKey("exclusiveMaximum") || p.containsKey("multipleOf")
                || integer(p.get("minimum"), 1) != 1 || integer(p.get("default"), 1) == 0
                || ("pageIndex".equals(page) && !p.containsKey("minimum") && !p.containsKey("default"))) return null;
        long n = integer(args.get(size), -1);
        long last = p.containsKey("maximum") ? integer(p.get("maximum"), -1) : Integer.MAX_VALUE;
        long start = integer(args.get(page), -1);
        return n > 0 && n <= 100 && start > 0 && start <= last && start <= Integer.MAX_VALUE
                ? new Paging(container, page, (int)start, (int)n, (int)Math.min(last, Integer.MAX_VALUE)) : null;
    }

    public static Map<String,Object> describe(Map<String,Object> output, Map<String,Object> args) {
        Page page = page(output);
        if (page == null) return Map.of();
        boolean complete = initial(args) && initial(output) && initial(page.envelope)
                && args.values().stream().noneMatch(v -> v instanceof Map<?,?> m && !initial(m))
                && page.total != null && page.total == page.rows.size()
                && !incomplete(output) && !incomplete(page.envelope);
        return status(complete, page.rows.size(), 1, page.total, complete ? "TOTAL_MATCHED" : "PAGE_ONLY");
    }

    private static boolean initial(Map<?,?> values) {
        return PAGES.stream().allMatch(k -> !values.containsKey(k) || integer(values.get(k), -1) == 1)
                && values.keySet().stream().noneMatch(k -> String.valueOf(k).matches("(?i).*cursor.*|offset|startRow|pageToken|nextToken"));
    }

    // LIST normalises the verified source array to items. Do not rebase unrelated response paths.
    public static String listPath(Map<String,Object> original) {
        var page = page(original);
        return page == null ? null : (page.wrapped ? "data." : "") + page.key + "[]";
    }

    public static boolean incomplete(Map<?,?> map) {
        return Boolean.TRUE.equals(map.get("truncated")) || Boolean.TRUE.equals(map.get("partial"))
                || Boolean.TRUE.equals(map.get("hasNext")) || Boolean.TRUE.equals(map.get("hasMore"))
                || map.get("nextCursor") != null || map.get("nextPageToken") != null;
    }

    private static Map<String,Object> status(boolean complete, int rows, int pages, Long total, String reason) {
        var status = new LinkedHashMap<String,Object>();
        status.put("complete", complete);
        status.put("received", rows);
        status.put("pages", pages);
        if (total != null) status.put("reportedTotal", total);
        status.put("reason", reason);
        if (!complete) status.put("notice", "只核实了部分范围，禁止将本页、截断或未完成的结果作为全部记录汇总。");
        return status;
    }

    private static Batch stop(int rows, int pages, Long total, String reason) {
        // An unsuccessful full read must not expose a plausible subset as its answer or as a summable UI result.
        return new Batch(List.of(), status(false, rows, pages, total, reason), false);
    }

    public static Batch collect(ObjectMapper json, Mode mode, int maxPages, Map<String,Object> schema,
                                Map<String,Object> args, Map<String,Object> first, Continuation cursor,
                                Function<Map<String,Object>, Map<String,Object>> fetch) {
        var paging = paging(schema, args);
        var initial = page(first);
        if (initial == null || initial.total == null || paging == null || paging.start != (cursor == null ? 1 : cursor.page)
                || cursor != null && (initial.total != cursor.total || mode != Mode.LIST))
            return stop(initial == null ? 0 : initial.rows.size(), 1, initial == null ? null : initial.total, "UNVERIFIED_PAGING");
        var rows = new ArrayList<Map<?,?>>();
        var seen = new HashSet<Object>();
        int pages = 0, chars = 0;
        long total = initial.total;
        long remaining = total - (long)(paging.start - 1) * paging.pageSize;
        boolean list = mode == Mode.LIST;
        if (maxPages < 1 || maxPages > PAGE_LIMIT) return stop(0, 1, total, "PAGE_LIMIT");
        if (mode == Mode.METRIC && (total > ROW_LIMIT || total > (long)Math.min(maxPages, paging.lastPage) * paging.pageSize))
            return stop(0, 1, total, "PAGE_LIMIT");
        var output = first;
        while (true) {
            var part = page(output);
            if (part == null || part.total == null || total != part.total || !initial.key.equals(part.key)
                    || initial.wrapped != part.wrapped || !java.util.Objects.equals(first.get("_measures"), output.get("_measures"))
                    || mode == Mode.METRIC && part.wrapped && part.envelope.containsKey("_measures")
                    || !validPage(output, part, paging, paging.start + pages, remaining - rows.size()))
                return stop(rows.size(), pages, total, "INCONSISTENT_PAGE");
            // Stop at a page boundary. Never carry partial row JSON or a result cache across turns.
            int pageChars = json.valueToTree(part.rows).toString().length();
            if (list && chars + pageChars > 48_000) {
                if (pages == 0) return stop(0, 0, total, "REDUCE_PAGE_SIZE");
                break;
            }
            chars += pageChars;
            for (var item : part.rows) {
                if (!(item instanceof Map<?,?> row)) return stop(rows.size(), pages, total, "INVALID_ROW");
                // A business object may have many different observations, one per period.
                Object identity = mode == Mode.METRIC || row.get("id") == null ? row : row.get("id");
                if (!seen.add(identity)) return stop(rows.size(), pages, total, "DUPLICATE_ROW");
                if (chars > CHAR_LIMIT || rows.size() >= ROW_LIMIT) return stop(rows.size(), pages, total, "SIZE_LIMIT");
                rows.add(row);
            }
            pages++;
            if (rows.size() == remaining) break;
            if ((long)paging.start + pages > paging.lastPage) return stop(rows.size(), pages, total, "PAGE_LIMIT");
            if (pages >= maxPages) {
                if (list) break;
                return stop(rows.size(), pages, total, "PAGE_LIMIT");
            }
            output = fetch.apply(paging.at(args, paging.start + pages));
            if (output == null) return stop(rows.size(), pages, total, "PAGE_UNAVAILABLE");
        }
        if (list && (cursor != null || rows.size() < remaining)) {
            var coverage = status(false, rows.size(), pages, total, rows.size() < remaining ? "PAGE_LIMIT" : "LAST_SEGMENT");
            coverage.put("firstPage", paging.start);
            coverage.put("lastPage", paging.start + pages - 1);
            if (rows.size() < remaining) coverage.put("nextPage", paging.start + pages);
            return new Batch(rows, coverage, false);
        }
        var coverage = status(true, rows.size(), pages, total, "TOTAL_MATCHED");
        return new Batch(rows, coverage, true);
    }

    private static boolean validPage(Map<?,?> output, Page page, Paging paging, int number, long remaining) {
        boolean last = remaining <= paging.pageSize;
        for (Map<?,?> m : List.of(output, page.envelope)) {
            if (Boolean.FALSE.equals(m.get("complete")) || m.get("nextPage") != null
                    && (last || integer(m.get("nextPage"), -1) != (long)number + 1)
                    || m.keySet().stream().anyMatch(k -> String.valueOf(k).matches("(?i).*cursor.*|offset|startRow|pageToken|nextToken"))
                    || Boolean.TRUE.equals(m.get("truncated")) || Boolean.TRUE.equals(m.get("partial"))
                    || m.get("nextCursor") != null || m.get("nextPageToken") != null || last && incomplete(m)
                    || !last && (Boolean.FALSE.equals(m.get("hasNext")) || Boolean.FALSE.equals(m.get("hasMore")))) return false;
            for (String key : PAGES) if (m.containsKey(key) && integer(m.get(key), -1) != number) return false;
            for (String key : SIZES) if (m.containsKey(key) && integer(m.get(key), -1) != paging.pageSize) return false;
        }
        return page.rows.size() == Math.min(remaining, paging.pageSize);
    }

    public static Map<String,Object> normalizedList(Map<String,Object> first, Batch batch) {
        if (!batch.complete && !batch.coverage.containsKey("firstPage")) return Map.of();
        var page = page(first);
        if (page == null) return Map.of();
        var rows = batch.rows;
        var result = new LinkedHashMap<String,Object>();
        result.put("items", rows);
        if (batch.complete) result.put("total", rows.size());
        if (first.containsKey("_measures")) {
            // Changing the path to /items must not silently remove a non-additive measure restriction.
            var mapped = new LinkedHashMap<String,Object>();
            String prefix = path(page) + "/";
            if (first.get("_measures") instanceof Map<?,?> measures)
                measures.forEach((k,v) -> {
                    if (k instanceof String key && key.startsWith(prefix)) mapped.put("/items/" + key.substring(prefix.length()), v);
                });
            result.put("_measures", mapped);
        }
        return result;
    }

    public static String pointer(Map<String,Object> first) {
        return path(page(first));
    }

    private static String path(Page page) {
        return (page.wrapped ? "/data/" : "/") + page.key;
    }
}
