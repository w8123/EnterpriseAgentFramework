package com.enterprise.ai.runtime.supervisor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class BusinessReadScope {
    private BusinessReadScope() {}

    // Only describe records already returned to this employee. Counts describe this page,
    // not the whole business system. Never turn observed values into a filter or replay a read.
    static void describeReadScope(Map<String, Object> payload, Map<String, Object> output,
                                  Map<String, Object> schema, Map<String, Object> arguments) {
        if (output == null) return;
        // Business HTTP responses can be wrapped once under data. Inspect only an
        // unambiguous envelope, never a nested detail or one of several datasets.
        Map<?, ?> page = output;
        if (output.get("data") instanceof Map<?, ?> data) {
            if (output.size() != 1) return;
            page = data;
        }
        List<?> rows = null;
        for (String key : List.of("items", "records", "rows")) {
            if (page.get(key) instanceof List<?> list) {
                if (rows != null) return;
                rows = list;
            }
        }
        if (rows == null || rows.size() > 48) return;
        if (rows.isEmpty() && !arguments.isEmpty()) {
            payload.put("_emptyReadNotice", "本次组合条件没有返回记录。检查是否自行添加了未经核实的分类、状态或过长关键词。"
                    + "若有，保留用户限定、权限和默认范围，用原问题中的核心名词单独检索并核对其余条件。"
                    + (arguments.containsKey("keyword") ? "查制度时取用户所说“制度”或“规范”前的主题词，去掉查找动词和后缀，勿使用明细名称。" : "")
                    + "不要重复相同查询。查不到依据时只说明无法核实，不要虚构制度、人员职责或操作步骤。");
            return;
        }
        if (rows.size() < 2 || !(schema.get("properties") instanceof Map<?, ?> properties)) return;
        var groups = new LinkedHashMap<String, Map<String,Integer>>();
        for (Object field : properties.keySet()) {
            if (!(field instanceof String key) || key.length() > 48
                    || !key.matches("(?:[a-zA-Z0-9_]+_)?(?:type|kind|category)|[a-zA-Z0-9]+(?:Type|Kind|Category)")) continue;
            var counts = new LinkedHashMap<String,Integer>();
            for (var row : rows) {
                if (!(row instanceof Map<?,?> record) || !(record.get(key) instanceof String code)
                        || !code.matches("[A-Z][A-Z0-9_]{0,31}")) {
                    counts.clear();
                    break;
                }
                counts.merge(code, 1, Integer::sum);
            }
            if (counts.size() > 1 && counts.size() <= 12) groups.put(key, counts);
            if (groups.size() >= 2) break;
        }
        if (!groups.isEmpty()) {
            payload.put("_pageTypeCounts", groups);
            // When the page has one unambiguous document number, make the membership
            // explicit. Never assign a type by interpreting the title, amount or purpose.
            String number = uniqueDocumentNumber(rows);
            if (number != null) {
                var membership = new LinkedHashMap<String, Map<String, List<String>>>();
                for (String field : groups.keySet()) {
                    var byType = new LinkedHashMap<String, List<String>>();
                    for (Object row : rows) {
                        var record = (Map<?, ?>) row;
                        byType.computeIfAbsent((String) record.get(field), k -> new ArrayList<>())
                                .add((String) record.get(number));
                    }
                    membership.put(field, byType);
                }
                payload.put("_pageTypeMembership", Map.of("field", number, "groups", membership));
            }
            payload.put("_rowScopeNotice", "本页混有不同业务类型。_pageTypeCounts 仅为本页各类型的记录数。"
                    + "只核对一种单据时，先锁定对应类型，再在组内按其他条件筛选和比对制度。"
                    + "最终列出的每个单号都必须属于该组，笔数不能超过该组的记录数。"
                    + "不同类型即使有相同用途也不能并入，不能用用途或制度中的分类替代单据本身的类型。");
        }
    }

    private static String uniqueDocumentNumber(List<?> rows) {
        String field = null;
        var seen = new java.util.HashSet<String>();
        for (Object row : rows) {
            if (!(row instanceof Map<?, ?> data)) return null;
            for (Object k : data.keySet()) {
                if (!(k instanceof String key) || !key.matches("[a-zA-Z][a-zA-Z0-9_]{0,39}(?:_no|No)")) continue;
                if (field != null && !field.equals(key)) return null;
                field = key;
            }
            if (field == null || !(data.get(field) instanceof String value)
                    || !value.matches("[A-Za-z0-9_-]{1,48}") || !seen.add(value)) return null;
        }
        return field;
    }
}
