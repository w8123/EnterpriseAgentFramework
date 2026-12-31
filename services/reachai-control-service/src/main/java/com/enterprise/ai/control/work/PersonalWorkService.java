package com.enterprise.ai.control.work;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Federate authorized live views. No user-supplied project, task or conversation reference grants access.
 * The journal has no executable state. Re-evaluate source visibility even for previously seen items.
 */
@Service
public class PersonalWorkService {
    private static final Logger LOG = LoggerFactory.getLogger(PersonalWorkService.class);
    static final List<String> TABS = List.of("todo", "follow", "report", "done");
    private final List<PersonalWorkSource> sources;
    private final PersonalWorkJournal journal;

    public PersonalWorkService(List<PersonalWorkSource> sources, PersonalWorkJournal journal) {
        this.sources = List.copyOf(sources);
        this.journal = journal;
    }

    public record Item(String id, @JsonUnwrapped PersonalWorkItem work, boolean read) {}
    public record Summary(Map<String,Integer> counts, Map<String,Integer> byKind, List<String> unavailable,
                          Map<String,List<Item>> preview) {}
    public record Page(List<Item> items, String nextCursor, List<String> unavailable,
                       List<String> projectCodes, String unreadVersion, int total) {}
    public record Detail(Item item, List<PersonalWorkJournal.Event> events) {}
    public record Query(String tab, String kind, String projectCode, String q, String sessionId,
                        String ref, String step, String cursor, Integer limit,
                        String searchMode, Long updatedFrom, Long updatedUntil, Long delegatedFrom, Long delegatedUntil) {}
    public record Receipt(String id, String revision) {}
    public record ReadRequest(List<Receipt> items, String unreadVersion) {}
    record Snapshot(List<Item> items, List<String> unavailable) {}
    private record Candidate(PersonalWorkItem item, PersonalWorkJournal.Version version) {}

