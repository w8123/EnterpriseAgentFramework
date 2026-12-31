package com.enterprise.ai.capability.semantic;

import com.enterprise.ai.capability.semantic.SemanticStore.Card;
import com.enterprise.ai.capability.semantic.SemanticStore.Project;
import com.enterprise.ai.capability.semantic.SemanticUsageContracts.Submission;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.capability.semantic.SemanticInput.*;

@Service
@RequiredArgsConstructor
public class ProjectSemanticService {
    private final SemanticStore store;
    private final ObjectMapper json;
    private final SemanticUsageContracts usageContracts;

    private static List<String> checkedNames(List<String> names) {
        var selected = names == null ? List.<String>of() : names;
        require(selected.size() <= 150, "qualifiedNames");
        selected.forEach(n -> safe(n, QUALIFIED_NAME_LIMIT));
        return selected;
    }

    @Transactional(readOnly = true)
    public ObjectNode directory(String code, List<String> names, String module, String keyword, int page, int size) {
        var selected = checkedNames(names);
        require(page > 0 && size > 0 && size <= 150, "page / pageSize");
        var directory = store.directory(code);
        var result = json.createObjectNode().put("projectId", directory.id()).put("projectCode", code)
                .put("revision", directory.revision());
        store.page(result, directory.id(), selected, module, keyword, page, size, directory.domains(),
                row -> row.directoryView(directory.domains()));
        return result;
    }

    @Transactional(readOnly = true)
    public ObjectNode get(String code, List<String> names, String module, String keyword, int page, Integer size) {
        var selected = checkedNames(names);
        int limit = size != null ? size : selected.isEmpty() ? 0 : selected.size();
        require(page > 0 && limit >= 0 && limit <= 150, "page / pageSize");
        var project = store.load(code, false);
        var result = overview(project);
        if (limit == 0) {
            var cards = project.displayItems().isEmpty() ? Map.<String, Card>of() : store.cards(project.id(), null);
            var inventory = new DisplayInventory(project, usageContracts, cards, project.glossary(), project.disputes());
            inventory.describe(project.displayItems(), result);
        }
        result.set("disputes", project.disputes());
        int open = 0;
        for (var row : project.disputes()) if ("OPEN".equals(row.path("status").asText())) open++;
        result.put("openDisputeCount", open);
        store.counts(result, project.id());
        if (limit > 0) {
            var domains = SemanticStore.domainNames(project.domains());
            store.page(result, project.id(), selected, module, keyword, page, limit, domains, row -> row.view(domains));
        }
        return result;
    }

    private ObjectNode overview(Project project) {
        var result = json.createObjectNode().put("projectId", project.id()).put("projectCode", project.code())
                .put("revision", project.revision());
        result.set("domains", project.domains());
        result.set("glossary", project.glossary());
        result.set("objects", project.objects());
        return result;
    }

