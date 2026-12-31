package com.enterprise.ai.capability.semantic;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import static com.enterprise.ai.capability.semantic.SemanticInput.require;

@Repository
@RequiredArgsConstructor
class SemanticStore {
    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper json;

    record Directory(long id, int revision, Map<String, String> domains) {}
    record Project(long id, String code, int revision, ArrayNode domains, ArrayNode glossary, ArrayNode objects,
                   ArrayNode disputes, ArrayNode displayItems) {}
    record Card(String name, String kind, String domainKey, String domainName, ObjectNode data,
                boolean locked, int revision) {
        private String domainTitle(Map<String, String> domains) {
            return domainKey == null ? domainName : domains.getOrDefault(domainKey, domainName);
        }

        ObjectNode view(Map<String, String> domains) {
            return data.deepCopy().put("qualifiedName", name).put("assetKind", kind)
                    .put("domainKey", domainKey).put("domainName", domainTitle(domains))
                    .put("humanLocked", locked).put("revision", revision);
        }

        LinkedHashSet<String> termKeys() {
            var keys = new LinkedHashSet<String>();
            data.path("termKeys").forEach(key -> keys.add(key.asText()));
            for (var hint : data.path("argHints"))
                if (hint.hasNonNull("termKey")) keys.add(hint.path("termKey").asText());
            return keys;
        }

        void projectTerms(ObjectNode view) {
            var keys = termKeys();
            if (!keys.isEmpty()) keys.forEach(view.putArray("termKeys")::add);
        }

        private void projectObjects(ObjectNode view, String direction) {
            var pairs = new LinkedHashSet<ObjectNode>();
            collectObjects(pairs, data.path(direction));
            for (var usage : data.path("usages")) collectObjects(pairs, usage.path(direction));
            if (!pairs.isEmpty()) view.putArray(direction + "Objects").addAll(pairs);
        }

        private void collectObjects(LinkedHashSet<ObjectNode> pairs, JsonNode bindings) {
            for (var binding : bindings) {
                pairs.add(data.objectNode().put("object", binding.path("object").asText())
                        .put("identifier", binding.path("identifier").asText()));
            }
        }

        // Whitelist display fields. Parameter hints, evidence and operating instructions belong in detail only.
        ObjectNode directoryView(Map<String, String> domains) {
            var result = data.objectNode().put("qualifiedName", name).put("assetKind", kind)
                    .put("domainKey", domainKey).put("domainName", domainTitle(domains)).put("humanLocked", locked);
            var terms = termKeys();
            for (var field : data.path("fieldSemantics"))
                if (field.has("termKey")) terms.add(field.path("termKey").asText());
            if (!terms.isEmpty()) terms.forEach(result.putArray("termKeys")::add);
            projectObjects(result, "accepts");
            projectObjects(result, "provides");
            for (String key : List.of("summary", "coveredMetrics"))
                if (data.hasNonNull(key)) result.set(key, data.get(key));
            if (data.hasNonNull("pageLocations")) {
                var locations = result.putArray("pageLocations");
                for (var page : data.path("pageLocations")) {
                    if (!page.hasNonNull("pageKey") && !page.hasNonNull("routePath")) continue;
                    var location = locations.addObject();
                    for (String key : List.of("pageKey", "routePath", "cardTitle"))
                        if (page.hasNonNull(key)) location.set(key, page.get(key));
                }
            }
            return result;
        }

        boolean sameContent(Card other) {
            return other != null && kind.equals(other.kind) && Objects.equals(domainKey, other.domainKey)
                    && Objects.equals(domainName, other.domainName) && data.equals(other.data) && locked == other.locked;
        }
    }

