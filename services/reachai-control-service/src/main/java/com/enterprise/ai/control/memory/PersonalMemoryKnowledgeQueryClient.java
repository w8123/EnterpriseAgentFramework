package com.enterprise.ai.control.memory;

import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.memory.PersonalMemoryService.QueryCommand;
import jakarta.annotation.PreDestroy;

/** Optional scalable retrieval path. Callers must still revalidate every returned id in Control. */
@Component
public class PersonalMemoryKnowledgeQueryClient {

    static final String QUERY_PATH = "/internal/knowledge/personal-memories/query";
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
    private final InternalServiceAuthSigner signer;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String knowledgeServiceUrl;
    private final PersonalMemoryKnowledgeQueryMode mode;

    private final PersonalMemoryOutboxMapper outbox;
    private final Set<String> projects;
    private final int samplePercent;
    private final int timeoutMs;
    // Direct handoff: no backlog of personal questions, no caller-runs rejection policy.
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(0, 2, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), task -> {
                Thread worker = new Thread(task, "memory-projection-query");
                worker.setDaemon(true);
                return worker;
            });

    public PersonalMemoryKnowledgeQueryClient(
            PersonalMemoryOutboxMapper outbox,
            @Value("${reachai.context.personal-memory.knowledge-query-projects:}") String projects,
            @Value("${reachai.context.personal-memory.shadow-sample-percent:5}") int samplePercent,
            @Value("${reachai.context.personal-memory.knowledge-query-timeout-ms:350}") int timeoutMs,
            InternalServiceAuthSigner signer,
            ObjectMapper objectMapper,
            @Value("${services.knowledge-service.url:http://localhost:18602}") String knowledgeServiceUrl,
            @Value("${reachai.context.personal-memory.knowledge-query-mode:OFF}") String mode) {
        this.outbox = outbox;
        this.projects = java.util.Arrays.stream(projects.split(",")).map(String::trim)
                .filter(name -> !name.isEmpty()).collect(java.util.stream.Collectors.toUnmodifiableSet());
        this.samplePercent = Math.max(0, Math.min(100, samplePercent));
        this.timeoutMs = Math.max(50, Math.min(750, timeoutMs));
        this.signer = signer;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        this.knowledgeServiceUrl = normalize(knowledgeServiceUrl);
        this.mode = PersonalMemoryKnowledgeQueryMode.parse(mode);
    }

    @PreDestroy
    void shutdown() {
        workers.shutdownNow();
    }

    QueryAttempt queryScoped(PersonalMemoryPrincipal owner, QueryCommand command,
                             List<PersonalMemoryEntity> candidates, int topK) {
        if (!mode.queriesKnowledge() || command.projectCode() == null || !projects.contains(command.projectCode())
                || command.query() == null || command.query().isBlank() || candidates.isEmpty()) {
            return QueryAttempt.off();
        }
        if (mode == PersonalMemoryKnowledgeQueryMode.SHADOW &&
                ThreadLocalRandom.current().nextInt(100) >= samplePercent) return QueryAttempt.off();
        long startedAt = System.nanoTime();
        Map<String, String> revisions = new LinkedHashMap<>();
        for (var row : candidates) {
            if (row.getRevisionKey() == null || row.getId() == null || !owner.tenantId().equals(row.getTenantId())
                    || !owner.runtimeUserId().equals(row.getOwnerId()) || !owner.ownerDomain().equals(row.getOwnerDomain())
                    || !PersonalMemoryScope.of(row.getProjectCode()).key().equals(row.getScopeKey())
                    || row.getProjectCode() != null && !command.projectCode().equals(row.getProjectCode())) continue;
            revisions.put(row.getId().toString(), row.getRevisionKey());
        }
        if (revisions.isEmpty() || revisions.size() > 1000) return failed(startedAt, "NO_COVERAGE");
        // Do not capture full memory rows, the turn or its trace in the background task.
        String text = command.query().strip();
        String question = text.substring(0, text.offsetByCodePoints(0, Math.min(512, text.codePointCount(0, text.length()))));
        CompletableFuture<QueryAttempt> work;
        try {
            work = CompletableFuture.supplyAsync(() -> query(owner, question, topK, revisions, startedAt), workers)
                    .orTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                    .exceptionally(error -> failed(startedAt, error instanceof TimeoutException ? "TIMEOUT" : "ERROR"));
        } catch (RejectedExecutionException busy) {
            return failed(startedAt, "BUSY");
        }
        if (mode == PersonalMemoryKnowledgeQueryMode.SHADOW) {
            return new QueryAttempt(mode, true, false, List.of(), 0, "PENDING", work);
        }
        try {
            return work.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return failed(startedAt, "INTERRUPTED");
        } catch (ExecutionException | TimeoutException ex) {
            return failed(startedAt, "TIMEOUT");
        }
    }

    void record(PersonalMemoryRetrievalTelemetry telemetry, QueryAttempt attempt,
                List<Long> selected, Set<Long> candidates, int topK) {
        if (attempt.pending() == null) {
            telemetry.record(attempt, selected, candidates, topK);
        } else {
            Set<Long> snapshot = Set.copyOf(candidates);
            attempt.pending().thenAccept(result -> telemetry.record(result, selected, snapshot, topK));
        }
    }

    private QueryAttempt query(PersonalMemoryPrincipal owner, String query, int topK,
                               Map<String, String> revisions, long startedAt) {
        String tenantId = owner.tenantId();
        String runtimeUserId = owner.runtimeUserId();
        String ownerDomain = owner.ownerDomain();
        try {
            Map<Long, Long> versions = new LinkedHashMap<>();
            for (var receipt : outbox.latestReceipts(List.copyOf(revisions.keySet()))) {
                String revision = revisions.get(receipt.getAggregateId());
                if (revision != null && revision.equals(objectMapper.readTree(receipt.getPayloadJson())
                        .path("revisionKey").asText())) {
                    versions.put(Long.parseLong(receipt.getAggregateId()), receipt.getId());
                }
            }
            if (versions.isEmpty() || (mode.affectsRanking() && versions.size() != revisions.size())) {
                return failed(startedAt, "NO_COVERAGE");
            }
            long remaining = timeoutMs - TimeUnit.NANOSECONDS.toMillis(elapsed(startedAt));
            if (remaining <= 0) return failed(startedAt, "TIMEOUT");
            Map<String, Object> request = new LinkedHashMap<>();
            request.put("tenantId", tenantId);
            request.put("sourceVersions", versions);
            request.put("runtimeUserId", runtimeUserId);
            request.put("ownerDomain", ownerDomain);
            request.put("query", query == null ? "" : query);
            request.put("topK", topK);
            byte[] body = objectMapper.writeValueAsBytes(request);
            Map<String, String> headers = signer.sign("POST", QUERY_PATH, "MEMORY_INDEXER",
                    tenantId, runtimeUserId, body);
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(knowledgeServiceUrl + "/ai" + QUERY_PATH))
                    .timeout(Duration.ofMillis(remaining))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body));
            headers.forEach(builder::header);
            HttpResponse<java.io.InputStream> response = httpClient.send(
                    builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                close(response.body());
                return failed(startedAt, "HTTP_ERROR");
            }
            byte[] responseBody;
            // BodyHandlers.ofInputStream completes at the headers. Bound slow bodies too,
            // otherwise two stalled responses can permanently exhaust the worker pool.
            long bodyMillis = timeoutMs - TimeUnit.NANOSECONDS.toMillis(elapsed(startedAt));
            if (bodyMillis <= 0) {
                close(response.body());
                return failed(startedAt, "TIMEOUT");
            }
            try (java.io.InputStream input = response.body()) {
                var deadline = CompletableFuture.runAsync(() -> close(input),
                        CompletableFuture.delayedExecutor(bodyMillis, TimeUnit.MILLISECONDS));
                try {
                    responseBody = input == null ? new byte[0] : input.readNBytes(1_048_577);
                } finally {
                    deadline.cancel(false);
                }
            }
            if (responseBody.length > 1_048_576) return failed(startedAt, "OVERSIZED_RESPONSE");
            Map<String, Object> parsed = objectMapper.readValue(responseBody, MAP);
            // Old Knowledge nodes may silently ignore new request fields.
            if (!Boolean.TRUE.equals(parsed.get("scoped"))) return failed(startedAt, "UNSCOPED");
            Object rawHits = parsed.get("hits");
            if (!(rawHits instanceof Iterable<?> hits)) return failed(startedAt, "INVALID_RESPONSE");
            java.util.ArrayList<Long> ids = new java.util.ArrayList<>();
            for (Object raw : hits) {
                if (!(raw instanceof Map<?, ?> hit)) continue;
                Object id = hit.get("memoryId");
                if (id instanceof Number number) ids.add(number.longValue());
                else if (id != null) try { ids.add(Long.parseLong(String.valueOf(id))); } catch (Exception ignored) { }
            }
            if (!versions.keySet().containsAll(ids)) return failed(startedAt, "INVALID_SCOPE");
            return new QueryAttempt(mode, true, true, List.copyOf(ids),
                    elapsed(startedAt), "SUCCESS");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return failed(startedAt, "INTERRUPTED");
        } catch (Exception ex) {
            return failed(startedAt, "ERROR");
        }
    }

    private QueryAttempt failed(long startedAt, String outcome) {
        return new QueryAttempt(mode, true, false, List.of(), elapsed(startedAt), outcome);
    }

    private static long elapsed(long startedAt) {
        return Math.max(0L, System.nanoTime() - startedAt);
    }

    private static void close(java.io.InputStream input) {
        if (input == null) return;
        try {
            input.close();
        } catch (Exception ignored) {
        }
    }

    private static String normalize(String value) {
        String result = value == null ? "" : value.trim();
        while (result.endsWith("/")) result = result.substring(0, result.length() - 1);
        return result;
    }

    public record QueryAttempt(PersonalMemoryKnowledgeQueryMode mode,
                               boolean attempted,
                               boolean successful,
                               List<Long> ids,
                               long elapsedNanos,
                               String outcome,
                               CompletableFuture<QueryAttempt> pending) {
        public QueryAttempt(PersonalMemoryKnowledgeQueryMode mode, boolean attempted, boolean successful,
                            List<Long> ids, long elapsedNanos, String outcome) {
            this(mode, attempted, successful, ids, elapsedNanos, outcome, null);
        }

        public QueryAttempt {
            ids = ids == null ? List.of() : List.copyOf(ids);
            outcome = outcome == null || outcome.isBlank() ? "ERROR" : outcome;
        }

        static QueryAttempt off() {
            return new QueryAttempt(PersonalMemoryKnowledgeQueryMode.OFF,
                    false, true, List.of(), 0L, "OFF");
        }
    }
}