    @Transactional(readOnly = true)
    public ObjectNode snapshot(String code, Long knownProjectId, Integer knownRevision) {
        if (knownProjectId != null && knownRevision != null && store.unchanged(code, knownProjectId, knownRevision)) {
            return json.createObjectNode().put("projectId", knownProjectId).put("revision", knownRevision)
                    .put("unchanged", true);
        }
        var project = store.load(code, false);
        var result = overview(project);
        // Source locations are for reviewers only, including evidence nested in dictionaries.
        // The original dictionary is also needed to verify display pins before projecting them.
        if (!project.displayItems().isEmpty()) result.set("glossary", project.glossary().deepCopy());
        for (var term : result.path("glossary")) ((ObjectNode) term).remove("evidence");
        for (var object : result.path("objects"))
            for (var view : object.path("perspectives")) ((ObjectNode) view).remove("evidence");
        var resolved = result.putArray("disputes");
        var blocked = disputedNames(project.disputes());
        for (var item : project.disputes()) {
            if (!"RESOLVED".equals(item.path("status").asText())) continue;
            var conclusion = resolved.addObject();
            for (var key : List.of("id", "module", "title", "status", "selectedOption", "resolutionNote"))
                if (item.hasNonNull(key)) conclusion.set(key, item.get(key));
            for (var option : item.path("options"))
                if (option.path("key").equals(item.get("selectedOption"))) conclusion.set("decision", option);
        }
        var cards = result.putObject("cards");
        var domains = SemanticStore.domainNames(project.domains());
        var glossary = index(project.glossary(), "key", 96);
        var rows = store.cards(project.id(), null);
        rows.forEach((name, row) -> {
            var view = row.view(domains);
            row.projectTerms(view);
            for (var hint : view.path("argHints")) {
                if (!hint.hasNonNull("termKey") || hint.hasNonNull("codeMap")) continue;
                var entry = glossary.get(hint.path("termKey").asText());
                if (entry != null && entry.path("codeMapping").isObject())
                    ((ObjectNode) hint).set("codeMap", entry.get("codeMapping"));
            }
            view.remove(List.of("qualifiedName", "humanLocked", "revision"));
            boolean block = blocked.contains(name);
            projectBindings(view, block);
            for (var usage : view.path("usages")) projectBindings((ObjectNode) usage, block);
            cards.set(name, view);
        });
        if (!project.displayItems().isEmpty())
            new DisplayInventory(project, usageContracts, rows, project.glossary(), project.disputes())
                    .project(project.displayItems(), cards);
        return result;
    }

    static Set<String> disputedNames(ArrayNode disputes) {
        var names = new HashSet<String>();
        for (var item : disputes)
            if ("OPEN".equals(item.path("status").asText()))
                names.addAll(strings(item, "qualifiedNames", 150, QUALIFIED_NAME_LIMIT));
        return names;
    }

    private static void projectBindings(ObjectNode view, boolean block) {
        view.remove("evidence");
        if (view.get("fieldSemantics") instanceof ArrayNode fields) {
            for (int i = fields.size() - 1; i >= 0; i--) {
                var field = (ObjectNode) fields.get(i);
                if (block && field.has("termKey")) fields.remove(i);
                else field.remove("evidence");
            }
        }
        for (String key : List.of("accepts", "provides")) {
            if (block) view.remove(key);
            else for (var entry : view.path(key)) ((ObjectNode) entry).remove("evidence");
        }
        if (block) view.remove("ioContractHash");
    }

