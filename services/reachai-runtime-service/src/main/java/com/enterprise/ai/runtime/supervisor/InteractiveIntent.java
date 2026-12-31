package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.execution.interaction.ReadPaths;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.regex.Pattern;

/** Only explicit presentation requests. They never choose a tool, record, parameter or measure. */
record InteractiveIntent(boolean choice, String chart, boolean total, boolean extraInput) {
    static final InteractiveIntent NONE = new InteractiveIntent(false, "", false, false);
    private static final Pattern CHOOSE = Pattern.compile(
            "点选|(?:让|供|由)我(?:来|自己|手动)?选(?:择|一个|一项|一下)|我来选|\\b(?:let me|i want to) (?:pick|choose|select)\\b");
    private static final Pattern INPUT = Pattern.compile(
            "填写|填入|输入|手填|补充|录入|\\b(?:fill in|enter|type in|ask me for)\\b");
    // A calendar field can be selected without reading a list of business records.
    private static final Pattern PERIOD_INPUT = Pattern.compile(
            "(?:点?选(?:择)?(?:一下|一个|个|一段)?(?:查询|统计|起止|开始|结束)?(?:年(?:月|份|度)|月份|季度|日期|时间段|时间范围)"
                    + "|(?:年月|年份|年度|月份|季度|日期|时间段|时间范围)(?:让|由)我(?:来|自己)?点?选"
                    + "|(?:pick|choose|select) (?:a |the )?(?:month|year|date|quarter)\\b)");
    private static final Pattern BAR = Pattern.compile("柱状图|柱形图|条形图|\\bbar (?:chart|graph)\\b");
    private static final Pattern LINE = Pattern.compile("折线图|\\bline (?:chart|graph)\\b");
    private static final Pattern TOTAL = Pattern.compile("合计|总计|求和|\\b(?:show|include|display|give) (?:the |a )?total\\b");
    private static final Pattern ORDER = Pattern.compile(
            "升序|降序|从[小大多少高低早晚]到[小大多少高低早晚]|由[小大多少高低早晚]到[小大多少高低早晚]|排序|\\b(?:sort(?:ed)? by|ascending|descending)\\b");
    private static final Pattern TABLE = Pattern.compile("卡片|表格|表中|表里|表内|表尾|合计行|总计行|\\b(?:table|card)\\b");
    private static final Pattern DETAILS = Pattern.compile(
            "明细|单号|(?:逐|各|每一?)(?:笔|条|项|行|张)|\\b(?:details|line items|each (?:item|row|record))\\b");
    private static final Pattern GROUP_COUNT = Pattern.compile(
            "(?:按|每种|各类|分组).{0,20}(?:各几|各有|各多少|数量|笔数|条数|统计|计数|汇总)|\\b(?:group by|count by|counts? per)\\b");
    private static final Pattern NEGATION = Pattern.compile(
            "不要|无需|不需要|不用|别让|别用|别给|别显示|别画|别再|禁止|取消|不想|不显示|不提供|\\b(?:no|not|avoid|without|skip|don't)\\b");

    static InteractiveIntent from(String question, boolean resumed) {
        if (question == null || question.isBlank()) return NONE;
        boolean choose = false, bar = false, line = false, sum = false, input = false;
        for (String clause : question.toLowerCase(java.util.Locale.ROOT).split("[，,。;；！？!?\\n]|改用|改为")) {
            if (NEGATION.matcher(clause).find()) continue;
            boolean period = PERIOD_INPUT.matcher(clause).find();
            choose |= !period && CHOOSE.matcher(clause).find();
            bar |= BAR.matcher(clause).find();
            line |= LINE.matcher(clause).find();
            sum |= TOTAL.matcher(clause).find();
            input |= period || INPUT.matcher(clause).find();
        }
        return new InteractiveIntent(choose && !resumed, bar == line ? "" : bar ? "bar" : "line", sum, input);
    }

    String instructions(boolean typed) {
        if (!choice || !typed) return instructions();
        return """
                用户明确要自己点选。检索到目标后，根据选项的来源调用 reachai_ui_ask，不能先替用户选值查结果。
                目标字段自带枚举、完整的名称与代码对照或布尔值时，直接用 fields 指定字段，勿搜索额外选项或提供 valueKey。
                即使该字段可选或有默认值，用户明确要自己决定时仍要展示该选项。不要用文字模拟按钮。
                需要实际业务候选时，最后读取候选，再用 _uiPaths 中的路径与 valueKey 绑定。保留已知 arguments。
                若用户只选一个期间而目标要求起止两个参数，用同一选择填充两个参数，不要再让用户填写第二次。
                """;
    }

