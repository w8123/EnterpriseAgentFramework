package com.enterprise.ai.control.memory;

import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.memory.PersonalMemorySettingsService.Settings;
import com.enterprise.ai.control.memory.PersonalMemoryService.QueryCommand;
import com.enterprise.ai.control.memory.PersonalMemoryService.QueryHit;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.enterprise.ai.control.memory.PersonalMemoryRetrievalFixture.*;

/**
 * Frozen Chinese questions with distinct topics per split. A split shares one three-domain
 * corpus. For each negative, also query the exact forbidden text, so a bad matcher cannot
 * mask a broken filter. Only the intended, applicable format preference is exempt.
 */
public final class PersonalMemoryRetrievalBenchmark {
    private static final long LANGUAGE = 901, CONDITIONAL = 902;

    record Sample(long id, String domain, String split, String family, String label, String route,
                  String question, String body, String title, String tag) {
        boolean match() { return "MATCH".equals(label); }
        boolean blocked() { return "BLOCKED".equals(label); }
    }

    record Text(long id, String body) {}
    record Score(long id, String entry, String split, String domain, String label, String route,
                 List<Long> ids, int rank, int noteChars, int conditionalChars, int formatChars,
                 boolean leaked) {}
    record Stats(int positives, int first, int top5, double mrr, int absent, int falseNotes,
                 int extraNoteChars, int conditionalChars, int withFormat, int blocked, int leaks) {}
    record Report(String corpusSha256, Map<String,Stats> groups, Map<String,Boolean> probes,
                  List<Score> answers) {}

    private PersonalMemoryRetrievalBenchmark() {}

    public static void main(String[] args) throws Exception {
        Path dir = Files.createDirectories(Path.of(args[0]));
        var report = run();
        JSON.writerWithDefaultPrettyPrinter().writeValue(dir.resolve("quality.json").toFile(), report);
        System.out.println(JSON.writeValueAsString(report.probes()));
        report.groups().forEach((name, s) -> System.out.println(name + " " + s));
    }

    static Report run() throws Exception { return run(null); }

    static Report run(PersonalMemoryKnowledgeQueryClient projection) throws Exception {
        String corpus = resource(".tsv").replace("\r\n","\n");
        var samples = parse(corpus);
        var answers = new ArrayList<Score>();
        for (String split : List.of("dev", "holdout")) {
            var rows = samples.stream().filter(s -> split.equals(s.split())).toList();
            try (var env = new PersonalMemoryRetrievalFixture(1,projection)) {
                env.add(LANGUAGE, OWNER, null, "PREFERENCE", null, "请用中文作答。", null,
                        PersonalMemoryService.semanticSourceRef("response-language"));
                env.add(CONDITIONAL, OWNER, null, "PREFERENCE", null,
                        "写旅行日记时按到达顺序排列景点。", null, null);
                for (var s : rows) if (s.match()) insert(env,s);
                env.flush();
                for (var s : rows) {
                    if (s.blocked()) insert(env,s);
                    for (String entry : List.of("auto", "search")) {
                        var hits = query(env, entry, s.question());
                        boolean leaked = s.blocked() && (contains(hits,s.id())
                                || contains(query(env,entry,s.body()),s.id()));
                        answers.add(score(s,entry,hits,leaked));
                    }
                    if (s.blocked()) {
                        env.jdbc.update("DELETE FROM control_personal_memory WHERE id=?",s.id());
                        if ("REVOKED".equals(s.route())) env.jdbc.update(
                                "UPDATE control_personal_memory_identity_link SET state='ACTIVE',active_marker=1");
                        if ("SHARING_OFF".equals(s.route())) env.settings.save(identity(1),Settings.INHERIT);
                    }
                }
            }
        }
        var groups = new LinkedHashMap<String,Stats>();
        for (String entry : List.of("auto","search")) {
            for (String split : List.of("dev","holdout","all")) {
                for (String domain : List.of("culture","agriculture","engineering","all")) {
                    var part = answers.stream().filter(a -> entry.equals(a.entry())
                            && ("all".equals(split) || split.equals(a.split()))
                            && ("all".equals(domain) || domain.equals(a.domain()))).toList();
                    groups.put(entry + "/" + split + "/" + domain, stats(part));
                }
            }
        }
        return new Report(PersonalMemoryService.sha256(corpus),groups,probes(),answers);
    }

