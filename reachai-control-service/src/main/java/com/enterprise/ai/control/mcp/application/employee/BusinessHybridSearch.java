package com.enterprise.ai.control.mcp.application.employee;

import com.enterprise.ai.control.client.model.ControlModelChatClient;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.IntStream;

/** Ranks a caller-filtered snapshot. Cached vectors never supply candidates or execution authority. */
@Service
public final class BusinessHybridSearch {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(BusinessHybridSearch.class);
    public record Options(boolean hybrid, String embeddingModelInstanceId, String rerankModelInstanceId) {}
    public record Document(String key, String title, String description, boolean modelEligible, String code) {
        public Document(String key, String title, String description) { this(key, title, description, true, ""); }
        String text() { return clip(key + " " + title + " " + code + " " + description, 960); }
    }
    private record Scope(String tenant, String project, String kind, String instance) {}
    private record Key(Scope scope, String digest) {}
    private record Vector(String model, float[] unit, long expires) {}
    private static final int BATCH = 48;
    private final ControlModelChatClient models;
    private final String embedding;
    private final String reranker;
    private final Map<Key,Vector> cache = Collections.synchronizedMap(new LinkedHashMap<>(256, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Key,Vector> entry) { return size() > 12000; }
    });
    private final Set<Scope> warming = ConcurrentHashMap.newKeySet();
    @Value("${REACHAI_DISCOVERY_MODEL_TIMEOUT_MS:3500}")
    long timeoutMs = 3500;
    private final ExecutorService requests = new ThreadPoolExecutor(0, 6, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), r -> {
                Thread thread = new Thread(r, "business-discovery-query");
                thread.setDaemon(true);
                return thread;
            });
    private final ExecutorService worker = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(4), r -> {
                Thread thread = new Thread(r, "business-discovery-embeddings");
                thread.setDaemon(true);
                return thread;
            });

    public BusinessHybridSearch(ControlModelChatClient models,
            @Value("${REACHAI_DISCOVERY_EMBEDDING_MODEL:}") String embedding,
            @Value("${REACHAI_DISCOVERY_RERANK_MODEL:}") String reranker) {
        this.models = models;
        this.embedding = embedding;
        this.reranker = reranker;
    }

    @PreDestroy public void close() {
        worker.shutdownNow();
        requests.shutdownNow();
    }

    /** Isolate slow model calls so an outage cannot consume the whole Agent turn. */
    private <T> T bounded(Callable<T> task) {
        Future<T> future = requests.submit(task);
        try {
            return future.get(Math.max(1, Math.min(10000, timeoutMs)), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Discovery interrupted", interrupted);
        } catch (TimeoutException | ExecutionException failure) {
            throw new IllegalStateException("Discovery model unavailable", failure);
        } finally {
            if (!future.isDone()) future.cancel(true);
        }
    }

    public List<Integer> rank(String tenant, String project, String kind, String query, List<Document> docs,
                              int limit, Options options) {
        if (docs.isEmpty() || limit <= 0) return List.of();
        String q = clip(Objects.toString(query, "").strip(), 200);
        if (q.isEmpty()) return IntStream.range(0, Math.min(limit, docs.size())).boxed().toList();
        var texts = docs.stream().map(Document::text).toList();
        double[] lexical = BusinessBm25.scores(q, texts);
        double[] fused = new double[docs.size()];
        var wordOrder = order(lexical, 0);
        fuse(fused, wordOrder);
        boolean hybrid = options == null || options.hybrid();
        String instance = choose(options == null ? null : options.embeddingModelInstanceId(), embedding);
        String rerank = choose(options == null ? null : options.rerankModelInstanceId(), reranker);
        var eligible = IntStream.range(0, docs.size()).filter(i -> docs.get(i).modelEligible()).boxed().toList();
        if (hybrid && models != null && !instance.isBlank() && !eligible.isEmpty()) {
            var scope = new Scope(tenant, project, kind, instance);
            try {
                var semantic = bounded(() -> semantic(scope, q, eligible.stream().map(texts::get).toList(),
                        order(eligible.stream().mapToDouble(i -> lexical[i]).toArray(), 0)));
                fuse(fused, semantic.stream().map(eligible::get).toList());
            } catch (RuntimeException unavailable) {
                log.debug("Business discovery using lexical fallback for {} ({})", kind, unavailable.getClass().getSimpleName());
            }
        }
        for (int i = 0; i < docs.size(); i++) {
            var d = docs.get(i);
            if (q.equalsIgnoreCase(d.key()) || q.equalsIgnoreCase(d.title()) || q.equalsIgnoreCase(d.code())) fused[i] += 1;
        }
        var candidates = order(fused, 0).stream().limit(32).toList();
        var rerankable = candidates.stream().filter(i -> docs.get(i).modelEligible()).toList();
        if (hybrid && models != null && rerankable.size() > 1 && !rerank.isBlank()) {
            try {
                var result = bounded(() -> models.rerankForProject(new ControlModelChatClient.ProjectRerankRequest(
                        project, rerank, q, rerankable.stream().map(texts::get).toList(), rerankable.size())));
                if (result != null && result.getCode() == 200 && result.getData() != null) {
                    var items = result.getData().results();
                    var valid = new HashSet<Integer>();
                    if (items != null && !items.isEmpty() && items.stream().allMatch(i -> i != null
                            && i.index() >= 0 && i.index() < rerankable.size() && Float.isFinite(i.score()) && valid.add(i.index()))) {
                        var reranked = items.stream().sorted(Comparator.comparingDouble(ControlModelChatClient.RerankItem::score)
                                .reversed()).map(i -> rerankable.get(i.index())).toList();
                        for (int i = 0; i < reranked.size(); i++) fused[reranked.get(i)] += 0.25 / (i + 1);
                    }
                }
            } catch (RuntimeException unavailable) {
                log.debug("Business discovery keeping fused order for {} ({})", kind, unavailable.getClass().getSimpleName());
            }
        }
        return candidates.stream().sorted(Comparator.comparingDouble((Integer i) -> fused[i]).reversed()).limit(limit).toList();
    }

    private static String choose(String preferred, String fallback) {
        return preferred == null || preferred.isBlank() ? fallback : preferred.trim();
    }

    private static List<Integer> order(double[] scores, double threshold) {
        return IntStream.range(0, scores.length).filter(i -> scores[i] > threshold).boxed()
                .sorted(Comparator.comparingDouble((Integer i) -> scores[i]).reversed()).toList();
    }

    private static void fuse(double[] scores, List<Integer> ranked) {
        for (int i = 0; i < Math.min(64, ranked.size()); i++) scores[ranked.get(i)] += 1.0 / (20 + i);
    }

    private List<Integer> semantic(Scope scope, String query, List<String> texts, List<Integer> wordOrder) {
        var keys = texts.stream().map(t -> new Key(scope, digest(t))).toList();
        var missing = new LinkedHashMap<Key,String>();
        for (var i : wordOrder) if (get(keys.get(i)) == null) missing.put(keys.get(i), texts.get(i));
        for (int i = 0; i < keys.size(); i++) if (get(keys.get(i)) == null) missing.put(keys.get(i), texts.get(i));
        // Bound the queue retained by a cold or very large catalog. Later queries continue warming.
        var batch = missing.entrySet().stream().limit(12000).toList();
        int first = Math.min(BATCH, batch.size());
        Vector target = embed(scope, query, batch.subList(0, first));
        if (first < batch.size() && warming.add(scope)) {
            try {
                worker.execute(() -> {
                    try {
                        for (int i = first; i < batch.size() && !Thread.currentThread().isInterrupted(); i += BATCH) {
                            var next = batch.subList(i, Math.min(i + BATCH, batch.size())).stream()
                                    .filter(entry -> get(entry.getKey()) == null).toList();
                            if (!next.isEmpty()) embed(scope, null, next);
                        }
                    } catch (RuntimeException unavailable) { /* next eligible search retries missing vectors */ }
                    finally { warming.remove(scope); }
                });
            } catch (RejectedExecutionException busy) { warming.remove(scope); }
        }
        double[] similarities = new double[keys.size()];
        for (int i = 0; i < keys.size(); i++) {
            Vector item = get(keys.get(i));
            if (item == null || !target.model.equals(item.model) || target.unit.length != item.unit.length) continue;
            for (int j = 0; j < item.unit.length; j++) similarities[i] += target.unit[j] * item.unit[j];
        }
        return order(similarities, 0.35);
    }

    private Vector get(Key key) {
        var entry = cache.get(key);
        return entry == null || entry.expires < System.nanoTime() ? null : entry;
    }

    private Vector embed(Scope scope, String query, List<Map.Entry<Key,String>> entries) {
        List<String> inputs = new ArrayList<>();
        if (query != null) inputs.add(query);
        entries.forEach(entry -> inputs.add(entry.getValue()));
        var response = models.embedForProject(new ControlModelChatClient.ProjectEmbeddingRequest(
                scope.project, scope.instance, inputs));
        if (response == null || response.getCode() != 200 || response.getData() == null)
            throw new IllegalStateException("Embedding unavailable");
        var data = response.getData();
        if (data.dimension() <= 0 || data.dimension() > 8192 || data.embeddings().size() != inputs.size())
            throw new IllegalArgumentException("Invalid embedding batch");
        String signature = data.provider() + "/" + data.model();
        var vectors = data.embeddings().stream().map(values -> {
            if (values.size() != data.dimension()) throw new IllegalArgumentException("Invalid vector dimension");
            float[] unit = new float[values.size()];
            double norm = 0;
            for (int i = 0; i < unit.length; i++) {
                unit[i] = values.get(i);
                norm += (double) unit[i] * unit[i];
            }
            if (!Double.isFinite(norm) || norm == 0) throw new IllegalArgumentException("Invalid vector");
            double scale = Math.sqrt(norm);
            for (int i = 0; i < unit.length; i++) unit[i] /= scale;
            return new Vector(signature, unit, System.nanoTime() + TimeUnit.MINUTES.toNanos(30));
        }).toList();
        for (int i = 0; i < entries.size(); i++) cache.put(entries.get(i).getKey(), vectors.get(i + (query == null ? 0 : 1)));
        return vectors.get(0);
    }

    private static String digest(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static String clip(String text, int limit) {
        if (text.length() <= limit) return text;
        return text.substring(0, Character.isHighSurrogate(text.charAt(limit - 1)) ? limit - 1 : limit);
    }
}