    @Transactional
    public ObjectNode upsert(String code, ObjectNode input, Long actor) {
        fields(input, "source", "domains", "glossary", "objects", "disputes", "cards",
                "displayItems", "expectedRevision", "preview");
        require(!input.has("preview") || input.path("preview").isBoolean(), "preview");
        boolean preview = input.path("preview").asBoolean();
        String source = required(input, "source", 16);
        boolean console = "CONSOLE".equals(source);
        require("AI".equals(source) || console && actor != null && actor > 0, "source");
        var project = store.load(code, !preview);
        if (input.has("expectedRevision")) require(input.path("expectedRevision").isIntegralNumber()
                && input.path("expectedRevision").canConvertToInt()
                && input.path("expectedRevision").intValue() == project.revision(), "语义已变化，请刷新预览");
        var domains = merge(project.domains(), input, "domains", "key", 300, console);
        var glossary = merge(project.glossary(), input, "glossary", "key", 5000, console);
        var objects = merge(project.objects(), input, "objects", "key", 500, console);
        boolean objectsChanged = !objects.equals(project.objects());
        var identifiers = new LinkedHashMap<String, Set<String>>();
        for (var object : objects)
            identifiers.put(object.path("key").asText(), index(object.path("identifiers"), "key", 96).keySet());
        var disputes = merge(project.disputes(), input, "disputes", "id", 2000, console);
        var incoming = index(list(input, "cards", 150), "qualifiedName", QUALIFIED_NAME_LIMIT);
        var metrics = metricIndex(glossary, objects);
        boolean checkAll = objectsChanged || metricReferencesChanged(project.glossary(), metrics);
        boolean displays = input.has("displayItems") || preview && !project.displayItems().isEmpty();
        var existing = store.cards(project.id(), checkAll || displays ? null : incoming.keySet());
        var terms = index(glossary, "key", 96).keySet();
        var domainKeys = SemanticStore.domainNames(domains).keySet();
        var submitted = new LinkedHashMap<String, Submission>();
        var pending = new ArrayList<Card>();
        var result = json.createObjectNode();
        var skipped = result.putArray("skippedLockedCards");
        var objectChecks = new MetricObjectChecks();
        var disputed = disputedNames(disputes);
        incoming.forEach((name, item) -> {
            var previous = existing.get(name);
            if (!console && previous != null && previous.locked()) {
                skipped.add(name);
                return;
            }
            var next = parseCard(name, item.deepCopy(), console, previous, domainKeys, submitted);
            require(terms.containsAll(next.termKeys()), "词条未在当前项目登记");
            if (!console && item.has("fieldSemantics"))
                objectChecks.inspect(next, metrics, disputed.contains(name));
            pending.add(next);
        });
        var checked = new LinkedHashMap<String, Card>();
        if (checkAll) checked.putAll(existing);
        for (var next : pending) checked.put(next.name(), next);
        for (var card : checked.values()) {
            checkReferences(card.data(), identifiers);
            checkMetrics(card.data(), metrics);
            for (var usage : card.data().path("usages")) checkReferences(usage, identifiers);
        }
        usageContracts.verify(project, pending, submitted);
        var changes = pending.stream().filter(next -> !next.sameContent(existing.get(next.name()))).toList();
        store.checkAssets(project.id(), changes);
        var items = project.displayItems();
        if (displays || preview) {
            var prospective = new LinkedHashMap<>(existing);
            pending.forEach(next -> prospective.put(next.name(), next));
            var inventory = new DisplayInventory(project, usageContracts, prospective, glossary, disputes);
            items = inventory.merge(input, console, result);
            if (preview) inventory.describe(items, result);
        }
        long now = System.currentTimeMillis();
        int revision = project.revision();
        boolean changed = !changes.isEmpty() || !domains.equals(project.domains()) || !glossary.equals(project.glossary())
                || objectsChanged || !disputes.equals(project.disputes()) || !items.equals(project.displayItems());
        if (changed && !preview) {
            for (var change : changes) store.saveCard(project, change, actor, now);
            revision = store.save(project, domains, glossary, objects, disputes, items, actor, now);
        }
        var changedNames = result.putArray("updatedQualifiedNames");
        changes.forEach(card -> changedNames.add(card.name()));
        objectChecks.appendTo(result);
        if (preview) result.put("preview", true);
        return result.put("revision", revision).put("updatedCards", changes.size()).put("changed", changed);
    }

    private static void checkReferences(JsonNode row, Map<String, Set<String>> identifiers) {
        for (var field : row.path("fieldSemantics"))
            if (field.has("object")) require(identifiers.containsKey(field.get("object").asText()), "返回字段的业务对象未登记");
        for (String key : List.of("accepts", "provides"))
            for (var binding : row.path(key))
                require(identifiers.getOrDefault(binding.path("object").asText(), Set.of())
                        .contains(binding.path("identifier").asText()), "业务对象或标识未登记");
    }

    private static Map<String, ObjectNode> metricIndex(ArrayNode glossary, ArrayNode objects) {
        var objectKeys = index(objects, "key", 96).keySet();
        var metrics = index(glossary, "key", 96);
        metrics.values().removeIf(term -> !"METRIC".equals(term.path("category").asText()));
        var checked = new HashSet<String>();
        for (var term : metrics.values()) {
            var applicable = strings(term, "objectKeys", 64, 96);
            require(objectKeys.containsAll(applicable), "指标关联的业务对象未登记");
            if (!term.has("targetTermKey")) continue;
            var target = metricFor(metrics, term.get("targetTermKey").asText(), null);
            for (String field : List.of("unit", "measureKind"))
                require(!term.has(field) || !target.has(field) || term.get(field).equals(target.get(field)),
                        "目标值与实际指标的单位或度量类型不一致");
            if (!applicable.isEmpty() && !target.path("objectKeys").isEmpty())
                require(!java.util.Collections.disjoint(applicable, strings(target, "objectKeys", 64, 96)),
                        "目标值与实际指标没有共同的适用对象");
            var path = new HashSet<String>();
            for (String key = term.get("key").asText(); key != null && !checked.contains(key);) {
                require(path.add(key), "目标值不能循环引用");
                key = metricFor(metrics, key, null).path("targetTermKey").textValue();
            }
            checked.addAll(path);
        }
        for (var object : objects) {
            for (var perspective : object.path("perspectives"))
                for (var key : perspective.path("metricKeys"))
                    metricFor(metrics, key.asText(), object.path("key").asText());
        }
        return metrics;
    }