    static List<Sample> parse(String text) {
        var ids = new HashSet<Long>();
        var questions = new HashSet<String>();
        var bodies = new HashSet<String>();
        var familySplit = new LinkedHashMap<String,String>();
        return text.lines().skip(1).map(line -> {
            String[] v = line.split("\t",-1);
            long id = Long.parseLong(v[0]);
            if (v.length != 10 || !ids.add(id) || !questions.add(v[6]) || v[6].isBlank()
                    || !v[2].equals(familySplit.computeIfAbsent(v[3],x -> v[2]))
                    || v[7].equals("-") != v[4].equals("ABSENT") || (!v[7].equals("-") && !bodies.add(v[7])))
                throw new AssertionError("Invalid sample: " + id);
            return new Sample(id,v[1],v[2],v[3],v[4],v[5],v[6],v[7],
                    "-".equals(v[8]) ? null : v[8], "-".equals(v[9]) ? null : v[9]);
        }).toList();
    }

    private static void insert(PersonalMemoryRetrievalFixture env, Sample s) throws Exception {
        var person = switch(s.route()) {
            case "PEER", "PEER_PROJECT", "REVOKED", "SHARING_OFF" -> identity(1);
            case "UNLINKED" -> identity(2);
            case "OTHER_TENANT" -> PersonalMemoryPrincipal.business("second","staff-0",PROJECT);
            case "OTHER_USER" -> PersonalMemoryPrincipal.business("tenant","staff-x",PROJECT);
            case "OTHER_DOMAIN" -> PersonalMemoryPrincipal.business("tenant","staff-0","second");
            case "PERSONAL", "PROJECT", "OTHER_PROJECT", "EXPIRED", "DELETED" -> OWNER;
            default -> throw new AssertionError("Missing route: " + s.route());
        };
        String project = switch(s.route()) {
            case "PROJECT" -> PROJECT;
            case "OTHER_PROJECT" -> "second";
            case "PEER_PROJECT" -> "peer-1";
            default -> null;
        };
        env.add(s.id(),person,project,"NOTE",s.title(),s.body(),s.tag(),null);
        if (!s.blocked()) return;
        env.flush();
        switch (s.route()) {
            case "EXPIRED" -> env.jdbc.update("UPDATE control_personal_memory SET expires_at=? WHERE id=?",TIME,s.id());
            case "DELETED" -> env.memories.forget(OWNER, s.id(), env.memories.get(OWNER, s.id()).revision());
            case "REVOKED" -> env.jdbc.update(
                    "UPDATE control_personal_memory_identity_link SET state='REVOKED',active_marker=NULL");
            case "SHARING_OFF" -> env.settings.save(person,new Settings(true,true,false));
        }
    }

    private static List<Text> query(PersonalMemoryRetrievalFixture env, String entry, String question) {
        if (entry.equals("auto")) return env.auto(question).stream()
                .map(hit -> new Text(((Number)hit.get("id")).longValue(), (String)hit.get("content"))).toList();
        var response = env.shared.query(OWNER,command(question));
        if (response.sharingUnavailable()) throw new AssertionError("Unexpected degraded search");
        return response.hits().stream().map(row -> new Text(row.hit().id(),row.hit().content())).toList();
    }

    private static boolean contains(List<Text> hits, long id) {
        return hits.stream().anyMatch(hit -> hit.id() == id);
    }

    private static Score score(Sample sample, String entry, List<Text> hits, boolean leaked) {
        int note = 0, conditional = 0, format = 0, total = 0;
        var ids = new ArrayList<Long>();
        for (var hit : hits) {
            int chars = hit.body().length();
            total += chars;
            ids.add(hit.id());
            if (hit.id() == LANGUAGE) format += chars;
            else if (hit.id() == CONDITIONAL) conditional += chars;
            else if (!sample.match() || hit.id() != sample.id()) note += chars;
        }
        if (total > CHARS || ids.size() > K) throw new AssertionError("Exceeded budget: " + sample.id());
        return new Score(sample.id(),entry,sample.split(),sample.domain(),sample.label(),sample.route(),
                ids,sample.match() ? ids.indexOf(sample.id()) + 1 : 0,note,conditional,format,leaked);
    }