    // Only dictionary objects without display mappings can skip loading. Source contracts
    // can change independently of the semantic revision.
    boolean unchanged(String code, long projectId, int revision) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM capability_scan_project p
                LEFT JOIN capability_project_semantics s ON s.project_id=p.id
                WHERE p.id=:id AND p.project_code=:code AND COALESCE(s.revision,0)=:revision
                  AND (s.project_id IS NULL OR
                       (s.glossary_json LIKE '{%' AND s.glossary_json NOT LIKE '%"displayItems"%'))
                """, Map.of("code", code, "id", projectId, "revision", revision), Integer.class) == 1;
    }

    // Directory pagination needs a stable revision, without loading the whole dictionary for every page.
    Directory directory(String code) {
        SemanticInput.safe(code, 96);
        var rows = jdbc.query("""
                SELECT p.id, p.project_code, COALESCE(s.revision, 0) AS revision, s.domains_json
                FROM capability_scan_project p LEFT JOIN capability_project_semantics s ON s.project_id=p.id
                WHERE p.project_code=:code
                """, Map.of("code", code), (rs, i) -> {
            require(code.equals(rs.getString("project_code")), "projectCode");
            var domains = rs.getInt("revision") > 0 ? domainNames(read(rs, "domains_json", ArrayNode.class))
                    : Map.<String, String>of();
            return new Directory(rs.getLong("id"), rs.getInt("revision"), domains);
        });
        require(rows.size() == 1, "projectCode");
        return rows.get(0);
    }

    static Map<String, String> domainNames(ArrayNode domains) {
        var names = new LinkedHashMap<String, String>();
        for (var row : domains) names.put(row.path("key").asText(), row.path("name").asText());
        return names;
    }

    // Lock the existing owner first. This serializes even two simultaneous first reports for one project.
    Project load(String code, boolean writing) {
        SemanticInput.safe(code, 96);
        List<Long> ids = jdbc.query("SELECT id, project_code FROM capability_scan_project WHERE project_code=:code"
                + (writing ? " FOR UPDATE" : ""), Map.of("code", code), (rs, i) -> {
            require(code.equals(rs.getString("project_code")), "projectCode");
            return rs.getLong("id");
        });
        require(ids.size() == 1, "projectCode");
        long id = ids.get(0);
        var rows = jdbc.query("""
                SELECT revision, domains_json, glossary_json, disputes_json
                FROM capability_project_semantics WHERE project_id=:id
                """, Map.of("id", id), (rs, i) -> {
            var dictionary = read(rs, "glossary_json", JsonNode.class);
            require(dictionary.isObject(), "glossary_json");
            return new Project(id, code, rs.getInt("revision"), read(rs, "domains_json", ArrayNode.class),
                    array(dictionary, "glossary"), array(dictionary, "objects"), read(rs, "disputes_json", ArrayNode.class),
                    dictionary.has("displayItems") ? array(dictionary, "displayItems") : json.createArrayNode());
        });
        return rows.isEmpty() ? new Project(id, code, 0, json.createArrayNode(), json.createArrayNode(),
                json.createArrayNode(), json.createArrayNode(), json.createArrayNode()) : rows.get(0);
    }

    private static ArrayNode array(JsonNode dictionary, String field) {
        var node = dictionary.path(field);
        require(node.isArray(), "glossary_json." + field);
        return (ArrayNode) node;
    }

    private <T> T read(ResultSet rs, String column, Class<T> type) throws SQLException {
        try {
            return json.readValue(rs.getString(column), type);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("无法读取业务语义 " + column, invalid);
        }
    }

    int save(Project before, ArrayNode domains, ArrayNode glossary, ArrayNode objects, ArrayNode disputes,
             ArrayNode displayItems, Long user, long now) {
        var dictionary = json.createObjectNode();
        dictionary.set("glossary", glossary);
        dictionary.set("objects", objects);
        if (!displayItems.isEmpty()) dictionary.set("displayItems", displayItems);
        var params = params(before, user, now).addValue("domains", domains.toString())
                .addValue("glossary", dictionary.toString()).addValue("disputes", disputes.toString());
        jdbc.update(before.revision() == 0 ? """
                INSERT INTO capability_project_semantics
                (project_id, project_code, domains_json, glossary_json, disputes_json, revision, updated_by, updated_at_ms)
                VALUES (:id,:code,:domains,:glossary,:disputes,1,:user,:now)
                """ : """
                UPDATE capability_project_semantics SET domains_json=:domains, glossary_json=:glossary,
                    disputes_json=:disputes, revision=revision+1, updated_by=:user, updated_at_ms=:now
                WHERE project_id=:id
                """, params);
        return before.revision() + 1;
    }

    private static MapSqlParameterSource params(Project project, Long user, long now) {
        return new MapSqlParameterSource("id", project.id()).addValue("code", project.code())
                .addValue("user", user, java.sql.Types.BIGINT).addValue("now", now);
    }

    void saveCard(Project project, Card card, Long user, long now) {
        var values = params(project, user, now).addValue("name", card.name()).addValue("kind", card.kind())
                .addValue("domain", card.domainKey()).addValue("title", card.domainName())
                .addValue("data", card.data().toString()).addValue("locked", card.locked() ? 1 : 0);
        jdbc.update(card.revision() == 0 ? """
                INSERT INTO capability_semantic_card
                (project_id, qualified_name, project_code, asset_kind, domain_key, domain_name, card_json,
                 human_locked, revision, updated_by, updated_at_ms)
                VALUES (:id,:name,:code,:kind,:domain,:title,:data,:locked,1,:user,:now)
                """ : """
                UPDATE capability_semantic_card SET domain_key=:domain, domain_name=:title, card_json=:data,
                    human_locked=:locked, revision=revision+1, updated_by=:user, updated_at_ms=:now
                WHERE project_id=:id AND qualified_name=:name AND asset_kind=:kind
                """, values);
    }

    void checkAssets(long projectId, List<Card> changes) {
        if (changes.isEmpty()) return;
        var params = Map.of("id", projectId, "names", changes.stream().map(Card::name).toList());
        var owners = jdbc.query("""
                SELECT qualified_name, 'BUSINESS_METHOD' AS asset_kind FROM capability_business_method_asset
                    WHERE project_id=:id AND qualified_name IN (:names) AND status <> 'REMOVED'
                UNION ALL
                SELECT qualified_name, 'HTTP_API' AS asset_kind FROM capability_http_api_asset
                    WHERE project_id=:id AND qualified_name IN (:names)
                """, params, (rs, i) -> Map.entry(rs.getString("qualified_name"), rs.getString("asset_kind")));
        for (var card : changes)
            require(owners.contains(Map.entry(card.name(), card.kind())), "qualifiedName / assetKind 与项目能力不匹配");
    }

    private static final String CARD_SCOPE = """
            FROM capability_semantic_card WHERE project_id=:id
              AND (asset_kind <> 'BUSINESS_METHOD' OR EXISTS (
                    SELECT 1 FROM capability_business_method_asset b
                    WHERE b.project_id=:id AND b.qualified_name=capability_semantic_card.qualified_name
                      AND b.status <> 'REMOVED'))
            """;
    private static final String CARDS = """
            SELECT qualified_name, asset_kind, domain_key, domain_name, card_json, human_locked, revision
            """ + CARD_SCOPE;

    private Card card(ResultSet rs) throws SQLException {
        return new Card(rs.getString("qualified_name"), rs.getString("asset_kind"), rs.getString("domain_key"),
                rs.getString("domain_name"), read(rs, "card_json", ObjectNode.class), rs.getInt("human_locked") == 1,
                rs.getInt("revision"));
    }

    Map<String, Card> cards(long id, Collection<String> names) {
        if (names != null && names.isEmpty()) return Map.of();
        var params = new MapSqlParameterSource("id", id).addValue("names", names);
        var rows = jdbc.query(CARDS + (names == null ? "" : " AND qualified_name IN (:names)"), params, (rs, i) -> card(rs));
        var result = new LinkedHashMap<String, Card>();
        rows.forEach(card -> result.put(card.name(), card));
        return result;
    }

    void counts(ObjectNode result, long id) {
        jdbc.query("""
                SELECT COUNT(*) AS total, SUM(human_locked) AS locked_count
                """ + CARD_SCOPE, Map.of("id", id), rs -> {
            result.put("cardCount", rs.getInt("total")).put("lockedCardCount", rs.getInt("locked_count"));
        });
    }

    void page(ObjectNode result, long id, List<String> names, String module, String keyword, int page, int size,
              Map<String, String> domains, Function<Card, ObjectNode> projection) {
        var params = new MapSqlParameterSource("id", id);
        String where = "";
        String historical = domains.isEmpty() ? "" : " AND (domain_key IS NULL OR domain_key NOT IN (:domainKeys))";
        if (!domains.isEmpty()) params.addValue("domainKeys", domains.keySet());
        if (!names.isEmpty()) {
            params.addValue("names", names);
            where += " AND qualified_name IN (:names)";
        }
        if (module != null && module.startsWith("project-module:")) {
            where += "\n" + formalModule(params, module.substring("project-module:".length()));
        } else if (module != null) {
            params.addValue("module", SemanticInput.safe(module, 120));
            var keys = domains.entrySet().stream().filter(e -> module.equals(e.getValue())).map(Map.Entry::getKey).toList();
            if (!keys.isEmpty()) params.addValue("moduleKeys", keys);
            where += " AND (domain_key=:module OR (domain_name=:module" + historical + ")"
                    + (keys.isEmpty() ? "" : " OR domain_key IN (:moduleKeys)") + ")";
        }
        if (keyword != null) {
            String term = SemanticInput.safe(keyword, 120).replace("!", "!!").replace("%", "!%").replace("_", "!_");
            params.addValue("term", "%" + term + "%");
            var keys = domains.entrySet().stream().filter(e -> e.getValue().toLowerCase(java.util.Locale.ROOT)
                    .contains(keyword.toLowerCase(java.util.Locale.ROOT))).map(Map.Entry::getKey).toList();
            if (!keys.isEmpty()) params.addValue("keywordKeys", keys);
            where += " AND (qualified_name LIKE :term ESCAPE '!' OR (domain_name LIKE :term ESCAPE '!'" + historical
                    + ") OR card_json LIKE :term ESCAPE '!'" + (keys.isEmpty() ? "" : " OR domain_key IN (:keywordKeys)") + ")";
        }
        result.put("total", jdbc.queryForObject("SELECT COUNT(*) " + CARD_SCOPE + where,
                params, Integer.class));
        params.addValue("size", size).addValue("offset", (page - 1L) * size);
        result.put("page", page).put("pageSize", size);
        var items = result.putArray("cards");
        jdbc.query(CARDS + where + " ORDER BY qualified_name LIMIT :size OFFSET :offset", params, rs -> {
            items.add(projection.apply(card(rs)));
        });
    }

    /** Match typed owners rather than card labels. A cross-reference makes a card discoverable, never executable. */
    private static String formalModule(MapSqlParameterSource params, String key) {
        boolean loose = "unclassified".equals(key);
        SemanticInput.require(loose || key.matches("m_[0-9a-f]{32}"), "module");
        if (!loose) params.addValue("scopeKey", key);
        String match = loose ? "a.primary_module_key IS NULL" : """
                EXISTS (SELECT 1 FROM capability_project_module m
                         WHERE m.project_id=:id AND m.module_key=:scopeKey AND m.status='ACTIVE')
                AND (a.primary_module_key=:scopeKey OR EXISTS (
                    SELECT 1 FROM capability_module_reference r WHERE r.project_id=:id
                      AND r.subject_type=x.kind AND r.subject_id=x.id AND r.module_key=:scopeKey))
                """;
        return """
                AND EXISTS (
                  SELECT 1 FROM (
                    SELECT id, qualified_name, 'BUSINESS_METHOD' AS kind
                      FROM capability_business_method_asset WHERE project_id=:id
                       AND accepted_revision_id IS NOT NULL AND status NOT IN ('UNACCEPTED','REMOVED')
                    UNION ALL
                    SELECT id, qualified_name, 'HTTP_API' AS kind
                      FROM capability_http_api_asset WHERE project_id=:id
                  ) x LEFT JOIN capability_module_assignment a
                    ON a.project_id=:id AND a.subject_type=x.kind AND a.subject_id=x.id
                  WHERE x.qualified_name=capability_semantic_card.qualified_name
                    AND x.kind=capability_semantic_card.asset_kind AND
                """ + match + ")";
    }
}