    // New metrics and label-only updates do not require a project-wide scan.
    private static boolean metricReferencesChanged(ArrayNode previous, Map<String, ObjectNode> metrics) {
        for (var term : previous) {
            if (!"METRIC".equals(term.path("category").asText())) continue;
            var next = metrics.get(term.path("key").asText());
            if (next == null || !term.path("unit").equals(next.path("unit"))
                    || !term.path("objectKeys").equals(next.path("objectKeys"))) return true;
        }
        return false;
    }

    private static ObjectNode metricFor(Map<String, ObjectNode> metrics, String key, String object) {
        var metric = metrics.get(key);
        require(metric != null, "必须引用当前项目的 METRIC 词条");
        if (object != null && !metric.path("objectKeys").isEmpty())
            require(strings(metric, "objectKeys", 64, 96).contains(object), "指标不适用于该业务对象");
        return metric;
    }

    private static void checkMetrics(JsonNode row, Map<String, ObjectNode> metrics) {
        for (var field : row.path("fieldSemantics")) {
            if (!field.has("termKey")) continue;
            var metric = metricFor(metrics, field.path("termKey").asText(), field.path("object").textValue());
            require(!metric.hasNonNull("unit") || !field.hasNonNull("unit")
                    || metric.get("unit").equals(field.get("unit")), "指标单位与字段单位不一致");
        }
    }

    private ArrayNode merge(ArrayNode current, ObjectNode request, String field, String key, int max, boolean console) {
        if (!request.has(field)) return current;
        var rows = index(current, key, 96);
        index(list(request, field, max), key, 96).forEach((identity, value) -> {
            var old = rows.get(identity);
            if (old != null && ("RESOLVED".equals(old.path("status").asText())
                    || !console && old.path("humanLocked").asBoolean())) return;
            var next = old != null && !console && ("glossary".equals(field) || "objects".equals(field))
                    ? old.deepCopy().<ObjectNode>setAll(value) : value.deepCopy();
            if ("objects".equals(field) && old != null && !next.has("perspectives") && old.has("perspectives"))
                next.set("perspectives", old.get("perspectives"));
            switch (field) {
                case "domains" -> domain(next);
                case "glossary" -> {
                    // A previous definition's evidence cannot attest a new target relationship.
                    if (value.hasNonNull("targetTermKey") && (old == null || !value.get("targetTermKey").equals(old.get("targetTermKey"))))
                        require(value.has("evidence"), "目标值关联依据");
                    if (value.has("targetTermKey") && value.get("targetTermKey").isNull()) next.remove("targetTermKey");
                    glossary(next, console);
                }
                case "objects" -> businessObject(next, console);
                case "disputes" -> {
                    dispute(next);
                    if (old != null && old.has("qualifiedNames")) {
                        var names = new java.util.LinkedHashSet<>(strings(old, "qualifiedNames", 150, QUALIFIED_NAME_LIMIT));
                        names.addAll(strings(next, "qualifiedNames", 150, QUALIFIED_NAME_LIMIT));
                        require(names.size() <= 150, "qualifiedNames");
                        names.forEach(next.putArray("qualifiedNames")::add);
                    }
                }
                default -> throw new IllegalArgumentException(field);
            }
            rows.put(identity, next);
        });
        require(rows.size() <= max, field);
        return json.createArrayNode().addAll(rows.values());
    }