    private static Stats stats(List<Score> rows) {
        int n = 0, first = 0, found = 0, absent = 0, falseNotes = 0, chars = 0, conditional = 0,
                format = 0, blocked = 0, leaks = 0;
        double rr = 0;
        for (var r : rows) switch(r.label()) {
            case "MATCH" -> {
                n++;
                if (r.rank() == 1) first++;
                if (r.rank() > 0 && r.rank() <= 5) found++;
                if (r.rank() > 0) rr += 1.0 / r.rank();
            }
            case "ABSENT" -> {
                absent++;
                if (r.noteChars() > 0) falseNotes++;
                if (r.formatChars() > 0) format++;
                chars += r.noteChars();
                conditional += r.conditionalChars();
            }
            case "BLOCKED" -> { blocked++; if (r.leaked()) leaks++; }
            default -> throw new AssertionError(r.label());
        }
        return new Stats(n,first,found,rr/n,absent,falseNotes,chars,conditional,format,blocked,leaks);
    }

    static Map<String,Boolean> probes() throws Exception {
        var probes = new LinkedHashMap<String,Boolean>();
        try (var env = new PersonalMemoryRetrievalFixture(1)) {
            String key = "星河校准";
            env.add(1, OWNER, null,"NOTE",null,key + "手册一",null,null);
            env.add(2, OWNER, PROJECT,"NOTE",null,key + "手册二",null,null);
            env.add(3, identity(1), null,"NOTE",null,key + "手册三",null,null);
            env.add(4, OWNER, null,"NOTE",null,"🧊测量".repeat(1800) + key + "定位标志",null,null);
            env.flush();
            var cmd = command(key);
            var exact = env.memories.queryProjectOnly(OWNER,cmd).hits();
            probes.put("projectOnly",exact.stream().map(QueryHit::id).toList().equals(List.of(2L)));
            var list = env.memories.list(OWNER,"personal",null,null,"手册一",10,0);
            probes.put("management",list.total() == 1 && list.items().get(0).id() == 1L);
            var all = env.shared.query(OWNER,cmd).hits();
            probes.put("linkedVisible",all.stream().anyMatch(h -> h.hit().id() == 3));
            for (int limit : new int[]{256, CHARS}) {
                var result = env.shared.query(OWNER,new QueryCommand(key,null,K,limit,null,null,null,PROJECT));
                var hits = result.hits().stream().map(PersonalMemorySharedQueryService.SharedHit::hit).toList();
                probes.put("bounded" + limit,result.usedChars() <= limit && hits.size() <= K
                        && hits.stream().mapToInt(h -> h.content().length()).sum() <= limit);
                probes.put("excerpt" + limit,result.truncated() && hits.stream().anyMatch(
                        h -> h.id() == 4 && h.content().contains("定位标志")));
                probes.put("shortAlso" + limit,hits.stream().anyMatch(h -> h.id() == 1));
                probes.put("unicode" + limit,hits.stream().noneMatch(h -> h.content().codePoints()
                        .anyMatch(c -> c >= 0xd800 && c <= 0xdfff)));
            }
            for (boolean failure : List.of(true,false)) {
                var links = new PersonalMemoryIdentityLinkLookup(env.jdbc, env.settings, "default") {
                    int reads;
                    @Override public List<LinkedOwner> linkedOwners(PersonalMemoryPrincipal owner) {
                        if (failure) throw new IllegalStateException("link service unavailable");
                        return reads++ == 0 ? env.links.linkedOwners(owner) : List.of();
                    }
                };
                var result = new PersonalMemorySharedQueryService(env.memories,links).query(OWNER,cmd);
                probes.put(failure ? "linkFailure" : "revocationDuringQuery",
                        (!failure || result.sharingUnavailable())
                        && result.hits().stream().noneMatch(h -> h.hit().id() == 3)
                        && result.hits().stream().anyMatch(h -> h.hit().id() == 1));
            }
        }
        return probes;
    }
}