    private static String key(Object... components) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (var component : components) {
                String value = Objects.toString(component, "");
                digest.update((value.length() + ":" + value).getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    Snapshot current(PlatformAuthenticatedSession actor) {
        long owner = actor.user().getId();
        var missing = new ArrayList<String>();
        var live = new LinkedHashMap<String, Candidate>();
        for (var source : sources) {
            try {
                var collected = new ArrayList<Candidate>();
                for (var w : source.load(actor)) {
                    if (w.ref() == null || w.kind() == null || w.status() == null || w.revision() == null ||
                            !(Set.of("todo","follow","done").contains(w.state()))) {
                        throw new IllegalArgumentException("invalid work summary");
                    }
                    String id = key(owner, w.kind(), w.ref(), w.step());
                    String version = key(id, w.revision(), w.state(), w.status());
                    collected.add(new Candidate(w, new PersonalWorkJournal.Version(id, version, w.status(), w.updatedAt())));
                }
                for (var c : collected) {
                    live.merge(c.version.key(), c, (a,b) -> b.item.updatedAt() > a.item.updatedAt() ? b : a);
                }
            } catch (RuntimeException error) {
                LOG.warn("Personal work source {} temporarily unavailable ({})",source.name(), error.getClass().getSimpleName());
                missing.add(source.name());
            }
        }
        var receipts = journal.receipts(owner, live.values().stream().filter(c -> c.item.report())
                .map(Candidate::version).toList());
        var items = live.values().stream().map(c -> new Item(c.version.key(),c.item,
                        !c.item.report() || receipts.getOrDefault(c.version.revision(), false)))
                .sorted(Comparator.<Item>comparingLong(i -> i.work.updatedAt()).reversed().thenComparing(Item::id)).toList();
        return new Snapshot(items, List.copyOf(missing));
    }

    private static boolean inTab(Item item, String tab) {
        return blank(tab) || ("report".equals(tab) ? item.work.report() : item.work.state().equals(tab));
    }

    static Summary summary(Snapshot view) {
        var counts = new LinkedHashMap<String,Integer>();
        var preview = new LinkedHashMap<String,List<Item>>();
        var byKind = new HashMap<String,Integer>();
        counts.put("unread",0);
        for (String tab : TABS) {
            var items = view.items.stream().filter(i -> inTab(i,tab)).toList();
            counts.put(tab,items.size());
            var ordered = items.stream();
            if ("report".equals(tab)) ordered = ordered.sorted(Comparator.comparing(Item::read));
            preview.put(tab,ordered.limit(5).toList());
        }
        for (var i : view.items) {
            if ("todo".equals(i.work.state())) byKind.merge(i.work.kind(),1,Integer::sum);
            if (!i.read) counts.merge("unread",1,Integer::sum);
        }
        return new Summary(counts,byKind,view.unavailable,preview);
    }

    private static boolean blank(String text) { return text == null || text.isBlank(); }
    private static boolean matches(String filter, String value) { return blank(filter) || filter.equals(value); }
    private static boolean contains(String keyword, String... fields) {
        for (var field : fields) if (field != null && field.toLowerCase(Locale.ROOT).contains(keyword)) return true;
        return false;
    }

    private Predicate<Item> after(String cursor) {
        if (blank(cursor)) return item -> true;
        if (!cursor.matches("[0-9]{1,18}:[0-9a-f]{64}")) throw invalid();
        String[] pair = cursor.split(":");
        long ms = Long.parseLong(pair[0]);
        return i -> i.work.updatedAt() < ms || i.work.updatedAt() == ms && i.id.compareTo(pair[1]) > 0;
    }

    static List<String> projects(Snapshot view) {
        return view.items.stream().map(i -> i.work.projectCode()).filter(p -> !blank(p)).distinct().sorted().toList();
    }

    public Page list(PlatformAuthenticatedSession actor, Query query) {
        if (!blank(query.tab) && !TABS.contains(query.tab)) throw invalid();
        String keyword = Objects.toString(query.q,"").strip().toLowerCase(Locale.ROOT);
        if (keyword.length() > 160) throw invalid();
        int size = Math.min(100,Math.max(1,query.limit == null ? 30 : query.limit));
        var filters = PersonalWorkSearch.compile(query.searchMode(), query.updatedFrom(), query.updatedUntil(),
                query.delegatedFrom(), query.delegatedUntil());
        Predicate<Item> cursor = after(query.cursor);
        var view = current(actor);
        var matches = view.items.stream().filter(i -> {
            var w = i.work;
            return filters.matches(i) && inTab(i,query.tab) && matches(query.kind,w.kind()) && matches(query.projectCode,w.projectCode())
                    && matches(query.ref,w.ref()) && matches(query.step,w.step()) && matches(query.sessionId,w.sessionId())
                    && (keyword.isEmpty() || contains(keyword,w.title(),w.description(),w.projectCode(),w.status(),w.ref()));
        }).toList();
        var rows = matches.stream().filter(cursor).limit(size+1L).toList();
        var projects = projects(view);
        String unread = "report".equals(query.tab) && blank(query.q) && blank(query.kind) && blank(query.projectCode)
                && blank(query.searchMode) && query.updatedFrom == null && query.updatedUntil == null
                && query.delegatedFrom == null && query.delegatedUntil == null
                && blank(query.ref) && blank(query.step) && blank(query.sessionId) && view.unavailable.isEmpty()
                ? snapshotVersion(unreadVersions(view)) : null;
        if (rows.size() <= size) return new Page(rows,null,view.unavailable,projects,unread,matches.size());
        var last = rows.get(size-1);
        return new Page(rows.subList(0,size),last.work.updatedAt()+":"+last.id,view.unavailable,projects,unread,matches.size());
    }

    public Detail detail(PlatformAuthenticatedSession actor, String id) {
        var view = current(actor);
        var row = view.items.stream().filter(i -> i.id.equals(id)).findFirst().orElseThrow(() ->
                new ResponseStatusException(view.unavailable.isEmpty()?HttpStatus.NOT_FOUND:HttpStatus.SERVICE_UNAVAILABLE,
                        "工作已更新或暂时无法核对"));
        return new Detail(row,journal.history(actor.user().getId(),version(row)));
    }

    private static PersonalWorkJournal.Version version(Item i) {
        return new PersonalWorkJournal.Version(i.id, revisionOf(i), i.work.status(), i.work.updatedAt());
    }

    static String revisionOf(Item i) {
        return key(i.id, i.work.revision(), i.work.state(), i.work.status());
    }

    private static Set<String> unreadVersions(Snapshot snapshot) {
        return snapshot.items.stream().filter(i -> !i.read && i.work.report()).map(PersonalWorkService::revisionOf)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static String snapshotVersion(Set<String> versions) {
        return versions.isEmpty() ? null : key(versions.toArray());
    }

    public void read(PlatformAuthenticatedSession actor, ReadRequest command) {
        if (command == null) throw invalid();
        // A later report, a permission change or a partial outage invalidates the bulk operation.
        if (!blank(command.unreadVersion)) {
            if (command.items != null && !command.items.isEmpty()) throw invalid();
            var view = current(actor);
            var unread = unreadVersions(view);
            if (!view.unavailable.isEmpty() || !command.unreadVersion.equals(snapshotVersion(unread))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,"汇报已更新，请刷新");
            }
            journal.markRead(actor.user().getId(), view.items.stream().filter(i -> !i.read && i.work.report())
                    .map(PersonalWorkService::version).toList());
            return;
        }
        if (command.items == null || command.items.size() > 300 || command.items.stream()
                .anyMatch(r -> r == null || blank(r.id) || blank(r.revision))) throw invalid();
        Set<Receipt> requested = Set.copyOf(command.items);
        var versions = current(actor).items.stream()
                .filter(i -> i.work.report() && requested.contains(new Receipt(i.id,i.work.revision())))
                .map(PersonalWorkService::version).toList();
        if (versions.size() != requested.size()) throw new ResponseStatusException(HttpStatus.CONFLICT,"汇报已更新，请刷新");
        journal.markRead(actor.user().getId(),versions);
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,"无效的工作查询参数");
    }
}
