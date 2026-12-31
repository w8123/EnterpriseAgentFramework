package com.enterprise.ai.control.businessresources;

import com.enterprise.ai.common.capability.ProjectModuleCatalog;
import com.enterprise.ai.common.capability.ProjectModuleCatalog.Entry;
import com.enterprise.ai.control.aicoding.onboarding.OnboardingModuleEvidence;
import com.enterprise.ai.control.businessresources.BusinessResourceDirectory.Item;
import com.enterprise.ai.control.businessresources.BusinessResourceDirectory.Project;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;

/** Read-only projection. A proposal is neither a module membership nor an employee permission. */
@Service
@RequiredArgsConstructor
public class ModuleSuggestions {
    private final OnboardingModuleEvidence onboarding;
    private final ObjectMapper json;

    public record Subject(String subjectType, long subjectId) {
        static Subject of(Item item) { return new Subject(item.subjectType(), item.subjectId()); }
    }
    public record Suggestion(String subjectType, long subjectId, String evidence, boolean review) {}
    public record Group(String key, String name, String moduleKey, List<Suggestion> items) {}
    public record Preview(String token, List<Group> groups, int unresolved, List<Subject> unresolvedItems) {}
    private record Identifier(String type, String name) {}
    private record Signal(String key, String name, String source, String boundKey, boolean review) {}

    Preview preview(Project project, ProjectModuleCatalog catalog, List<Item> rows) {
        if (!project.canManage()) return null;
        var evidence = new HashMap<Identifier, List<OnboardingModuleEvidence.Hint>>();
        for (var hint : onboarding.read(project.id(), project.code())) {
            evidence.computeIfAbsent(new Identifier(hint.subjectType(), hint.qualifiedName()), k -> new ArrayList<>()).add(hint);
        }
        var cards = new HashMap<Subject, ProjectModuleCatalog.Hint>();
        for (var hint : catalog.moduleHints()) {
            cards.put(new Subject(hint.subjectType(), hint.subjectId()), hint);
        }
        var buckets = new LinkedHashMap<String, Bucket>();
        var unresolved = new ArrayList<Subject>();
        var identifiers = new HashMap<Identifier, Integer>();
        for (var row : rows) identifiers.merge(new Identifier(row.subjectType(), row.qualifiedName()), 1, Integer::sum);
        for (var row : rows) {
            if (!eligible(row)) continue;
            var id = Subject.of(row);
            var ref = new Identifier(row.subjectType(), row.qualifiedName());
            boolean free = row.primaryModuleKey() == null && row.revision() == 0 && !row.manual()
                    && row.referenceModuleKeys().isEmpty();
            if (!free && row.primaryModuleKey() == null) continue; // Includes an explicit manual clear.
            var signals = new ArrayList<Signal>();
            if (identifiers.get(ref) == 1) {
                for (var hint : evidence.getOrDefault(ref, List.of())) {
                    add(signals, hint.moduleKey(), hint.moduleName(), "业务资源接入批次已选模块", hint.formalModuleKey(), false);
                }
            }
            if ("PAGE".equals(row.subjectType())) {
                add(signals, row.legacyModuleKey(), row.legacyModuleName(), "页面代码声明分组", null, false);
            }
            var card = cards.get(id);
            if (card != null) add(signals, card.domainKey(), card.domainName(), "能力语义领域", null,
                    card.domainKey() == null || card.domainKey().isBlank());
            if (signals.isEmpty()) fallback(row, signals);
            if (signals.isEmpty()) {
                if (free) unresolved.add(id);
                continue;
            }
            Signal first = signals.get(0);
            boolean conflict = signals.stream().anyMatch(s -> !s.key().equals(first.key())
                    || !s.name().equalsIgnoreCase(first.name()) || s.boundKey() != null
                    && first.boundKey() != null && !s.boundKey().equals(first.boundKey()));
            var bucket = buckets.computeIfAbsent(first.key(), k -> new Bucket(first));
            if (bucket.source.review() && !first.review()) bucket.source = first;
            boolean uncheckedSource = "BUSINESS_METHOD".equals(row.subjectType()) && !"READY".equals(row.sourceAvailability());
            if (!conflict && !first.review() && !uncheckedSource) {
                if (row.primaryModuleKey() != null) bucket.bindings.add(row.primaryModuleKey());
                if (first.boundKey() != null) bucket.bindings.add(first.boundKey());
            }
            if (free) {
                var reason = new StringJoiner("、");
                for (var s : signals) reason.add(s.source() + "「" + s.name() + "」");
                if (uncheckedSource) reason.add("当前方法来源契约尚未核验一致");
                bucket.items.add(new Suggestion(id.subjectType(), id.subjectId(), reason.toString(),
                        uncheckedSource || conflict || first.review() || !first.name().equalsIgnoreCase(bucket.source.name())));
            }
        }
        List<Group> groups = buckets.values().stream().filter(b -> !b.items.isEmpty())
                .map(b -> b.finish(catalog.modules())).toList();
        String token = digest(List.of(project.id(), project.code(), catalog.modules(), rows, groups, unresolved));
        return new Preview(token, groups, unresolved.size(), List.copyOf(unresolved));
    }

