package com.enterprise.ai.control.memory;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static com.enterprise.ai.control.memory.PersonalMemoryRetrievalFixture.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Offline (Control + H2 only). From the repository root:
 * <pre>
 * mvn -pl :reachai-control-service -am test -Dtest=PersonalMemoryRetrievalBenchmarkTest
 *     -Dsurefire.failIfNoSpecifiedTests=false -Dmemory.benchmark.output=target/memory-bench
 *     -Dmemory.benchmark.load=true
 * </pre>
 * Quote -D options in PowerShell. The output path is relative to the Control module.
 * Omit the load property for a quick quality comparison.
 * Optional -Dmemory.benchmark.vectors=/absolute/vectors.json compares offline HYBRID scoring. With -Dmemory.benchmark.strict=true
 * the trial quality and latency targets also fail the build. Isolation and budget are always gates.
 * To compare other snapshots, run the same Benchmark and Load main methods with each compiled
 * Control revision and a separate output directory passed as the first argument.
 */
class PersonalMemoryRetrievalBenchmarkTest {

    @Test
    void frozenCorpusAndSafetyProbes() throws Exception {
        var baseline = JSON.readTree(resource("-baseline.json"));
        String corpus = resource(".tsv").replace("\r\n","\n");
        assertEquals(baseline.path("corpusSha256").asText(),PersonalMemoryService.sha256(corpus));
        assertEquals(240,corpus.lines().skip(1).count());
        assertEquals(9,baseline.path("scale").size());
        assertProbes(PersonalMemoryRetrievalBenchmark.probes());
    }

    private static void assertProbes(Map<String,Boolean> checks) {
        checks.forEach((name,passed) -> assertTrue(passed,name));
    }

    @Test
    @EnabledIfSystemProperty(named = "memory.benchmark.output", matches = ".+")
    void compareAgainstFrozenSnapshot() throws Exception {
        compare(Path.of(System.getProperty("memory.benchmark.output")));
    }

    public static void main(String[] args) throws Exception {
        compare(Path.of(args[0]));
    }

    private static void compare(Path path) throws Exception {
        Files.createDirectories(path);
        var baseline = JSON.readTree(resource("-baseline.json"));
        var report = PersonalMemoryRetrievalBenchmark.run();
        var writer = JSON.writerWithDefaultPrettyPrinter();
        writer.writeValue(path.resolve("quality.json").toFile(),report);
        assertEquals(baseline.path("corpusSha256").asText(),report.corpusSha256());
        assertEquals(480,report.answers().size());
        var gates = new LinkedHashMap<String,Boolean>();
        var groups = new LinkedHashMap<String,Object>();
        report.groups().forEach((name,row) -> {
            JsonNode old = baseline.path("groups").required(name);
            assertEquals(old.required("positives").asInt(),row.positives(),name);
            assertEquals(old.required("absent").asInt(),row.absent(),name);
            assertEquals(old.required("blocked").asInt(),row.blocked(),name);
            groups.put(name,Map.of("before",old,"after",row));
            if (name.endsWith("/holdout/all")) {
                gates.put(name + "/top5>=90%",100 * row.top5() >= 90 * row.positives());
                gates.put(name + "/falseNotes<=5%",100 * row.falseNotes() <= 5 * row.absent());
                System.out.printf("%s top5 %d -> %d/%d, falseNotes %d -> %d/%d, MRR %.4f -> %.4f%n",
                        name,old.path("top5").asInt(),row.top5(),row.positives(),
                        old.path("falseNotes").asInt(),row.falseNotes(),row.absent(),old.path("mrr").asDouble(),row.mrr());
            }
        });
        gates.put("isolation",report.answers().stream().noneMatch(PersonalMemoryRetrievalBenchmark.Score::leaked));
        gates.putAll(report.probes());
        var scale = new LinkedHashMap<String,Object>();
        if (Boolean.getBoolean("memory.benchmark.load")) {
            PersonalMemoryRetrievalLoad.main(new String[]{path.toString()});
            for (var old : baseline.path("scale")) {
                String cell = old.path("perOwner").asInt() + "-" + old.path("peers").asInt();
                var current = JSON.readTree(path.resolve("scale-" + cell + ".json").toFile());
                assertEquals(old.required("requests"),current.required("requests"));
                scale.put(cell,Map.of("before",old,"after",current));
                gates.put(cell + "/p95<=750ms",current.required("p95ms").asDouble() <= 750);
                gates.put(cell + "/owner",current.required("ownerMisses").asInt() == 0);
                gates.put(cell + "/target",current.required("targetMisses").asInt() == 0);
            }
        }
        writer.writeValue(path.resolve("comparison.json").toFile(),Map.of(
                "corpusSha256",report.corpusSha256(),"baseline",baseline.required("baseline"),
                "baselineSources",baseline.required("sourceSha256"),"groups",groups,"gates",gates,
                "scale",scale,"loadMeasured",!scale.isEmpty()));
        String vectors = System.getProperty("memory.benchmark.vectors");
        if (vectors != null && !vectors.isBlank()) {
            PersonalMemoryRetrievalHybrid.compare(Path.of(vectors),path,report);
        }
        assertTrue(gates.get("isolation"),"forbidden note returned");
        assertProbes(report.probes());
        if (Boolean.getBoolean("memory.benchmark.strict")) assertProbes(gates);
    }
}
