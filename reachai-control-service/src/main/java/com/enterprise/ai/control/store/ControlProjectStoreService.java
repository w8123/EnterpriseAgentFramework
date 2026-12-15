package com.enterprise.ai.control.store;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Project-isolated cross-session structured entity store ({@code ReachStore}),
 * supporting hierarchical namespaces, structured JSON values, TTL expiration,
 * metadata filtering, lexical retrieval, and optional vector hybrid search.
 */
@Service
public class ControlProjectStoreService {

    private static final Logger log = LoggerFactory.getLogger(ControlProjectStoreService.class);
    private static final Pattern PROJECT_CODE_PATTERN = Pattern.compile("[a-z0-9][a-z0-9_-]{0,95}");
    private static final Pattern SEGMENT_PATTERN = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.:-]{0,63}");
    private static final Pattern ITEM_KEY_PATTERN = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.:@-]{0,127}");
    private static final int MAX_NAMESPACE_DEPTH = 6;
    private static final int MAX_NAMESPACE_PATH_LENGTH = 255;
    private static final int MAX_VALUE_JSON_BYTES = 65_536;
    private static final int MAX_INDEX_TEXT_CHARS = 16_000;
    private static final int MAX_TTL_SECONDS = 31_536_000;
    private static final int MAX_SCAN_CANDIDATES = 500;

    private final ControlProjectEntityStoreMapper storeMapper;
    private final ObjectMapper objectMapper;
    private final ObjectMapper canonicalMapper;

    private final AtomicBoolean dbFallbackWarned = new AtomicBoolean(false);
    private final AtomicLong memoryIdSeq = new AtomicLong(1L);
    private final ConcurrentHashMap<String, ControlProjectEntityStoreEntity> memoryStore = new ConcurrentHashMap<>();

    @Autowired
    public ControlProjectStoreService(
            @Autowired(required = false) ControlProjectEntityStoreMapper storeMapper,
            ObjectMapper objectMapper) {
        this.storeMapper = storeMapper;
        this.objectMapper = objectMapper;
        this.canonicalMapper = objectMapper.copy().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
    }

    public record PutStoreItemCommand(
            Long projectId,
            String projectCode,
            Object namespace,
            String key,
            Map<String, Object> value,
            String indexText,
            List<Float> embedding,
            String embeddingModel,
            Integer ttlSeconds) {
    }

    public record SearchStoreCommand(
            String projectCode,
            Object namespacePrefix,
            String query,
            List<Float> queryEmbedding,
            Map<String, Object> filter,
            Integer limit) {
    }

    public record StoreItemView(
            String projectCode,
            List<String> namespace,
            String namespacePath,
            String key,
            Map<String, Object> value,
            String contentDigest,
            String embeddingModel,
            String expiresAt,
            String createdAt,
            String updatedAt) {
    }

    public record StoreGetView(
            boolean found,
            StoreItemView item) {
    }

    public record StoreDeleteView(
            boolean deleted,
            List<String> namespace,
            String namespacePath,
            String key) {
    }

    public record StoreSearchHit(
            List<String> namespace,
            String namespacePath,
            String key,
            Map<String, Object> value,
            double score,
            String matchType,
            String contentDigest,
            String expiresAt,
            String createdAt,
            String updatedAt) {
    }

    public record StoreNamespaceSummary(
            List<String> namespace,
            String namespacePath,
            long itemCount,
            String latestUpdatedAt) {
    }

    public StoreItemView putItem(PutStoreItemCommand command, String actor) {
        if (command == null) {
            throw badRequest("store put command is required");
        }
        String projectCode = normalizeProjectCode(command.projectCode());
        List<String> segments = normalizeNamespace(command.namespace(), false);
        String namespacePath = String.join("/", segments);
        String key = normalizeKey(command.key());
        if (command.value() == null) {
            throw badRequest("value must be a JSON object");
        }
        String valueJson = serializeCanonicalJson(command.value());
        if (valueJson.getBytes(StandardCharsets.UTF_8).length > MAX_VALUE_JSON_BYTES) {
            throw badRequest("store item value exceeds 64KB limit");
        }
        String indexText = resolveIndexText(command.indexText(), command.value());
        String embeddingJson = serializeEmbedding(command.embedding());
        String embeddingModel = StringUtils.hasText(command.embeddingModel())
                ? command.embeddingModel().trim() : null;
        if (embeddingModel != null && embeddingModel.length() > 128) {
            embeddingModel = embeddingModel.substring(0, 128);
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        LocalDateTime expiresAt = resolveExpiresAt(now, command.ttlSeconds());
        String digest = sha256Hex(valueJson);
        String actorId = StringUtils.hasText(actor) ? actor.trim() : "project-sdk";

        ControlProjectEntityStoreEntity saved = upsertEntity(
                command.projectId(),
                projectCode,
                namespacePath,
                key,
                valueJson,
                indexText,
                embeddingJson,
                embeddingModel,
                digest,
                expiresAt,
                actorId,
                now);
        return toItemView(saved);
    }

    public StoreGetView getItem(String rawProjectCode, Object rawNamespace, String rawKey) {
        String projectCode = normalizeProjectCode(rawProjectCode);
        List<String> segments = normalizeNamespace(rawNamespace, false);
        String namespacePath = String.join("/", segments);
        String key = normalizeKey(rawKey);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

        ControlProjectEntityStoreEntity entity = findEntity(projectCode, namespacePath, key);
        if (entity == null || isExpired(entity, now)) {
            return new StoreGetView(false, null);
        }
        return new StoreGetView(true, toItemView(entity));
    }

    public StoreDeleteView deleteItem(String rawProjectCode, Object rawNamespace, String rawKey) {
        String projectCode = normalizeProjectCode(rawProjectCode);
        List<String> segments = normalizeNamespace(rawNamespace, false);
        String namespacePath = String.join("/", segments);
        String key = normalizeKey(rawKey);
        boolean deleted = removeEntity(projectCode, namespacePath, key);
        return new StoreDeleteView(deleted, segments, namespacePath, key);
    }

    public List<StoreSearchHit> searchItems(SearchStoreCommand command) {
        if (command == null) {
            throw badRequest("store search command is required");
        }
        String projectCode = normalizeProjectCode(command.projectCode());
        List<String> prefixSegments = normalizeNamespace(command.namespacePrefix(), true);
        String prefixPath = prefixSegments.isEmpty() ? "" : String.join("/", prefixSegments);
        String query = command.query() == null ? "" : command.query().trim();
        if (query.length() > 2_000) {
            throw badRequest("query exceeds 2000 chars");
        }
        List<Float> queryEmbedding = command.queryEmbedding() == null ? List.of() : command.queryEmbedding();
        Map<String, Object> filter = command.filter() == null ? Map.of() : command.filter();
        int limit = command.limit() == null ? 10 : command.limit();
        if (limit < 1 || limit > 100) {
            throw badRequest("limit must be between 1 and 100");
        }

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        List<ControlProjectEntityStoreEntity> candidates = loadCandidates(projectCode, prefixPath, now);
        boolean hasQuery = !query.isEmpty();
        boolean hasVector = !queryEmbedding.isEmpty();
        Set<String> queryTokens = hasQuery ? tokenize(query) : Set.of();

        record ScoredCandidate(
                ControlProjectEntityStoreEntity entity,
                Map<String, Object> valueMap,
                double score,
                String matchType) {
        }

        List<ScoredCandidate> matched = new ArrayList<>();
        for (ControlProjectEntityStoreEntity candidate : candidates) {
            if (isExpired(candidate, now) || !matchesNamespacePrefix(candidate.getNamespacePath(), prefixPath)) {
                continue;
            }
            Map<String, Object> valueMap = parseValueJson(candidate.getValueJson());
            if (!filter.isEmpty() && !matchesFilter(valueMap, filter)) {
                continue;
            }
            if (!hasQuery && !hasVector) {
                matched.add(new ScoredCandidate(candidate, valueMap, 1.0, filter.isEmpty() ? "SCAN" : "FILTER"));
                continue;
            }
            double lexicalScore = 0.0;
            if (hasQuery) {
                String searchable = (candidate.getItemKey() == null ? "" : candidate.getItemKey())
                        + " "
                        + (candidate.getIndexText() == null ? "" : candidate.getIndexText());
                lexicalScore = computeLexicalScore(query, queryTokens, searchable);
            }
            Double cosine = null;
            if (hasVector && StringUtils.hasText(candidate.getEmbeddingJson())) {
                List<Float> itemVec = parseEmbeddingJson(candidate.getEmbeddingJson());
                if (itemVec.size() == queryEmbedding.size()) {
                    cosine = cosineSimilarity(queryEmbedding, itemVec);
                }
            }
            if (cosine != null && hasQuery) {
                double normCos = Math.max(0.0, cosine);
                if (lexicalScore <= 0.0 && normCos < 0.15) {
                    continue;
                }
                double hybrid = roundScore(0.7 * normCos + 0.3 * lexicalScore);
                matched.add(new ScoredCandidate(candidate, valueMap, hybrid,
                        lexicalScore > 0.0 ? "HYBRID" : "SEMANTIC"));
            } else if (cosine != null) {
                if (cosine <= 0.0) {
                    continue;
                }
                matched.add(new ScoredCandidate(candidate, valueMap, roundScore(cosine), "SEMANTIC"));
            } else if (hasQuery) {
                if (lexicalScore <= 0.0) {
                    continue;
                }
                matched.add(new ScoredCandidate(candidate, valueMap, roundScore(lexicalScore), "LEXICAL"));
            }
        }

        matched.sort((a, b) -> {
            int cmp = Double.compare(b.score(), a.score());
            if (cmp != 0) {
                return cmp;
            }
            LocalDateTime ua = a.entity().getUpdatedAt();
            LocalDateTime ub = b.entity().getUpdatedAt();
            if (ua == null && ub == null) return 0;
            if (ua == null) return 1;
            if (ub == null) return -1;
            return ub.compareTo(ua);
        });

        List<StoreSearchHit> hits = new ArrayList<>(Math.min(limit, matched.size()));
        for (int i = 0; i < Math.min(limit, matched.size()); i++) {
            ScoredCandidate sc = matched.get(i);
            ControlProjectEntityStoreEntity e = sc.entity();
            hits.add(new StoreSearchHit(
                    splitNamespacePath(e.getNamespacePath()),
                    e.getNamespacePath(),
                    e.getItemKey(),
                    sc.valueMap(),
                    sc.score(),
                    sc.matchType(),
                    e.getContentDigest(),
                    formatTime(e.getExpiresAt()),
                    formatTime(e.getCreatedAt()),
                    formatTime(e.getUpdatedAt())));
        }
        return hits;
    }

    public List<StoreNamespaceSummary> listNamespaces(String rawProjectCode,
                                                      Object rawPrefix,
                                                      Integer maxDepth,
                                                      Integer rawLimit) {
        String projectCode = normalizeProjectCode(rawProjectCode);
        List<String> prefixSegments = normalizeNamespace(rawPrefix, true);
        String prefixPath = prefixSegments.isEmpty() ? "" : String.join("/", prefixSegments);
        int depthCap = maxDepth == null ? MAX_NAMESPACE_DEPTH : maxDepth;
        if (depthCap < 1 || depthCap > MAX_NAMESPACE_DEPTH) {
            throw badRequest("maxDepth must be between 1 and " + MAX_NAMESPACE_DEPTH);
        }
        int limit = rawLimit == null ? 50 : rawLimit;
        if (limit < 1 || limit > 200) {
            throw badRequest("limit must be between 1 and 200");
        }

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        List<ControlProjectEntityStoreEntity> candidates = loadCandidates(projectCode, prefixPath, now);
        Map<String, long[]> counts = new LinkedHashMap<>();
        Map<String, LocalDateTime> latest = new LinkedHashMap<>();

        for (ControlProjectEntityStoreEntity e : candidates) {
            if (isExpired(e, now) || !matchesNamespacePrefix(e.getNamespacePath(), prefixPath)) {
                continue;
            }
            List<String> segs = splitNamespacePath(e.getNamespacePath());
            List<String> truncated = segs.size() > depthCap ? segs.subList(0, depthCap) : segs;
            String nsPath = String.join("/", truncated);
            counts.computeIfAbsent(nsPath, k -> new long[1])[0]++;
            LocalDateTime upd = e.getUpdatedAt();
            if (upd != null) {
                latest.merge(nsPath, upd, (oldVal, newVal) -> newVal.isAfter(oldVal) ? newVal : oldVal);
            }
        }

        return counts.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .limit(limit)
                .map(entry -> new StoreNamespaceSummary(
                        splitNamespacePath(entry.getKey()),
                        entry.getKey(),
                        entry.getValue()[0],
                        formatTime(latest.get(entry.getKey()))))
                .toList();
    }

    public static List<String> normalizeNamespace(Object rawNamespace, boolean allowEmpty) {
        if (rawNamespace == null) {
            if (allowEmpty) {
                return List.of();
            }
            throw badRequest("namespace is required");
        }
        List<String> rawParts = new ArrayList<>();
        if (rawNamespace instanceof String str) {
            String trimmed = str.trim();
            if (trimmed.startsWith("/")) {
                trimmed = trimmed.substring(1);
            }
            if (trimmed.endsWith("/")) {
                trimmed = trimmed.substring(0, trimmed.length() - 1);
            }
            if (trimmed.isEmpty()) {
                if (allowEmpty) {
                    return List.of();
                }
                throw badRequest("namespace must not be empty");
            }
            rawParts.addAll(Arrays.asList(trimmed.split("/", -1)));
        } else if (rawNamespace instanceof Collection<?> col) {
            if (col.isEmpty()) {
                if (allowEmpty) {
                    return List.of();
                }
                throw badRequest("namespace must not be empty");
            }
            for (Object elem : col) {
                if (!(elem instanceof String s)) {
                    throw badRequest("namespace segments must be strings");
                }
                rawParts.add(s);
            }
        } else {
            throw badRequest("namespace must be an array of strings or '/' path");
        }

        if (rawParts.size() > MAX_NAMESPACE_DEPTH) {
            throw badRequest("namespace depth cannot exceed " + MAX_NAMESPACE_DEPTH);
        }
        List<String> normalized = new ArrayList<>(rawParts.size());
        for (String part : rawParts) {
            String seg = part == null ? "" : part.trim();
            if (!SEGMENT_PATTERN.matcher(seg).matches() || seg.contains("..")) {
                throw badRequest("invalid namespace segment: " + seg);
            }
            normalized.add(seg);
        }
        String joined = String.join("/", normalized);
        if (joined.length() > MAX_NAMESPACE_PATH_LENGTH) {
            throw badRequest("namespace path exceeds " + MAX_NAMESPACE_PATH_LENGTH + " chars");
        }
        return List.copyOf(normalized);
    }

    private ControlProjectEntityStoreEntity upsertEntity(Long projectId,
                                                         String projectCode,
                                                         String namespacePath,
                                                         String key,
                                                         String valueJson,
                                                         String indexText,
                                                         String embeddingJson,
                                                         String embeddingModel,
                                                         String contentDigest,
                                                         LocalDateTime expiresAt,
                                                         String updatedBy,
                                                         LocalDateTime now) {
        if (storeMapper != null) {
            try {
                ControlProjectEntityStoreEntity existing = storeMapper.selectOne(
                        Wrappers.<ControlProjectEntityStoreEntity>lambdaQuery()
                                .eq(ControlProjectEntityStoreEntity::getProjectCode, projectCode)
                                .eq(ControlProjectEntityStoreEntity::getNamespacePath, namespacePath)
                                .eq(ControlProjectEntityStoreEntity::getItemKey, key)
                                .last("LIMIT 1"));
                if (existing == null) {
                    ControlProjectEntityStoreEntity created = new ControlProjectEntityStoreEntity();
                    created.setProjectId(projectId);
                    created.setProjectCode(projectCode);
                    created.setNamespacePath(namespacePath);
                    created.setItemKey(key);
                    created.setValueJson(valueJson);
                    created.setIndexText(indexText);
                    created.setEmbeddingJson(embeddingJson);
                    created.setEmbeddingModel(embeddingModel);
                    created.setContentDigest(contentDigest);
                    created.setExpiresAt(expiresAt);
                    created.setUpdatedBy(updatedBy);
                    created.setCreatedAt(now);
                    created.setUpdatedAt(now);
                    storeMapper.insert(created);
                    return created;
                }
                if (projectId != null) {
                    existing.setProjectId(projectId);
                }
                existing.setValueJson(valueJson);
                existing.setIndexText(indexText);
                existing.setEmbeddingJson(embeddingJson);
                existing.setEmbeddingModel(embeddingModel);
                existing.setContentDigest(contentDigest);
                existing.setExpiresAt(expiresAt);
                existing.setUpdatedBy(updatedBy);
                existing.setUpdatedAt(now);
                storeMapper.updateById(existing);
                return existing;
            } catch (DataAccessException ex) {
                warnDbFallbackOnce(ex);
            }
        }
        String memKey = memoryKey(projectCode, namespacePath, key);
        return memoryStore.compute(memKey, (k, existing) -> {
            ControlProjectEntityStoreEntity target = existing != null ? existing : new ControlProjectEntityStoreEntity();
            if (target.getId() == null) {
                target.setId(memoryIdSeq.getAndIncrement());
                target.setCreatedAt(now);
            }
            if (projectId != null) {
                target.setProjectId(projectId);
            }
            target.setProjectCode(projectCode);
            target.setNamespacePath(namespacePath);
            target.setItemKey(key);
            target.setValueJson(valueJson);
            target.setIndexText(indexText);
            target.setEmbeddingJson(embeddingJson);
            target.setEmbeddingModel(embeddingModel);
            target.setContentDigest(contentDigest);
            target.setExpiresAt(expiresAt);
            target.setUpdatedBy(updatedBy);
            target.setUpdatedAt(now);
            return target;
        });
    }

    private ControlProjectEntityStoreEntity findEntity(String projectCode, String namespacePath, String key) {
        if (storeMapper != null) {
            try {
                return storeMapper.selectOne(
                        Wrappers.<ControlProjectEntityStoreEntity>lambdaQuery()
                                .eq(ControlProjectEntityStoreEntity::getProjectCode, projectCode)
                                .eq(ControlProjectEntityStoreEntity::getNamespacePath, namespacePath)
                                .eq(ControlProjectEntityStoreEntity::getItemKey, key)
                                .last("LIMIT 1"));
            } catch (DataAccessException ex) {
                warnDbFallbackOnce(ex);
            }
        }
        return memoryStore.get(memoryKey(projectCode, namespacePath, key));
    }

    private boolean removeEntity(String projectCode, String namespacePath, String key) {
        if (storeMapper != null) {
            try {
                int removed = storeMapper.delete(
                        Wrappers.<ControlProjectEntityStoreEntity>lambdaQuery()
                                .eq(ControlProjectEntityStoreEntity::getProjectCode, projectCode)
                                .eq(ControlProjectEntityStoreEntity::getNamespacePath, namespacePath)
                                .eq(ControlProjectEntityStoreEntity::getItemKey, key));
                return removed > 0;
            } catch (DataAccessException ex) {
                warnDbFallbackOnce(ex);
            }
        }
        return memoryStore.remove(memoryKey(projectCode, namespacePath, key)) != null;
    }

    private List<ControlProjectEntityStoreEntity> loadCandidates(String projectCode,
                                                                 String prefixPath,
                                                                 LocalDateTime now) {
        if (storeMapper != null) {
            try {
                LambdaQueryWrapper<ControlProjectEntityStoreEntity> wrapper =
                        Wrappers.<ControlProjectEntityStoreEntity>lambdaQuery()
                                .eq(ControlProjectEntityStoreEntity::getProjectCode, projectCode)
                                .and(w -> w.isNull(ControlProjectEntityStoreEntity::getExpiresAt)
                                        .or()
                                        .gt(ControlProjectEntityStoreEntity::getExpiresAt, now))
                                .orderByDesc(ControlProjectEntityStoreEntity::getUpdatedAt)
                                .last("LIMIT " + MAX_SCAN_CANDIDATES);
                if (StringUtils.hasText(prefixPath)) {
                    wrapper.and(w -> w.eq(ControlProjectEntityStoreEntity::getNamespacePath, prefixPath)
                            .or()
                            .likeRight(ControlProjectEntityStoreEntity::getNamespacePath, prefixPath + "/"));
                }
                List<ControlProjectEntityStoreEntity> rows = storeMapper.selectList(wrapper);
                return rows == null ? List.of() : rows;
            } catch (DataAccessException ex) {
                warnDbFallbackOnce(ex);
            }
        }
        return memoryStore.values().stream()
                .filter(e -> projectCode.equals(e.getProjectCode()))
                .filter(e -> !isExpired(e, now))
                .filter(e -> matchesNamespacePrefix(e.getNamespacePath(), prefixPath))
                .sorted(Comparator.comparing(ControlProjectEntityStoreEntity::getUpdatedAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(MAX_SCAN_CANDIDATES)
                .toList();
    }

    private void warnDbFallbackOnce(DataAccessException ex) {
        if (dbFallbackWarned.compareAndSet(false, true)) {
            log.warn("control_project_entity_store unavailable; falling back to single-node memory store: {}",
                    ex.getMessage());
        }
    }

    private StoreItemView toItemView(ControlProjectEntityStoreEntity e) {
        return new StoreItemView(
                e.getProjectCode(),
                splitNamespacePath(e.getNamespacePath()),
                e.getNamespacePath(),
                e.getItemKey(),
                parseValueJson(e.getValueJson()),
                e.getContentDigest(),
                e.getEmbeddingModel(),
                formatTime(e.getExpiresAt()),
                formatTime(e.getCreatedAt()),
                formatTime(e.getUpdatedAt()));
    }

    private static boolean isExpired(ControlProjectEntityStoreEntity entity, LocalDateTime now) {
        return entity.getExpiresAt() != null && !entity.getExpiresAt().isAfter(now);
    }

    private static boolean matchesNamespacePrefix(String namespacePath, String prefixPath) {
        if (!StringUtils.hasText(prefixPath)) {
            return true;
        }
        if (namespacePath == null) {
            return false;
        }
        return namespacePath.equals(prefixPath) || namespacePath.startsWith(prefixPath + "/");
    }

    private static boolean matchesFilter(Map<String, Object> valueMap, Map<String, Object> filter) {
        for (Map.Entry<String, Object> entry : filter.entrySet()) {
            String path = entry.getKey();
            Object expected = entry.getValue();
            Object actual = resolvePath(valueMap, path);
            if (!valuesMatch(actual, expected)) {
                return false;
            }
        }
        return true;
    }

    private static Object resolvePath(Map<String, Object> root, String dottedPath) {
        if (root == null || !StringUtils.hasText(dottedPath)) {
            return null;
        }
        if (root.containsKey(dottedPath)) {
            return root.get(dottedPath);
        }
        String[] parts = dottedPath.split("\\.");
        Object current = root;
        for (String part : parts) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            current = map.get(part);
        }
        return current;
    }

    private static boolean valuesMatch(Object actual, Object expected) {
        if (expected == null) {
            return actual == null;
        }
        if (actual == null) {
            return false;
        }
        if (actual instanceof Number n1 && expected instanceof Number n2) {
            return Double.compare(n1.doubleValue(), n2.doubleValue()) == 0;
        }
        if (actual instanceof Collection<?> col && !(expected instanceof Collection<?>)) {
            return col.stream().anyMatch(item -> valuesMatch(item, expected));
        }
        return Objects.equals(actual, expected) || Objects.equals(String.valueOf(actual), String.valueOf(expected));
    }

    private static double computeLexicalScore(String query, Set<String> queryTokens, String searchable) {
        if (!StringUtils.hasText(searchable)) {
            return 0.0;
        }
        String normQuery = query.toLowerCase(Locale.ROOT);
        String normDoc = searchable.toLowerCase(Locale.ROOT);
        double exactBoost = normDoc.contains(normQuery) ? 0.45 : 0.0;
        if (queryTokens.isEmpty()) {
            return exactBoost;
        }
        Set<String> docTokens = tokenize(normDoc);
        if (docTokens.isEmpty()) {
            return exactBoost;
        }
        int hit = 0;
        for (String qt : queryTokens) {
            if (docTokens.contains(qt) || normDoc.contains(qt)) {
                hit++;
            }
        }
        if (hit == 0 && exactBoost == 0.0) {
            return 0.0;
        }
        double coverage = (double) hit / (double) queryTokens.size();
        return Math.min(1.0, exactBoost + 0.55 * coverage);
    }

    private static Set<String> tokenize(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        Set<String> tokens = new LinkedHashSet<>();
        StringBuilder asciiWord = new StringBuilder();
        List<Character> cjkRun = new ArrayList<>();
        for (int i = 0; i < lower.length(); i++) {
            char ch = lower.charAt(i);
            if (isCjk(ch)) {
                flushAscii(asciiWord, tokens);
                cjkRun.add(ch);
            } else if (Character.isLetterOrDigit(ch) || ch == '_' || ch == '-') {
                flushCjk(cjkRun, tokens);
                asciiWord.append(ch);
            } else {
                flushAscii(asciiWord, tokens);
                flushCjk(cjkRun, tokens);
            }
        }
        flushAscii(asciiWord, tokens);
        flushCjk(cjkRun, tokens);
        return tokens;
    }

    private static void flushAscii(StringBuilder word, Set<String> out) {
        if (!word.isEmpty()) {
            out.add(word.toString());
            word.setLength(0);
        }
    }

    private static void flushCjk(List<Character> run, Set<String> out) {
        if (run.isEmpty()) {
            return;
        }
        if (run.size() == 1) {
            out.add(String.valueOf(run.get(0)));
        } else {
            for (int i = 0; i < run.size() - 1; i++) {
                out.add("" + run.get(i) + run.get(i + 1));
            }
        }
        run.clear();
    }

    private static boolean isCjk(char ch) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(ch);
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_B;
    }

    private static double cosineSimilarity(List<Float> a, List<Float> b) {
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.size(); i++) {
            double va = a.get(i) == null ? 0.0 : a.get(i);
            double vb = b.get(i) == null ? 0.0 : b.get(i);
            dot += va * vb;
            normA += va * va;
            normB += vb * vb;
        }
        if (normA <= 0.0 || normB <= 0.0) {
            return 0.0;
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    private static double roundScore(double v) {
        return Math.round(v * 10_000.0) / 10_000.0;
    }

    private static String resolveIndexText(String explicitIndexText, Map<String, Object> value) {
        if (explicitIndexText != null) {
            String trimmed = explicitIndexText.trim();
            if (trimmed.length() > MAX_INDEX_TEXT_CHARS) {
                throw badRequest("indexText exceeds " + MAX_INDEX_TEXT_CHARS + " chars");
            }
            return trimmed;
        }
        StringBuilder sb = new StringBuilder();
        flattenLeaves("", value, sb);
        if (sb.length() > MAX_INDEX_TEXT_CHARS) {
            return sb.substring(0, MAX_INDEX_TEXT_CHARS);
        }
        return sb.toString().trim();
    }

    private static void flattenLeaves(String prefix, Object node, StringBuilder out) {
        if (node == null || out.length() >= MAX_INDEX_TEXT_CHARS) {
            return;
        }
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String k = entry.getKey() == null ? "" : String.valueOf(entry.getKey());
                String nextPrefix = prefix.isEmpty() ? k : prefix + "." + k;
                flattenLeaves(nextPrefix, entry.getValue(), out);
            }
        } else if (node instanceof Collection<?> col) {
            for (Object item : col) {
                flattenLeaves(prefix, item, out);
            }
        } else {
            if (!out.isEmpty()) {
                out.append(' ');
            }
            if (!prefix.isEmpty()) {
                out.append(prefix).append(':');
            }
            out.append(node);
        }
    }

    private static LocalDateTime resolveExpiresAt(LocalDateTime now, Integer ttlSeconds) {
        if (ttlSeconds == null) {
            return null;
        }
        if (ttlSeconds <= 0 || ttlSeconds > MAX_TTL_SECONDS) {
            throw badRequest("ttlSeconds must be between 1 and " + MAX_TTL_SECONDS);
        }
        return now.plusSeconds(ttlSeconds);
    }

    private String serializeCanonicalJson(Map<String, Object> value) {
        try {
            return canonicalMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw badRequest("failed to serialize store item JSON");
        }
    }

    private String serializeEmbedding(List<Float> embedding) {
        if (embedding == null || embedding.isEmpty()) {
            return null;
        }
        if (embedding.size() > 4096) {
            throw badRequest("embedding dimension exceeds 4096");
        }
        try {
            return objectMapper.writeValueAsString(embedding);
        } catch (Exception ex) {
            throw badRequest("failed to serialize store embedding");
        }
    }

    private Map<String, Object> parseValueJson(String raw) {
        if (!StringUtils.hasText(raw)) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(raw, new TypeReference<>() {
            });
            return parsed == null ? Map.of() : parsed;
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private List<Float> parseEmbeddingJson(String raw) {
        if (!StringUtils.hasText(raw)) {
            return List.of();
        }
        try {
            List<Float> parsed = objectMapper.readValue(raw, new TypeReference<>() {
            });
            return parsed == null ? List.of() : parsed;
        } catch (Exception ex) {
            return List.of();
        }
    }

    private static List<String> splitNamespacePath(String namespacePath) {
        if (!StringUtils.hasText(namespacePath)) {
            return List.of();
        }
        return List.of(namespacePath.split("/"));
    }

    private static String normalizeProjectCode(String raw) {
        String code = raw == null ? "" : raw.trim();
        if (!PROJECT_CODE_PATTERN.matcher(code).matches()) {
            throw badRequest("invalid projectCode");
        }
        return code;
    }

    private static String normalizeKey(String raw) {
        String key = raw == null ? "" : raw.trim();
        if (!ITEM_KEY_PATTERN.matcher(key).matches()) {
            throw badRequest("invalid store item key");
        }
        return key;
    }

    private static String memoryKey(String projectCode, String namespacePath, String key) {
        return projectCode + "|" + namespacePath + "|" + key;
    }

    private static String sha256Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String formatTime(LocalDateTime time) {
        return time == null ? null : time.atOffset(ZoneOffset.UTC).toInstant().toString();
    }

    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }
}