    private static boolean eligible(Item row) {
        return switch (row.subjectType()) {
            case "PAGE" -> "ACTIVE".equals(row.status());
            case "BUSINESS_METHOD" -> "ACCEPTED".equals(row.status()) && Boolean.TRUE.equals(row.methodEnabled());
            case "HTTP_API" -> "ACCEPTED".equals(row.status());
            default -> false;
        };
    }

    private static final class Bucket {
        Signal source;
        final Set<String> bindings = new HashSet<>();
        final List<Suggestion> items = new ArrayList<>();
        Bucket(Signal source) { this.source = source; }

        Group finish(List<Entry> modules) {
            // A confirmed source can keep feeding a renamed module. Never pick between competing owners.
            var matches = modules.stream().filter(m -> !"ARCHIVED".equals(m.status()))
                    .filter(m -> bindings.contains(m.moduleKey()) || m.name().equalsIgnoreCase(source.name())).toList();
            Entry target = matches.size() == 1 && "ACTIVE".equals(matches.get(0).status()) ? matches.get(0) : null;
            boolean conflict = bindings.size() > 1 || !matches.isEmpty() && target == null
                    || !bindings.isEmpty() && (target == null || !bindings.contains(target.moduleKey()));
            if (conflict) {
                var review = items.stream().map(s -> new Suggestion(s.subjectType(), s.subjectId(),
                        s.evidence() + "，已有归属不唯一或已失效", true)).toList();
                return new Group(source.key(), source.name(), null, review);
            }
            return new Group(source.key(), target == null ? source.name() : target.name(),
                    target == null ? null : target.moduleKey(), List.copyOf(items));
        }
    }

    private static final Pattern TECHNICAL = Pattern.compile(
            "(?i).*(controller|mapper|repository|serviceimpl|\\.java|\\.vue)$|(?:[\\w$]+\\.)+[\\w$]+"
                    + "|(?:api|v\\d+|admin|index|app|src|views|pages|default|unknown|未分类|未归类|其他)");
    private static final Pattern SEGMENT = Pattern.compile("[\\p{L}][\\p{L}0-9_-]{1,63}");

    private static void add(List<Signal> out, String key, String name, String label, String binding, boolean review) {
        String value = name == null || name.isBlank() ? key : name;
        if (value == null || value.isBlank() || value.length() > 256 || value.codePoints().anyMatch(Character::isISOControl)
                || TECHNICAL.matcher(value.strip()).matches()) return;
        String domain = key == null || key.isBlank() ? value : key;
        out.add(new Signal(domain.strip().toLowerCase(Locale.ROOT), value.strip(), label, binding,
                review || name == null || name.isBlank()));
    }

    private static void fallback(Item row, List<Signal> out) {
        switch (row.subjectType()) {
            case "PAGE" -> {
                path(out, row.routePattern(), "页面路由");
                if (out.isEmpty()) path(out, row.componentPath(), "组件路径");
            }
            case "HTTP_API" -> {
                if (row.title() != null) path(out, row.title().substring(row.title().indexOf(' ') + 1), "接口路径");
            }
            case "BUSINESS_METHOD" -> {
                String ref = row.qualifiedName();
                int start = ref.lastIndexOf(':') + 1, end = ref.indexOf('.', start);
                if (end > start) {
                    String prefix = ref.substring(start, end);
                    if (SEGMENT.matcher(prefix).matches()) add(out, prefix, prefix, "方法标识前缀", null, true);
                }
            }
        }
    }

    private static void path(List<Signal> out, String path, String label) {
        if (path == null) return;
        for (String part : path.split("/")) {
            if (!SEGMENT.matcher(part).matches()) continue;
            add(out, part, part, label, null, true);
            if (!out.isEmpty()) return;
        }
    }

    private String digest(Object value) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            json.writeValue(new DigestOutputStream(OutputStream.nullOutputStream(), digest), value);
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("归类预览生成失败", e);
        }
    }
}