    String instructions() {
        if (choice) return "Read candidates, then ask for a clickable choice. Use itemsPath, labelPath, valuePath, "
                + "valueKey and nextTool. Do not present a table or pick for the user. "
                + (extraInput ? "Collect the other requested inputs." : "Omit fields unless another required input is missing. "
                        + "Every field blocks the click. Never ask for optional filters. Preserve known filters in arguments.");
        String hint = chart.isEmpty() ? "" : "Show a " + chart + " chart. Set chart=\"" + chart
                + "\" and labelPath/valuePath matching the displayed columns. ";
        return hint + (total ? "For a card include sumPath for the requested additive column. Use unitPath if available." : "");
    }

    boolean required() { return choice || !chart.isEmpty() || total; }

    // A numeric question need not be a request for a UI. A card can only sum the entire
    // projection, in source units. Keep explicit interactions and pinned continuations strict.
    boolean requiresCard(String question, boolean resumed) {
        return choice || !chart.isEmpty() || total && (resumed || matches(TABLE, question));
    }

    boolean orderedText(String question, boolean resumed) {
        return !resumed && !choice && chart.isEmpty() && matches(ORDER, question);
    }

    boolean detailTotalText(String question, boolean resumed) {
        return total && !requiresCard(question, resumed) && matches(DETAILS, question);
    }

    // A projection of source rows cannot represent a pivot or one count per group.
    boolean groupedCountText(String question, boolean resumed) {
        return !resumed && !requiresCard(question, false) && !matches(TABLE, question)
                && matches(GROUP_COUNT, question);
    }

    private static boolean matches(Pattern pattern, String question) {
        if (question == null) return false;
        for (String clause : question.toLowerCase(java.util.Locale.ROOT).split("[，,。;；！？!?\\n]|改用|改为"))
            if (!NEGATION.matcher(clause).find() && pattern.matcher(clause).find()) return true;
        return false;
    }

    boolean applicable(java.util.List<java.util.Map<String,Object>> paths, boolean typedInput) {
        return required() && paths.stream().anyMatch(p -> {
            if (!(p.get("rows") instanceof Number rows)) return false;
            // Tree projections count roots. The typed form separately verifies all selectable leaves.
            if (rows.intValue() == 1 && typedInput && choice)
                return p.get("childrenPaths") instanceof java.util.List<?> pathsToChildren
                        && !pathsToChildren.isEmpty() && pathsToChildren.stream().allMatch(InteractiveIntent::childPath);
            return rows.intValue() >= 2 && (!choice || rows.intValue() <= (typedInput ? 100 : 12));
        });
    }

    private static boolean childPath(Object value) {
        return value instanceof String path && path.matches("/[\\p{L}_][\\p{L}\\p{N}_-]{0,47}")
                && !ReadPaths.privateName(path)
                && !java.util.Set.of("/_measures", "/__proto__", "/prototype", "/constructor").contains(path);
    }

    boolean accepts(boolean ask, JsonNode spec) {
        if (choice) return ask && spec.path("valueKey").isTextual();
        if (ask) return true;
        return (chart.isEmpty() || chart.equals(spec.path("chart").asText()))
                && (!total || spec.path("sumPath").isTextual());
    }

    // A single server-verified choice is the requested input, even if the API has a default.
    // A planner still cannot promote other optional filters to mandatory inputs.
    boolean allowsFields(JsonNode spec, JsonNode schema, boolean declaredChoice) {
        if (!choice || extraInput || !spec.path("fields").isArray()) return true;
        if (declaredChoice && !spec.hasNonNull("valueKey") && spec.path("fields").size() == 1) return true;
        for (var field : spec.path("fields")) {
            var parts = field.path("key").asText("").split("\\.", -1);
            if (parts.length > 4) return false;
            JsonNode parent = schema;
            for (int i = 0; i < parts.length - 1; i++) parent = parent.path("properties").path(parts[i]);
            boolean required = false;
            for (var name : parent.path("required")) required |= parts[parts.length - 1].equals(name.textValue());
            if (!required) return false;
        }
        return true;
    }

    // Check the server's actual projection, including measure and unit policy, not just the model's request.
    boolean rendered(JsonNode extension) {
        if (choice || !chart.isEmpty() && !chart.equals(extension.at("/resultView/type").asText())) return false;
        if (!total) return true;
        for (var component : extension.at("/a2ui/messages/0/createSurface/components"))
            if ("tableTotal".equals(component.path("id").asText())) return true;
        return false;
    }
}
