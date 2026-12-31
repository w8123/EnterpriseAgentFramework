package com.enterprise.ai.capability.catalog.httpapi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Optional read-only semantic card enrichment for HTTP API MCP tool projections.
 * Never alters executable contract hashes, parameters, or risk floors; fails open to empty hints.
 */
@Component
@RequiredArgsConstructor
public class HttpApiSemanticHintReader {

    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper json;

    public Map<String, Hints> readBatch(long projectId, String projectCode, java.util.List<String> names) {
        if (names.isEmpty()) return Map.of();
        try {
            var rows = jdbc.query("""
                    SELECT c.qualified_name, c.domain_key, c.domain_name, c.card_json, s.domains_json
                    FROM capability_semantic_card c
                    LEFT JOIN capability_project_semantics s ON s.project_id = c.project_id
                    WHERE c.project_id = :projectId AND c.project_code = :projectCode
                      AND c.asset_kind = 'HTTP_API' AND c.qualified_name IN (:names)
                    """, Map.of("projectId", projectId, "projectCode", projectCode, "names", names),
                    (rs, index) -> Map.entry(rs.getString("qualified_name"), parseRow(rs.getString("domain_key"),
                            rs.getString("domain_name"), rs.getString("card_json"), rs.getString("domains_json"))));
            var result = new LinkedHashMap<String, Hints>();
            rows.forEach(row -> result.putIfAbsent(row.getKey(), row.getValue()));
            return result;
        } catch (RuntimeException unavailable) {
            return Map.of();
        }
    }

    public Hints read(Long projectId, String projectCode, String qualifiedName) {
        if (projectId == null || projectId <= 0 || !StringUtils.hasText(projectCode)
                || !StringUtils.hasText(qualifiedName)) {
            return Hints.EMPTY;
        }
        try {
            var rows = jdbc.query("""
                    SELECT c.domain_key, c.domain_name, c.card_json, s.domains_json
                    FROM capability_semantic_card c
                    LEFT JOIN capability_project_semantics s ON s.project_id = c.project_id
                    WHERE c.project_id = :projectId
                      AND c.project_code = :projectCode
                      AND c.asset_kind = 'HTTP_API'
                      AND c.qualified_name = :qualifiedName
                    LIMIT 1
                    """,
                    Map.of("projectId", projectId,
                            "projectCode", projectCode.trim(),
                            "qualifiedName", qualifiedName.trim()),
                    (rs, index) -> parseRow(
                            rs.getString("domain_key"),
                            rs.getString("domain_name"),
                            rs.getString("card_json"),
                            rs.getString("domains_json")));
            return rows.isEmpty() ? Hints.EMPTY : rows.get(0);
        } catch (RuntimeException unavailable) {
            return Hints.EMPTY;
        }
    }

    private Hints parseRow(String domainKey, String domainName, String cardJson, String domainsJson) {
        try {
            String resolvedDomain = trimToNull(domainName);
            if (StringUtils.hasText(domainKey) && StringUtils.hasText(domainsJson)) {
                JsonNode domains = json.readTree(domainsJson);
                if (domains != null && domains.isArray()) {
                    for (JsonNode row : domains) {
                        if (domainKey.trim().equals(row.path("key").asText(""))) {
                            String title = trimToNull(row.path("name").asText(null));
                            if (title != null) {
                                resolvedDomain = title;
                            }
                            break;
                        }
                    }
                }
            }
            if (!StringUtils.hasText(cardJson)) {
                return new Hints(resolvedDomain, null, Map.of());
            }
            JsonNode card = json.readTree(cardJson);
            if (card == null || !card.isObject()) {
                return new Hints(resolvedDomain, null, Map.of());
            }
            String summary = trimToNull(card.path("summary").asText(null));
            Map<String, String> argDescriptions = new LinkedHashMap<>();
            if (card.path("argHints").isArray()) {
                for (JsonNode hint : card.path("argHints")) {
                    String name = trimToNull(hint.path("name").asText(null));
                    if (name == null) {
                        continue;
                    }
                    String desc = formatArgHint(hint);
                    if (desc != null) {
                        argDescriptions.putIfAbsent(name, desc);
                    }
                }
            }
            return new Hints(resolvedDomain, summary, Map.copyOf(argDescriptions));
        } catch (Exception ignored) {
            return Hints.EMPTY;
        }
    }

    private static String formatArgHint(JsonNode hint) {
        String description = trimToNull(hint.path("description").asText(null));
        JsonNode codeMap = hint.get("codeMap");
        StringBuilder builder = new StringBuilder();
        if (description != null) {
            builder.append(description);
        }
        if (codeMap != null && codeMap.isObject() && !codeMap.isEmpty()) {
            if (!builder.isEmpty()) {
                builder.append("（取值：");
            } else {
                builder.append("取值：");
            }
            int count = 0;
            var entries = codeMap.fields();
            while (entries.hasNext() && count < 12) {
                var entry = entries.next();
                if (count++ > 0) {
                    builder.append(", ");
                }
                builder.append(entry.getKey()).append('=').append(entry.getValue().asText(""));
            }
            if (description != null) {
                builder.append('）');
            }
        }
        String text = builder.toString().trim();
        if (text.isEmpty()) {
            return null;
        }
        return text.length() <= 300 ? text : text.substring(0, 300);
    }

    private static String trimToNull(String raw) {
        return StringUtils.hasText(raw) ? raw.trim() : null;
    }

    public record Hints(String domainName, String summary, Map<String, String> parameterDescriptions) {
        public static final Hints EMPTY = new Hints(null, null, Map.of());
    }
}