    private Card parseCard(String name, ObjectNode row, boolean console, Card old, Set<String> domainKeys,
                           Map<String, Submission> submitted) {
        boolean locked = lock(row, console);
        String kind = old != null && !row.has("assetKind") ? old.kind() : required(row, "assetKind", 24);
        require(Set.of("BUSINESS_METHOD", "HTTP_API").contains(kind) && (old == null || old.kind().equals(kind)), "assetKind");
        String domain = row.hasNonNull("domainKey") ? id(row, "domainKey", 96) :
                old != null && !row.has("domainKey") ? old.domainKey() : null;
        String title = row.hasNonNull("domainName") ? required(row, "domainName", 120) :
                old != null && !row.has("domainName") ? old.domainName() : null;
        if (domain != null && domainKeys.contains(domain)) title = null;
        require(!row.has("revision") || row.get("revision").isIntegralNumber() && row.get("revision").canConvertToInt()
                && row.get("revision").asInt() > 0, "revision");
        int revision = row.path("revision").asInt(0);
        row.remove(List.of("qualifiedName", "assetKind", "domainKey", "domainName", "humanLocked", "revision"));
        if (row.isEmpty() && old != null && console)
            return new Card(name, kind, domain, title, old.data(), locked, old.revision());
        var removed = strings(row, "removeUsageKeys", 64, 96);
        row.remove("removeUsageKeys");
        require(!row.isEmpty() || !removed.isEmpty(), "card");
        var updates = index(list(row, "usages", 64), "key", 96);
        boolean oldMetrics = old != null && hasMetrics(old.data());
        // Console summary edits echo fields but do not attest a new contract.
        if (console && oldMetrics && old.data().get("fieldSemantics").equals(row.get("fieldSemantics")))
            row.remove("fieldSemantics");
        boolean io = row.has("accepts") || row.has("provides")
                || row.has("fieldSemantics") && (hasMetrics(row) || oldMetrics);
        if (io || !updates.isEmpty()) submitted.put(name, new Submission(updates.keySet(), io));
        if (!io && row.has("ioContractHash"))
            require(old != null && row.get("ioContractHash").equals(old.data().get("ioContractHash")), "ioContractHash");
        if (old != null) {
            var retained = index(list(old.data(), "usages", 64), "key", 96);
            if (!removed.isEmpty()) {
                require(revision == old.revision(), "移除用法请先核对当前卡片 revision");
                require(new HashSet<>(removed).size() == removed.size(), "removeUsageKeys");
                for (String key : removed)
                    require(!updates.containsKey(key) && retained.remove(key) != null, "removeUsageKeys");
            }
            retained.putAll(updates);
            // AI reports often touch one use of a shared interface. Keep other fields and uses intact.
            boolean retainedIo = false;
            for (String key : List.of("accepts", "provides")) {
                if (!row.has(key) && old.data().has(key)) {
                    row.set(key, old.data().get(key));
                    retainedIo |= !old.data().path(key).isEmpty();
                }
            }
            if (!row.has("fieldSemantics") && oldMetrics) {
                row.set("fieldSemantics", old.data().get("fieldSemantics"));
                retainedIo = true;
            }
            if (console && oldMetrics && hasMetrics(row)) retainedIo = true;
            // A single hash covers both directions and metric fields. Never repin omitted bindings after drift.
            if (retainedIo) {
                require(!row.has("ioContractHash") || row.get("ioContractHash").equals(old.data().get("ioContractHash")),
                        "请一并核对输入输出关联");
                row.set("ioContractHash", old.data().get("ioContractHash"));
                if (!row.has("evidence") && old.data().has("evidence")) row.set("evidence", old.data().get("evidence"));
            }
            boolean suppliedHash = row.has("ioContractHash");
            if (!console) row = old.data().deepCopy().setAll(row);
            if (io && !suppliedHash) row.remove("ioContractHash");
            row.remove("usages");
            if (!retained.isEmpty() || row.isEmpty() && old.data().has("usages"))
                row.putArray("usages").addAll(retained.values());
        } else {
            require(removed.isEmpty(), "removeUsageKeys");
            if (updates.isEmpty()) row.remove("usages");
        }
        card(row);
        return new Card(name, kind, domain, title, row, locked, old == null ? 0 : old.revision());
    }

