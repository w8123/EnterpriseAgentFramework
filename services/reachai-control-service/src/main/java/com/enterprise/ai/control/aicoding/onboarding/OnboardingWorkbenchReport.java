package com.enterprise.ai.control.aicoding.onboarding;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** The saved batch describes scope. Only live coverage can authorize publication. */
final class OnboardingWorkbenchReport {
    private OnboardingWorkbenchReport() {}

    /** Keep module selection and progress independent of the size of the operation inventory. */
    static List<Map<String, Object>> moduleCards(JsonNode root) {
        var cards = new ArrayList<Map<String, Object>>();
        for (var module : root.path("modules")) {
            var card = new LinkedHashMap<String, Object>();
            for (var key : List.of("moduleKey", "moduleName", "formalModuleKey", "status", "description")) {
                if (module.hasNonNull(key)) card.put(key, module.path(key).asText());
            }
            card.put("selected", module.path("selected").asBoolean());
            card.put("recommended", module.path("recommended").asBoolean());
            card.put("pageCount", module.path("pages").size());
            card.put("capabilityCount", module.path("capabilities").size());
            cards.add(card);
        }
        return cards;
    }

    static Map<String, Object> summarize(JsonNode root, String projectCode) {
        var excluded = new HashSet<String>();
        for (var item : root.path("excludedItems")) excluded.add(item.path("target").asText());
        for (var item : root.path("pendingRiskItems")) {
            if (!"KEEP_WITH_APPROVAL".equals(item.path("resolution").asText())) {
                excluded.add(item.path("itemKey").asText());
            }
        }
        var project = new HashMap<String, Kind>();
        var rows = new ArrayList<Map<String, Object>>();
        for (var module : root.path("modules")) {
            var status = module.path("status").asText();
            if (!"OPENED".equals(status) && (!module.path("selected").asBoolean() || skipped(status))) continue;
            var methods = new HashMap<String, Kind>();
            var topics = new LinkedHashSet<String>();
            for (var method : module.path("capabilities")) {
                String name = method.path("name").asText();
                if (name.isBlank() || skipped(method.path("status").asText())
                        || excluded.contains(name) || excluded.contains(projectCode + ":" + name)) continue;
                methods.merge(name, kind(method.path("sideEffect").asText()), Kind::merge);
                // A description is optional. Fall back to distinct business topics.
                if (topics.size() < 3) {
                    String title = method.path("title").asText().strip();
                    int separator = title.indexOf(" · ");
                    if (separator > 0) title = title.substring(0, separator);
                    if (!title.isBlank()) topics.add(title);
                }
            }
            methods.forEach((name, kind) -> project.merge(name, kind, Kind::merge));
            var row = counts(methods);
            row.put("name", module.path("moduleName").asText(module.path("moduleKey").asText()));
            row.put("summary", description(module, topics));
            rows.add(row);
        }
        var report = counts(project);
        report.put("modules", rows);
        return report;
    }

    private static String description(JsonNode module, Set<String> topics) {
        var text = module.path("description").asText("").strip();
        if (text.isEmpty()) text = String.join("、", topics);
        if (text.isEmpty()) return "暂无模块说明";
        return text.codePointCount(0, text.length()) > 80 ? text.substring(0, text.offsetByCodePoints(0, 79)) + "…" : text;
    }

    private static boolean skipped(String status) {
        return switch (status.toUpperCase(Locale.ROOT)) {
            case "EXCLUDED", "SKIP", "SKIPPED" -> true;
            default -> false;
        };
    }

    private enum Kind {
        READ, WRITE, UNKNOWN;

        static Kind merge(Kind previous, Kind next) {
            return previous == next ? previous : UNKNOWN;
        }
    }

    static boolean isWrite(String effect) {
        return kind(effect) == Kind.WRITE;
    }

    private static Kind kind(String effect) {
        return switch (effect.toUpperCase(Locale.ROOT)) {
            case "READ", "READ_ONLY", "NONE" -> Kind.READ;
            case "WRITE", "IDEMPOTENT_WRITE", "IRREVERSIBLE" -> Kind.WRITE;
            default -> Kind.UNKNOWN;
        };
    }

    private static Map<String, Object> counts(Map<String, Kind> methods) {
        var counts = new LinkedHashMap<String, Object>();
        counts.put("query", Collections.frequency(methods.values(), Kind.READ));
        counts.put("write", Collections.frequency(methods.values(), Kind.WRITE));
        counts.put("total", methods.size());
        return counts;
    }
}
