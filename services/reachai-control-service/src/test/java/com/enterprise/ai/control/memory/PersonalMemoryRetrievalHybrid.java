package com.enterprise.ai.control.memory;

import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.memory.PersonalMemoryService.QueryCommand;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import static com.enterprise.ai.control.memory.PersonalMemoryRetrievalFixture.JSON;
import static com.enterprise.ai.control.memory.PersonalMemoryRetrievalFixture.resource;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Optional, offline replay of Knowledge's default HYBRID formula for the synthetic v1 corpus.
 * Real Control filtering, peer merge, ranking and budgets. No network, index, receipts or latency claim.
 * Input JSON: model (string), questions and documents (maps from sample ID to numeric vectors).
 * Embed every question, and title + newline + body (body alone for a missing title) of every MATCH.
 * IDs 901/902 for the two preferences are optional. Never include a BLOCKED document.
 */
final class PersonalMemoryRetrievalHybrid extends PersonalMemoryKnowledgeQueryClient {
    private static final Pattern SPLIT = Pattern.compile("[\\s,，。！？、;；:：]+");
    private static final double MIN_SCORE = 0.5, WEIGHT = 0.75;
    private record Vectors(String model, Map<Long,float[]> questions, Map<Long,float[]> documents) {}
    private record Ranked(PersonalMemoryEntity row, double score) {}
    private final Map<String,float[]> questions = new HashMap<>();
    private final Vectors vectors;
    private int dimension;

    private PersonalMemoryRetrievalHybrid(Path file) throws Exception {
        super(null,"local",100,350,null,JSON,"http://127.0.0.1","ACTIVE");
        vectors = JSON.readerFor(Vectors.class)
                .without(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .readValue(file.toFile());
        assertNotNull(vectors.model());
        var allowed = new java.util.HashSet<>(List.of(901L,902L));
        for (var s : PersonalMemoryRetrievalBenchmark.parse(resource(".tsv"))) {
            float[] q = vectors.questions().get(s.id());
            validate(s.id(),q);
            questions.put(s.question(),q);
            if (s.match()) {
                validate(s.id(),vectors.documents().get(s.id()));
                allowed.add(s.id());
            }
        }
        assertEquals(questions.size(),vectors.questions().size());
        vectors.documents().forEach((id,vector) -> {
            assertTrue(allowed.contains(id),"forbidden or unknown document " + id);
            validate(id,vector);
        });
    }

    private void validate(long id, float[] vector) {
        assertNotNull(vector,"missing vector for " + id);
        if (dimension == 0) dimension = vector.length;
        assertEquals(dimension,vector.length);
        assertTrue(dimension > 0 && dimension <= 8192);
        double norm = 0;
        for (float v : vector) norm += v * v;
        assertTrue(norm > 0 && Double.isFinite(norm),"invalid vector " + id);
    }

    @Override QueryAttempt queryScoped(PersonalMemoryPrincipal owner, QueryCommand command,
                                      List<PersonalMemoryEntity> candidates, int topK) {
        // The exact-text isolation probe has no external vector and always stays local.
        float[] query = questions.get(command.query());
        if (query == null) return QueryAttempt.off();
        assertEquals(PersonalMemoryRetrievalFixture.OWNER,owner);
        String normalized = normalize(command.query());
        List<String> tokens = SPLIT.splitAsStream(normalized).filter(t -> t.length() >= 2).toList();
        var ranked = candidates.stream().map(row -> new Ranked(row,score(row,normalized,tokens,query)))
                .filter(r -> r.score() > 0)
                .sorted(Comparator.comparingDouble(Ranked::score).reversed()
                        .thenComparing(r -> r.row().getUpdatedAt(),Comparator.reverseOrder()))
                .limit(Math.min(20,topK)).toList();
        // v1 has only short rows. Fail if that assumption ever stops holding.
        assertTrue(ranked.stream().mapToInt(r -> r.row().getContent().length()).sum() <= PersonalMemoryRetrievalFixture.CHARS);
        return new QueryAttempt(PersonalMemoryKnowledgeQueryMode.ACTIVE,true,true,
                ranked.stream().map(r -> r.row().getId()).toList(),0,"REPLAY");
    }

    // PersonalMemoryIndexService.rankScore/lexicalScore, VERIFIED, no summaries in Control's outbox.
    private double score(PersonalMemoryEntity row, String q, List<String> tokens, float[] query) {
        String title = normalize(row.getTitle()), body = normalize(row.getContent());
        double raw = title.equals(q) ? 8 : title.contains(q) ? 4 : 0;
        if (body.contains(q)) raw += 3;
        for (String token : tokens) {
            if (title.contains(token)) raw += 1.5;
            if (body.contains(token)) raw += 1;
        }
        if (raw > 0) raw += .25;
        double lexical = raw / (raw + 4);
        float[] vector = vectors.documents().get(row.getId());
        if (vector == null) return lexical;
        double dot = 0, left = 0, right = 0;
        for (int i = 0; i < dimension; i++) {
            dot += query[i] * vector[i];
            left += query[i] * query[i];
            right += vector[i] * vector[i];
        }
        double cosine = Math.min(1,dot / Math.sqrt(left * right));
        return cosine < MIN_SCORE ? lexical : WEIGHT * cosine + (1 - WEIGHT) * lexical;
    }

    private static String normalize(String text) {
        return text == null ? "" : text.trim().replaceAll("\\s+"," ").toLowerCase(Locale.ROOT);
    }

    static void compare(Path file, Path output, PersonalMemoryRetrievalBenchmark.Report local) throws Exception {
        var client = new PersonalMemoryRetrievalHybrid(file);
        try {
            var hybrid = PersonalMemoryRetrievalBenchmark.run(client);
            var comparison = new LinkedHashMap<String,Object>();
            comparison.put("mode","offline replay, scoped owner only, peers local, HYBRID defaults");
            comparison.put("model",client.vectors.model());
            comparison.put("dimension",client.dimension);
            comparison.put("documents",client.vectors.documents().size());
            comparison.put("minimumCosine",MIN_SCORE);
            comparison.put("vectorWeight",WEIGHT);
            comparison.put("local",local.groups());
            comparison.put("hybrid",hybrid);
            for (String entry : List.of("auto","search")) {
                String key = entry + "/holdout/all";
                var a = local.groups().get(key);
                var b = hybrid.groups().get(key);
                comparison.put(entry + "DeltaPoints",100.0 * (b.top5() - a.top5()) / b.positives());
                System.out.println("HYBRID " + key + " " + b);
            }
            JSON.writerWithDefaultPrettyPrinter().writeValue(output.resolve("hybrid.json").toFile(),comparison);
            assertTrue(hybrid.answers().stream().noneMatch(PersonalMemoryRetrievalBenchmark.Score::leaked));
        } finally {
            client.shutdown();
        }
    }
}