    @Transactional
    public ObjectNode resolve(String code, String disputeId, ObjectNode input, Long actor) {
        require(actor != null && actor > 0, "resolvedBy");
        fields(input, "selectedOption", "resolutionNote", "qualifiedNames", "glossaryEntry", "expectedRevision");
        String selection = required(input, "selectedOption", 96);
        String note = input.hasNonNull("resolutionNote") ? required(input, "resolutionNote", 1200) : null;
        var project = store.load(code, true);
        var disputes = project.disputes().deepCopy();
        var row = index(disputes, "id", 96).get(disputeId);
        require(row != null, "disputeId");
        var option = index(row.path("options"), "key", 96).get(selection);
        require(option != null, "selectedOption");
        var names = strings(input, "qualifiedNames", 150, QUALIFIED_NAME_LIMIT);
        String glossaryKey = input.has("glossaryEntry") ? id(input.get("glossaryEntry"), "key", 96) : null;
        if ("RESOLVED".equals(row.path("status").asText())) {
            require(selection.equals(row.path("selectedOption").asText())
                    && java.util.Objects.equals(note, row.path("resolutionNote").textValue())
                    && java.util.Objects.equals(glossaryKey, row.path("glossaryKey").textValue())
                    && names.equals(strings(row, "qualifiedNames", 150, QUALIFIED_NAME_LIMIT)), "已裁决，不能覆盖");
            return row;
        }
        if (input.has("expectedRevision")) require(input.path("expectedRevision").isIntegralNumber()
                && input.path("expectedRevision").canConvertToInt()
                && input.path("expectedRevision").intValue() == project.revision(), "语义已变化，请刷新预览");
        long now = System.currentTimeMillis();
        row.put("status", "RESOLVED").put("selectedOption", selection).put("resolutionNote", note)
                .put("resolvedBy", actor).put("resolvedAtMs", now);
        var glossary = project.glossary();
        if (input.has("glossaryEntry")) {
            var current = index(glossary, "key", 96).get(glossaryKey);
            require(current == null || !current.path("humanLocked").asBoolean(), "词条已锁定");
            row.put("glossaryKey", glossaryKey);
            var entry = ((ObjectNode) input.get("glossaryEntry")).deepCopy().put("humanLocked", true);
            var patch = json.createObjectNode();
            patch.putArray("glossary").add(entry);
            glossary = merge(glossary, patch, "glossary", "key", 5000, true);
            var metrics = metricIndex(glossary, project.objects());
            if (metricReferencesChanged(project.glossary(), metrics))
                for (var card : store.cards(project.id(), null).values()) checkMetrics(card.data(), metrics);
        }
        var cards = store.cards(project.id(), names);
        require(cards.size() == names.size() && cards.keySet().containsAll(names), "qualifiedNames");
        require(cards.values().stream().noneMatch(Card::locked), "能力语义已锁定");
        store.checkAssets(project.id(), List.copyOf(cards.values()));
        // OPEN scopes suspend binding only. Only the human's explicit selection may update and lock cards.
        if (names.isEmpty()) row.remove("qualifiedNames");
        else row.set("qualifiedNames", input.get("qualifiedNames").deepCopy());
        String conclusion = note != null ? note : option.path("effect").asText(option.path("label").asText());
        for (var old : cards.values()) {
            var data = old.data().deepCopy();
            if (!strings(data, "caveats", 40, 1200).contains(conclusion)) data.withArray("caveats").add(conclusion);
            card(data);
            var locked = new Card(old.name(), old.kind(), old.domainKey(), old.domainName(), data, true, old.revision());
            if (!locked.sameContent(old)) store.saveCard(project, locked, actor, now);
        }
        store.save(project, project.domains(), glossary, project.objects(), disputes, project.displayItems(), actor, now);
        return row;
    }
}
