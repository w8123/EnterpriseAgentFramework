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
    public record Document(String key, String title, String description, boolean modelEligible, String code,
                           String module, String usage) {
        public Document(String key, String title, String description) { this(key, title, description, true, ""); }
        public Document(String key, String title, String description, boolean modelEligible, String code) {
            this(key, title, description, modelEligible, code, "", "");
        }
        String text() { return clip(key + " " + title + " " + code + " " + (module.isBlank() ? "" : module + " ") + description, 1600); }
    }
    record Ranking(List<Integer> hits, Map<String, Object> diagnostics) {}
    private record Scope(String tenant, String project, String kind, String instance) {}
    private record Key(Scope scope, String digest) {}
    private record Vector(String model, float[] unit, long expires, long generatedAt) {}
    private record SemanticMatches(List<Integer> hits, int ready) {}
    @org.springframework.beans.factory.annotation.Autowired
    void storage(DiscoveryVectorStore store) { this.store = store; }
    private DiscoveryVectorStore store;
    private static final int BATCH = 48;
    // ProjectModelGenerationController checks String.length() across all inputs, including the question.
    private static final int MAX_EMBEDDING_CHARS = 64_000;
    private static final int LARGE_CATALOG = 4 * BATCH;
    // Keep a cold interactive request to ten texts. Larger requests may require serial provider calls.
    private static final int COLD_PROJECT_DOCUMENTS = 9;
    private final ControlModelChatClient models;
    private com.enterprise.ai.control.identity.ResourceAccessService resources;

    @org.springframework.beans.factory.annotation.Autowired
    void resourceAccess(com.enterprise.ai.control.identity.ResourceAccessService resources) {
        this.resources = resources;
    }
    private final String embedding;
    private final String reranker;
    private final Map<Key,Vector> cache = Collections.synchronizedMap(new LinkedHashMap<>(256, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Key,Vector> entry) { return size() > 12000; }
    });
    private final Set<Scope> warming = ConcurrentHashMap.newKeySet();
    private record ModelShape(String digest, int dimension) {}
    private final Map<Scope,ModelShape> activeModels = Collections.synchronizedMap(new LinkedHashMap<>(32, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Scope,ModelShape> entry) { return size() > 256; }
    });
    @Value("${REACHAI_DISCOVERY_MODEL_TIMEOUT_MS:3500}")
    long timeoutMs = 3500;
    // Separate from model requests: a rank task can itself be waiting for embedding or reranking.
    private final ExecutorService searches = new ThreadPoolExecutor(0, 5, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), r -> {
                Thread thread = new Thread(r, "business-discovery-topic");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.CallerRunsPolicy());
    // A completed embedding wakes its caller before the worker necessarily polls the queue.
    // Make room for those reranks alongside the waiting wave, but admit only two waves in total.
    private static final int MODEL_CONCURRENCY = 6;
    private static final int MODEL_CAPACITY = 2 * MODEL_CONCURRENCY;
    private final Semaphore modelSlots = new Semaphore(MODEL_CAPACITY);
    private final ThreadPoolExecutor requests = new ThreadPoolExecutor(MODEL_CONCURRENCY, MODEL_CONCURRENCY,
            30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(MODEL_CAPACITY), r -> {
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
        requests.allowCoreThreadTimeOut(true);
    }

    @PreDestroy public void close() {
        worker.shutdownNow();
        searches.shutdownNow();
        for (var pending : requests.shutdownNow()) {
            if (pending instanceof Future<?> future) future.cancel(false);
        }
    }

    /** Isolate slow model calls so an outage cannot consume the whole Agent turn. */
    private <T> T bounded(Callable<T> task) {
        return modelRequest(task, true);
    }

    private <T> T modelRequest(Callable<T> task, boolean online) {
        var future = new FutureTask<>(task);
        if (!modelSlots.tryAcquire()) throw new RejectedExecutionException("Discovery model capacity exhausted");
        try {
            requests.execute(future);
            // Background indexing shares the outbound limit and retains the model client's timeout.
            if (!online) return future.get();
            return future.get(Math.max(1, Math.min(10000, timeoutMs)), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Discovery interrupted", interrupted);
        } catch (TimeoutException | ExecutionException failure) {
            throw new IllegalStateException("Discovery model unavailable", failure);
        } finally {
            if (future.cancel(true)) requests.remove(future);
            modelSlots.release();
        }
    }

    Ranking discover(String tenant, String project, List<String> queries, List<Document> documents, int limit, Options options) {
        if (queries.size() < 2) {
            var status = new LinkedHashMap<String, Object>();
            var hits = rankTopic(tenant, project, "INTERFACE", queries.isEmpty() ? null : queries.get(0),
                    documents, limit, options, status);
            return new Ranking(hits, status);
        }
        var rankings = queries.stream().map(query -> CompletableFuture.supplyAsync(
                () -> discover(tenant, project, List.of(query), documents, Math.max(12, limit), options), searches)).toList();
        // Reserve a place for each topic. Different uses of one operation share one candidate slot.
        double[] scores = new double[documents.size()];
        var winners = new HashSet<Integer>();
        var results = rankings.stream().map(CompletableFuture::join).toList();
        for (var result : results) {
            fuse(scores, result.hits);
            if (!result.hits.isEmpty()) winners.add(result.hits.get(0));
        }
        var ordered = order(scores, 0);
        var selected = distinct(ordered, documents, limit);
        if (winners.size() <= limit) {
            var included = new LinkedHashSet<String>();
            winners.forEach(i -> included.add(documents.get(i).key));
            for (int i : ordered) if (included.size() < limit) included.add(documents.get(i).key);
            selected = distinct(ordered.stream().filter(i -> included.contains(documents.get(i).key)).toList(), documents, limit);
        }
        return new Ranking(selected, Map.of("topics", results.stream().map(Ranking::diagnostics).toList()));
    }

    public List<Integer> rank(String tenant, String project, String kind, String query, List<Document> docs,
                              int limit, Options options) {
        return rankTopic(tenant, project, kind, query, docs, limit, options, new LinkedHashMap<>());
    }

    private static List<Integer> distinct(List<Integer> order, List<Document> docs, int limit) {
        var seen = new HashSet<String>();
        return order.stream().filter(i -> seen.add(docs.get(i).key)).limit(limit).toList();
    }

    private List<Integer> rankTopic(String tenant, String project, String kind, String query, List<Document> docs,
                              int limit, Options options, Map<String,Object> status) {
        if (docs.isEmpty() || limit <= 0) return List.of();
        String q = clip(Objects.toString(query, "").strip(), 200);
        if (q.isEmpty()) return distinct(IntStream.range(0, docs.size()).boxed().toList(), docs, limit);
        var texts = docs.stream().map(Document::text).toList();
        double[] lexical = BusinessBm25.scores(q, texts);
        // A module is a soft preference only. An exact business use can beat thousands of generic summaries.
        for (int i = 0; i < docs.size(); i++) {
            var doc = docs.get(i);
            if (!doc.module.isBlank() && q.contains(doc.module)) lexical[i] *= 1.5;
            if (!doc.usage.isEmpty() && !doc.title.isBlank() && q.contains(doc.title)) lexical[i] += 25;
        }
        double[] fused = new double[docs.size()];
        var wordOrder = order(lexical, 0);
        fuse(fused, distinct(wordOrder, docs, 64));
        boolean hybrid = options == null || options.hybrid();
        boolean personal = project != null && project.contains(":");
        String instance = choose(options == null ? null : options.embeddingModelInstanceId(), personal ? "" : embedding);
        String rerank = choose(options == null ? null : options.rerankModelInstanceId(), personal ? "" : reranker);
        var eligible = IntStream.range(0, docs.size()).filter(i -> docs.get(i).modelEligible()).boxed().toList();
        status.put("documents", docs.size());
        status.put("eligible", eligible.size());
        status.put("keywordMatches", wordOrder.size());
        status.put("embedding", !hybrid ? "DISABLED" : instance.isBlank() ? "NOT_CONFIGURED" : "SKIPPED");
        status.put("rerank", !hybrid ? "DISABLED" : rerank.isBlank() ? "NOT_CONFIGURED" : "SKIPPED");
        if (hybrid && models != null && !instance.isBlank() && !eligible.isEmpty()) {
            var scope = new Scope(tenant, project, kind, instance);
            try {
                var semantic = bounded(() -> semantic(scope, q, eligible.stream().map(texts::get).toList(),
                        order(eligible.stream().mapToDouble(i -> lexical[i]).toArray(), 0)));
                fuse(fused, distinct(semantic.hits.stream().map(eligible::get).toList(), docs, 64));
                status.put("embedding", semantic.ready == eligible.size() ? "READY" : "PARTIAL");
                status.put("indexed", semantic.ready);
            } catch (RuntimeException unavailable) {
                status.put("embedding", "UNAVAILABLE");
                // A slow first query must not leave SEARCH permanently cold. Never retry the user query
                // or enqueue an independent application's short-lived directory after its request.
                if (unavailable.getCause() instanceof TimeoutException && persistent(scope)
                        && eligible.size() > LARGE_CATALOG) warm(tenant, project, docs, options);
                log.debug("Business discovery using lexical fallback for {} ({})", kind, unavailable.getClass().getSimpleName());
            }
        }
        for (int i = 0; i < docs.size(); i++) {
            var d = docs.get(i);
            if (q.equalsIgnoreCase(d.key()) || q.equalsIgnoreCase(d.title()) || q.equalsIgnoreCase(d.code())) fused[i] += 1;
        }
        var candidates = distinct(order(fused, 0), docs, 32);
        var rerankable = candidates.stream().filter(i -> docs.get(i).modelEligible()).toList();
        if (hybrid && models != null && rerankable.size() > 1 && !rerank.isBlank()) {
            status.put("rerank", "UNAVAILABLE");
            try {
                var result = bounded(() -> {
                    var source = requireModel(project, rerank);
                    return models.rerankForProject(new ControlModelChatClient.ProjectRerankRequest(
                            project, rerank, q, rerankable.stream().map(texts::get).toList(), rerankable.size(),
                            null, null, null, source));
                });
                if (result != null && result.getCode() == 200 && result.getData() != null) {
                    var items = result.getData().results();
                    var valid = new HashSet<Integer>();
                    if (items != null && !items.isEmpty() && items.stream().allMatch(i -> i != null
                            && i.index() >= 0 && i.index() < rerankable.size() && Float.isFinite(i.score()) && valid.add(i.index()))) {
                        var reranked = items.stream().sorted(Comparator.comparingDouble(ControlModelChatClient.RerankItem::score)
                                .reversed()).map(i -> rerankable.get(i.index())).toList();
                        for (int i = 0; i < reranked.size(); i++) fused[reranked.get(i)] += 0.25 / (i + 1);
                        status.put("rerank", "READY");
                    }
                }
            } catch (RuntimeException unavailable) {
                log.debug("Business discovery keeping fused order for {} ({})", kind, unavailable.getClass().getSimpleName());
            }
        }
        return candidates.stream().sorted(Comparator.comparingDouble((Integer i) -> fused[i]).reversed()).limit(limit).toList();
    }

    /** Check each explicit model immediately before sending any catalog text to the signed model endpoint. */
    private String requireModel(String project, String model) {
        if (project == null || !project.contains(":")) return null;
        int separator = project.indexOf(':');
        var kind = project.substring(0, separator);
        var id = project.substring(separator + 1);
        if (resources == null || !("AGENT".equals(kind) || "WORKFLOW".equals(kind))
                || !resources.allowsUse(kind, id, "MODEL", model)) {
            throw new IllegalStateException("Application model is not authorized");
        }
        return kind;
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

    boolean canWarm(String project, Options options) {
        return models != null && project != null && !project.contains(":") && (options == null || options.hybrid())
                && !choose(options == null ? null : options.embeddingModelInstanceId(), embedding).isBlank();
    }

    /** AUTO already has a verified employee catalog before the first question is decomposed. */
    void warm(String tenant, String project, List<Document> documents, Options options) {
        if (!canWarm(project, options)) return;
        var scope = new Scope(tenant, project, "INTERFACE",
                choose(options == null ? null : options.embeddingModelInstanceId(), embedding));
        if (!warming.add(scope)) return;
        try {
            worker.execute(() -> {
                try {
                    var texts = documents.stream().filter(Document::modelEligible).limit(12000).map(Document::text).toList();
                    var keys = texts.stream().map(t -> new Key(scope, digest(t))).toList();
                    restore(scope, keys);
                    var missing = new LinkedHashMap<Key,String>();
                    for (int i = 0; i < keys.size(); i++) if (get(keys.get(i)) == null) missing.put(keys.get(i), texts.get(i));
                    if (!missing.isEmpty()) fill(scope, List.copyOf(missing.entrySet()), 0);
                } catch (RuntimeException unavailable) {
                    log.debug("Catalog pre-indexing deferred");
                } finally { warming.remove(scope); }
            });
        } catch (RejectedExecutionException busy) { warming.remove(scope); }
    }

    private static boolean persistent(Scope scope) {
        return "INTERFACE".equals(scope.kind) && scope.project != null && !scope.project.contains(":");
    }

    private static String scopeKey(Scope scope) {
        return digest(String.join("\u0000", scope.tenant, scope.project, scope.kind, scope.instance));
    }

    private void restore(Scope scope, List<Key> keys) {
        if (store == null || !persistent(scope)) return;
        var wanted = new HashSet<String>();
        for (Key key : keys) if (get(key) == null) wanted.add(key.digest);
        store.read(scopeKey(scope), wanted, (hash, entry) -> {
            // A model instance can be reconfigured in place. Do not repeatedly restore stale vectors.
            var current = activeModels.get(scope);
            if (current != null && (!current.digest.equals(entry.modelDigest()) || current.dimension != entry.unit().length)) return;
            var key = new Key(scope, hash);
            if (get(key) == null) cache.put(key, new Vector(entry.modelDigest(), entry.unit(),
                    System.nanoTime() + TimeUnit.MINUTES.toNanos(30), entry.generatedAt()));
        });
    }

    private static int batchEnd(List<Map.Entry<Key,String>> batch, int start, int limit, int chars) {
        int end = start;
        while (end < batch.size() && end - start < limit) {
            int length = batch.get(end).getValue().length();
            if (chars + length > MAX_EMBEDDING_CHARS) break;
            chars += length;
            end++;
        }
        if (end == start && start < batch.size()) throw new IllegalArgumentException("Embedding text exceeds input budget");
        return end;
    }

    private void fill(Scope scope, List<Map.Entry<Key,String>> batch, int first) {
        for (int i = first; i < batch.size() && !Thread.currentThread().isInterrupted(); ) {
            int end = batchEnd(batch, i, BATCH, 0);
            var next = batch.subList(i, end).stream()
                    .filter(entry -> get(entry.getKey()) == null).toList();
            if (!next.isEmpty()) modelRequest(() -> embed(scope, null, next), false);
            i = end;
        }
        if (store == null || !persistent(scope)) return;
        var snapshot = new LinkedHashMap<String, DiscoveryVectorStore.Entry>();
        synchronized (cache) {
            cache.forEach((key, vector) -> {
                if (scope.equals(key.scope) && vector.expires >= System.nanoTime()) {
                    snapshot.put(key.digest, new DiscoveryVectorStore.Entry(vector.model, vector.unit, vector.generatedAt));
                }
            });
        }
        store.save(scopeKey(scope), snapshot);
    }

    private SemanticMatches semantic(Scope scope, String query, List<String> texts, List<Integer> wordOrder) {
        var keys = texts.stream().map(t -> new Key(scope, digest(t))).toList();
        restore(scope, keys);
        var missing = new LinkedHashMap<Key,String>();
        for (var i : wordOrder) if (get(keys.get(i)) == null) missing.put(keys.get(i), texts.get(i));
        for (int i = 0; i < keys.size(); i++) if (get(keys.get(i)) == null) missing.put(keys.get(i), texts.get(i));
        // Bound the queue retained by a cold or very large catalog. Later queries continue warming.
        var batch = missing.entrySet().stream().limit(12000).toList();
        int firstLimit = persistent(scope) && texts.size() > LARGE_CATALOG ? COLD_PROJECT_DOCUMENTS : BATCH;
        int first = batchEnd(batch, 0, firstLimit, query.length());
        Vector target = embed(scope, query, batch.subList(0, first));
        if (persistent(scope)) activeModels.put(scope, new ModelShape(target.model, target.unit.length));
        // A personal catalog must never outlive its checked request in a deferred warm-up job.
        if (!batch.isEmpty() && (first < batch.size() || store != null) && persistent(scope) && warming.add(scope)) {
            try {
                worker.execute(() -> {
                    try {
                        fill(scope, batch, first);
                    } catch (RuntimeException unavailable) { /* next eligible search retries missing vectors */ }
                    finally { warming.remove(scope); }
                });
            } catch (RejectedExecutionException busy) { warming.remove(scope); }
        }
        double[] similarities = new double[keys.size()];
        int ready = 0;
        for (int i = 0; i < keys.size(); i++) {
            Vector item = get(keys.get(i));
            if (item == null) continue;
            if (!target.model.equals(item.model) || target.unit.length != item.unit.length) {
                cache.remove(keys.get(i), item);
                continue;
            }
            ready++;
            for (int j = 0; j < item.unit.length; j++) similarities[i] += target.unit[j] * item.unit[j];
        }
        return new SemanticMatches(order(similarities, 0.35), ready);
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
                scope.project, scope.instance, inputs, null, null, null, requireModel(scope.project, scope.instance)));
        if (response == null || response.getCode() != 200 || response.getData() == null)
            throw new IllegalStateException("Embedding unavailable");
        var data = response.getData();
        if (data.dimension() <= 0 || data.dimension() > 8192 || data.embeddings().size() != inputs.size())
            throw new IllegalArgumentException("Invalid embedding batch");
        String signature = digest(data.provider() + "/" + data.model());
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
            return new Vector(signature, unit, System.nanoTime() + TimeUnit.MINUTES.toNanos(30), System.currentTimeMillis());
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
