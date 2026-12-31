package com.enterprise.ai.capability.catalog.httpapi;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectMapper;
import com.enterprise.ai.common.capability.HttpApiRequestPolicy;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Capability-owned API catalog and current-source acceptance boundary. */
@Service
@RequiredArgsConstructor
public class HttpApiCatalogService {
    // The aggregate asset status is maintained under the asset lock. Inventory freshness is
    // intentionally separate: it can change without rewriting every asset in a project.
    private String unconfirmedSourceSql = sourcePredicate(null);

    @org.springframework.beans.factory.annotation.Autowired
    void setDatabaseDialect(org.apache.ibatis.session.SqlSessionFactory sessions) {
        unconfirmedSourceSql = sourcePredicate(sessions.getConfiguration().getDatabaseId());
    }

    static String sourcePredicate(String databaseId) {
        String fingerprint = "dm".equals(databaseId)
                ? "LOWER(DBMS_CRYPTO.HASH(b.source_contract_json, 4))"
                : "SHA2(b.source_contract_json, 256)";
        return "EXISTS (SELECT 1 FROM capability_http_api_source_binding b "
            + "LEFT JOIN capability_http_api_inventory_state i ON i.project_id = b.project_id "
            + "AND i.project_code = b.project_code AND i.environment = b.environment "
            + "AND i.source_kind = b.source_kind "
            + "LEFT JOIN capability_http_api_inventory_member m ON m.binding_id = b.id "
            + "LEFT JOIN capability_scan_project p ON p.id = b.project_id "
            + "WHERE b.asset_id = capability_http_api_asset.id AND b.status <> 'REMOVED' "
                + "AND (b.source_kind IS NULL OR b.source_kind NOT IN ('STARTER_MVC','OPENAPI_SCAN','MANUAL') "
                + "OR b.source_key IS NULL OR TRIM(b.source_key) = '' OR LOWER(TRIM(b.source_key)) LIKE 'market:%' "
                + "OR LOWER(capability_http_api_asset.qualified_name) LIKE 'http-api:%:%:market:%' "
                + "OR i.id IS NULL OR i.supported IS NULL OR i.supported <> 1 "
            + "OR m.id IS NULL OR i.inventory_token <> m.inventory_token "
            + "OR (b.source_kind = 'OPENAPI_SCAN' "
            + "AND (p.id IS NULL OR LOWER(p.status) = 'failed')) "
            + "OR b.source_contract_json IS NULL OR TRIM(b.source_contract_json) = '' "
            + "OR JSON_VALID(b.source_contract_json) = 0 "
            + "OR " + fingerprint + " <> b.source_contract_hash "
            + "OR CASE WHEN JSON_VALID(b.source_contract_json) = 1 "
            + "THEN JSON_TYPE(b.source_contract_json) <> 'OBJECT' ELSE FALSE END))";
    }

    private final HttpApiAssetMapper assets;
    private final HttpApiSourceBindingMapper bindings;
    private final HttpApiInventoryStateMapper inventories;
    private final HttpApiInventoryMemberMapper members;
    private final HttpApiAcceptanceMapper acceptances;
    private final ScanProjectMapper projects;
    private final ObjectMapper json;
    private final HttpApiContractCanonicalizer contracts;
    private HttpApiSemanticHintReader semanticHints;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSemanticHints(HttpApiSemanticHintReader semanticHints) {
        this.semanticHints = semanticHints;
    }

    public ApiPage list(long projectId, String environment, String keyword, String method,
                        String sourceStatus, int current, int size) {
        if (projectId <= 0) throw new IllegalArgumentException("projectId must be positive");
        int page = Math.max(1, current);
        int pageSize = Math.min(100, Math.max(1, size));
        var query = Wrappers.<HttpApiAssetEntity>lambdaQuery()
                .eq(HttpApiAssetEntity::getProjectId, projectId)
                .eq(StringUtils.hasText(environment), HttpApiAssetEntity::getEnvironment, trim(environment))
                .eq(StringUtils.hasText(method), HttpApiAssetEntity::getHttpMethod, upper(method));
        String term = trim(keyword).toLowerCase(java.util.Locale.ROOT);
        if (!term.isEmpty()) {
            String escaped = term.replace("!", "!!").replace("%", "!%").replace("_", "!_");
            query.apply("LOWER(CONCAT(http_method, ' ', route_template, ' ', qualified_name)) "
                    + "LIKE {0} ESCAPE '!'", "%" + escaped + "%");
        }
        String requestedStatus = upper(sourceStatus);
        if (!requestedStatus.isEmpty()) {
            if ("SOURCE_UNCONFIRMED".equals(requestedStatus)) {
                query.in(HttpApiAssetEntity::getStatus, HttpApiAssetStatus.DISCOVERED.name(),
                        HttpApiAssetStatus.ACCEPTED.name(), HttpApiAssetStatus.CONTRACT_DRIFT.name())
                        .apply(unconfirmedSourceSql);
            } else {
                query.eq(HttpApiAssetEntity::getStatus, requestedStatus);
                if (!"SOURCE_MISSING".equals(requestedStatus) && !"CONFLICT".equals(requestedStatus)) {
                    query.apply("NOT " + unconfirmedSourceSql);
                }
            }
        }
        long total = assets.selectCount(query);
        long offset = (long) (page - 1) * pageSize;
        List<HttpApiAssetEntity> rows = total <= offset ? List.of() : assets.selectList(query
                .orderByDesc(HttpApiAssetEntity::getUpdatedAt)
                .orderByDesc(HttpApiAssetEntity::getId)
                .last("LIMIT " + pageSize + " OFFSET " + offset));
        List<ApiSummary> records = new ArrayList<>(rows.size());
        CatalogFacts facts = readFacts(rows);
        for (HttpApiAssetEntity row : rows) records.add(detail(row, facts).summary());
        return new ApiPage(records, total, page, pageSize,
                (total + pageSize - 1) / pageSize);
    }

    public ApiDetail detail(long id) {
        HttpApiAssetEntity asset = assets.selectById(id);
        return asset == null ? null : detail(asset);
    }

    public ApiDetail detailByQualifiedName(String qualifiedName) {
        if (!StringUtils.hasText(qualifiedName)) return null;
        String target = qualifiedName.trim();
        HttpApiAssetEntity asset = assets.selectOne(Wrappers.<HttpApiAssetEntity>lambdaQuery()
                .eq(HttpApiAssetEntity::getQualifiedName, target));
        return asset == null || !Objects.equals(target, asset.getQualifiedName()) ? null : detail(asset);
    }

    public com.enterprise.ai.common.capability.HttpApiConsoleContracts.McpContractView mcpContract(String qualifiedName) {
        ApiDetail detail = detailByQualifiedName(qualifiedName);
        if (detail == null) return null;
        ApiSummary summary = detail.summary();
        HttpApiSemanticHintReader.Hints hints = semanticHints == null
                ? HttpApiSemanticHintReader.Hints.EMPTY
                : semanticHints.read(summary.projectId(), summary.projectCode(), summary.qualifiedName());
        return mcpContract(detail, hints);
    }

    public Map<String, com.enterprise.ai.common.capability.HttpApiConsoleContracts.McpContractView> mcpContracts(
            long projectId, String projectCode, List<String> names) {
        if (names.isEmpty()) return Map.of();
        var rows = assets.selectList(Wrappers.<HttpApiAssetEntity>lambdaQuery()
                .eq(HttpApiAssetEntity::getProjectId, projectId).eq(HttpApiAssetEntity::getProjectCode, projectCode)
                .in(HttpApiAssetEntity::getQualifiedName, names));
        var hints = semanticHints == null ? Map.<String,HttpApiSemanticHintReader.Hints>of()
                : semanticHints.readBatch(projectId, projectCode, names);
        return details(rows).values().stream().filter(d -> names.contains(d.summary().qualifiedName())
                        && projectCode.equals(d.summary().projectCode()))
                .collect(Collectors.toMap(d -> d.summary().qualifiedName(), d -> mcpContract(d,
                        hints.getOrDefault(d.summary().qualifiedName(), HttpApiSemanticHintReader.Hints.EMPTY))));
    }

    private com.enterprise.ai.common.capability.HttpApiConsoleContracts.McpContractView mcpContract(
            ApiDetail detail, HttpApiSemanticHintReader.Hints hints) {
        ApiSummary summary = detail.summary();
        String mcpUnsupported = com.enterprise.ai.common.capability.HttpApiRequestPolicy.unsupportedReason(detail.acceptedContract());
        boolean starterMvcActive = hasConfirmedStarterMvcSource(detail);
        return new com.enterprise.ai.common.capability.HttpApiConsoleContracts.McpContractView(
                com.enterprise.ai.common.capability.HttpApiConsoleContracts.VERSION,
                summary.id(), summary.qualifiedName(), summary.projectId(), summary.projectCode(),
                summary.environment(), summary.httpMethod(), summary.routeTemplate(),
                summary.sourceConfirmed(), summary.sourceStatus(), summary.sourceReason(),
                summary.candidateContractHash(), summary.acceptedContractHash(), summary.sourceSetRevision(),
                detail.acceptedContract(), mcpUnsupported == null, mcpUnsupported,
                starterMvcActive, hints.domainName(), hints.summary(), hints.parameterDescriptions());
    }

    public com.enterprise.ai.common.capability.HttpApiConsoleContracts.McpExecutionContext mcpExecutionContext(
            String qualifiedName, String expectedProjectCode) {
        if (!StringUtils.hasText(expectedProjectCode)) return null;
        ApiDetail detail = detailByQualifiedName(qualifiedName);
        if (detail == null) return null;
        ApiSummary summary = detail.summary();
        if (!Objects.equals(summary.projectCode(), expectedProjectCode.trim())) return null;
        String firstUnsupported = com.enterprise.ai.common.capability.HttpApiFirstCallPolicy.unsupportedReason(detail.acceptedContract());
        String consoleUnsupported = HttpApiRequestPolicy.unsupportedReason(detail.acceptedContract());
        var owner = new com.enterprise.ai.common.capability.HttpApiConsoleContracts.ExecutionContext(
                com.enterprise.ai.common.capability.HttpApiConsoleContracts.VERSION,
                summary.id(), summary.qualifiedName(), summary.projectId(), summary.projectCode(),
                summary.environment(), summary.httpMethod(), summary.routeTemplate(),
                summary.sourceConfirmed(), summary.sourceStatus(), summary.sourceReason(),
                summary.candidateContractHash(), summary.acceptedContractHash(), summary.sourceSetRevision(),
                detail.acceptedContract(), firstUnsupported == null, firstUnsupported,
                consoleUnsupported == null, consoleUnsupported);
        return new com.enterprise.ai.common.capability.HttpApiConsoleContracts.McpExecutionContext(
                owner, hasConfirmedStarterMvcSource(detail));
    }

    /** Only Starter MVC operations have a direct invocation route through Capability. */
    public List<ApiDetail> readyStarterTools(ScanProjectEntity project) {
        String environment = ScanProjectEntity.normalizeEnvironment(project.getEnvironment());
        var rows = assets.selectList(Wrappers.<HttpApiAssetEntity>lambdaQuery()
                .eq(HttpApiAssetEntity::getProjectId, project.getId())
                .eq(HttpApiAssetEntity::getProjectCode, project.getProjectCode())
                .eq(HttpApiAssetEntity::getEnvironment, environment)
                .isNotNull(HttpApiAssetEntity::getAcceptedContractHash)
                .apply("EXISTS (SELECT 1 FROM capability_http_api_source_binding src "
                        + "WHERE src.asset_id = capability_http_api_asset.id "
                        + "AND src.source_kind = 'STARTER_MVC' AND src.status <> 'REMOVED')")
                .orderByAsc(HttpApiAssetEntity::getId));
        var byId = details(rows);
        return rows.stream().map(row -> byId.get(row.getId()))
                .filter(HttpApiCatalogService::hasCurrentAcceptance)
                .filter(HttpApiCatalogService::hasConfirmedStarterMvcSource)
                .filter(api -> HttpApiRequestPolicy.unsupportedReason(api.acceptedContract()) == null)
                .toList();
    }

    public static boolean hasCurrentAcceptance(ApiDetail detail) {
        return detail != null && detail.summary().sourceConfirmed()
                && "ACCEPTED".equals(detail.summary().sourceStatus())
                && detail.acceptedContract() != null
                && Objects.equals(detail.summary().acceptedContractHash(), detail.summary().candidateContractHash());
    }

    public static boolean hasConfirmedStarterMvcSource(ApiDetail detail) {
        return detail != null && detail.summary().sourceConfirmed() && detail.sources().stream()
                .anyMatch(source -> HttpApiSourceKind.STARTER_MVC.name().equals(source.sourceKind())
                        && !"REMOVED".equals(source.status())
                        && source.confirmedInLatestInventory());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BatchAcceptResult batchAccept(long projectId, BatchAcceptRequest request, String actor) {
        if (projectId <= 0 || !StringUtils.hasText(actor) || actor.length() > 128) {
            throw new IllegalArgumentException("projectId and actor are required");
        }
        BatchAcceptRequest spec = request == null
                ? new BatchAcceptRequest(null, null, null, null, null, null) : request;
        if (spec.apiIds() != null && (spec.apiIds().isEmpty() || spec.apiIds().size() > 2000
                || spec.apiIds().stream().anyMatch(id -> id == null || id <= 0))) {
            throw new IllegalArgumentException("apiIds must contain 1..2000 positive ids");
        }
        int maxItems = spec.limit() == null ? 500 : Math.min(2000, Math.max(1, spec.limit()));
        boolean explicitIds = spec.apiIds() != null;
        boolean readOnlyOnly = !explicitIds || !Boolean.FALSE.equals(spec.readOnlyOnly());

        projects.lockCapabilityChanges(projectId);
        ScanProjectEntity project = projects.selectById(projectId);
        if (project == null) {
            return null;
        }
        var query = Wrappers.<HttpApiAssetEntity>lambdaQuery()
                .eq(HttpApiAssetEntity::getProjectId, projectId)
                .eq(StringUtils.hasText(spec.environment()), HttpApiAssetEntity::getEnvironment, trim(spec.environment()))
                .eq(StringUtils.hasText(spec.method()), HttpApiAssetEntity::getHttpMethod, upper(spec.method()));
        if (explicitIds) {
            query.in(HttpApiAssetEntity::getId, spec.apiIds().stream().distinct().toList());
        }
        String term = trim(spec.keyword()).toLowerCase(java.util.Locale.ROOT);
        if (!term.isEmpty()) {
            String escaped = term.replace("!", "!!").replace("%", "!%").replace("_", "!_");
            query.apply("LOWER(CONCAT(http_method, ' ', route_template, ' ', qualified_name)) "
                    + "LIKE {0} ESCAPE '!'", "%" + escaped + "%");
        }
        List<HttpApiAssetEntity> candidates = assets.selectList(query
                .orderByAsc(HttpApiAssetEntity::getId)
                .last("LIMIT " + maxItems));
        if (candidates.isEmpty()) {
            return new BatchAcceptResult(projectId, project.getProjectCode(), 0, 0, 0, 0, 0, readOnlyOnly, List.of(), List.of());
        }

        int scanned = 0;
        int acceptedCount = 0;
        int alreadyAccepted = 0;
        int skippedUnconfirmed = 0;
        int skippedWriteProtected = 0;
        List<Long> acceptedIds = new ArrayList<>();
        List<String> acceptedNames = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now().withNano(0);

        for (int offset = 0; offset < candidates.size(); offset += 200) {
            List<HttpApiAssetEntity> chunk = candidates.subList(offset, Math.min(candidates.size(), offset + 200));
            CatalogFacts facts = readFacts(chunk);
            for (HttpApiAssetEntity row : chunk) {
                scanned++;
                ApiDetail observed = detail(row, facts);
                ApiSummary summary = observed.summary();
                if (!summary.sourceConfirmed() || observed.contract() == null
                        || !StringUtils.hasText(summary.candidateContractHash())) {
                    skippedUnconfirmed++;
                    continue;
                }
                String sideEffect = observed.contract().path("sideEffect").asText("");
                if (HttpApiImportRisk.REVIEW.equals(sideEffect) || readOnlyOnly && !Set.of("NONE", "READ_ONLY").contains(sideEffect)) {
                    skippedWriteProtected++;
                    continue;
                }
                if ("ACCEPTED".equals(summary.sourceStatus())
                        && Objects.equals(row.getAcceptedContractHash(), summary.candidateContractHash())) {
                    alreadyAccepted++;
                    continue;
                }
                HttpApiAssetEntity locked = assets.selectByIdForUpdate(row.getId());
                if (locked == null || !Objects.equals(projectId, locked.getProjectId())) {
                    skippedUnconfirmed++;
                    continue;
                }
                ApiDetail rechecked = detail(locked);
                if (!rechecked.summary().sourceConfirmed() || rechecked.contract() == null
                        || !StringUtils.hasText(rechecked.summary().candidateContractHash())) {
                    skippedUnconfirmed++;
                    continue;
                }
                String currentEffect = rechecked.contract().path("sideEffect").asText("");
                if (HttpApiImportRisk.REVIEW.equals(currentEffect) || readOnlyOnly && !Set.of("NONE", "READ_ONLY").contains(currentEffect)) {
                    skippedWriteProtected++;
                    continue;
                }
                String candidateHash = rechecked.summary().candidateContractHash();
                if (Objects.equals(locked.getAcceptedContractHash(), candidateHash)
                        && HttpApiAssetStatus.ACCEPTED.name().equals(locked.getStatus())) {
                    alreadyAccepted++;
                    continue;
                }
                HttpApiAcceptanceEntity acceptance = new HttpApiAcceptanceEntity();
                acceptance.setAssetId(locked.getId());
                acceptance.setSourceSetRevision(rechecked.summary().sourceSetRevision());
                acceptance.setBeforeContractHash(locked.getAcceptedContractHash());
                acceptance.setAcceptedContractHash(candidateHash);
                acceptance.setAcceptedBy(actor.trim());
                acceptance.setAcceptedAt(now);
                acceptances.insert(acceptance);

                locked.setAcceptedContractHash(candidateHash);
                locked.setAcceptedContractJson(activeSourceContractJson(locked.getId(), candidateHash));
                locked.setStatus(HttpApiAssetStatus.ACCEPTED.name());
                locked.setUpdatedAt(now);
                assets.updateById(locked);
                acceptedCount++;
                acceptedIds.add(locked.getId());
                acceptedNames.add(locked.getQualifiedName());
            }
        }
        return new BatchAcceptResult(projectId, project.getProjectCode(), scanned, acceptedCount,
                alreadyAccepted, skippedUnconfirmed, skippedWriteProtected, readOnlyOnly,
                List.copyOf(acceptedIds), List.copyOf(acceptedNames));
    }

    public ApiIdentity identity(long id) {
        HttpApiAssetEntity asset = assets.selectOne(Wrappers.<HttpApiAssetEntity>lambdaQuery()
                .select(HttpApiAssetEntity::getId, HttpApiAssetEntity::getProjectId, HttpApiAssetEntity::getProjectCode,
                        HttpApiAssetEntity::getQualifiedName, HttpApiAssetEntity::getEnvironment)
                .eq(HttpApiAssetEntity::getId, id));
        if (asset == null || asset.getProjectId() == null) return null;
        var project = projects.selectOne(Wrappers.<ScanProjectEntity>lambdaQuery()
                .select(ScanProjectEntity::getId, ScanProjectEntity::getProjectCode)
                .eq(ScanProjectEntity::getId, asset.getProjectId()));
        // Compare in Java: a case-insensitive database collation must not attest a stale
        // project code that differs from the canonical scope used by Control authorization.
        return project == null || !Objects.equals(project.getProjectCode(), asset.getProjectCode()) ? null
                : new ApiIdentity(asset.getId(), project.getId(), project.getProjectCode(),
                    asset.getQualifiedName(), asset.getEnvironment());
    }

    /** Shared typed owner facts for graph/semantic reads; callers supply rows from the owner table. */
    public Map<Long, ApiDetail> details(List<HttpApiAssetEntity> ownerRows) {
        CatalogFacts facts = readFacts(ownerRows);
        Map<Long, ApiDetail> result = new HashMap<>();
        for (HttpApiAssetEntity row : ownerRows) result.put(row.getId(), detail(row, facts));
        return Map.copyOf(result);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ApiDetail accept(long id, String expectedSourceSetRevision, String actor) {
        if (!StringUtils.hasText(actor) || actor.length() > 128
                || !StringUtils.hasText(expectedSourceSetRevision)
                || !expectedSourceSetRevision.matches("[a-f0-9]{64}")) {
            throw new IllegalArgumentException("actor and observed source revision are required");
        }
        HttpApiAssetEntity snapshot = assets.selectById(id);
        if (snapshot == null) return null;
        // Scanner and Starter write paths already serialize on the project before locking assets.
        projects.lockCapabilityChanges(snapshot.getProjectId());
        HttpApiAssetEntity locked = assets.selectByIdForUpdate(id);
        if (locked == null || !Objects.equals(snapshot.getProjectId(), locked.getProjectId())) {
            throw new Conflict("HTTP_API_PROJECT_CHANGED", "API 所属项目已变化，请刷新后重试");
        }
        ApiDetail observed = detail(locked);
        if (!expectedSourceSetRevision.equals(observed.summary().sourceSetRevision())) {
            throw new Conflict("HTTP_API_SOURCE_REVISION_CHANGED", "API 来源已变化，请刷新后比较当前契约");
        }
        if (!observed.summary().sourceConfirmed() || observed.contract() == null
                || !StringUtils.hasText(observed.summary().candidateContractHash())) {
            throw new Conflict("HTTP_API_SOURCE_UNCONFIRMED", observed.summary().sourceReason());
        }
        if (HttpApiImportRisk.REVIEW.equals(observed.contract().path("sideEffect").asText())) {
            throw new Conflict("HTTP_API_SIDE_EFFECT_REVIEW_REQUIRED", "请先在来源核实操作性质并重新同步或导入，再接纳该接口");
        }
        HttpApiAcceptanceEntity latest = latestAcceptance(id);
        if (!Objects.equals(locked.getAcceptedContractHash(), observed.summary().candidateContractHash())
                || latest == null || !expectedSourceSetRevision.equals(latest.getSourceSetRevision())) {
            HttpApiAcceptanceEntity accepted = new HttpApiAcceptanceEntity();
            accepted.setAssetId(id);
            accepted.setSourceSetRevision(expectedSourceSetRevision);
            accepted.setBeforeContractHash(locked.getAcceptedContractHash());
            accepted.setAcceptedContractHash(observed.summary().candidateContractHash());
            accepted.setAcceptedBy(actor.trim());
            accepted.setAcceptedAt(LocalDateTime.now().withNano(0));
            acceptances.insert(accepted);
            locked.setAcceptedContractHash(observed.summary().candidateContractHash());
            // Preserve the exact canonical bytes whose digest was accepted. JsonNode.toString()
            // is not itself the scanner's hash material and may reorder/normalize numbers.
            locked.setAcceptedContractJson(activeSourceContractJson(locked.getId(), observed.summary().candidateContractHash()));
            locked.setStatus(HttpApiAssetStatus.ACCEPTED.name());
            locked.setUpdatedAt(accepted.getAcceptedAt());
            assets.updateById(locked);
        }
        return detail(id);
    }

    private ApiDetail detail(HttpApiAssetEntity asset) {
        return detail(asset, readFacts(List.of(asset)));
    }

    /** Request-local owner facts. Execution/acceptance still re-read immediately at their boundary. */
    private CatalogFacts readFacts(List<HttpApiAssetEntity> rows) {
        if (rows.isEmpty()) return new CatalogFacts(Map.of(), Map.of(), Map.of(), Map.of(), Map.of());
        List<Long> assetIds = rows.stream().map(HttpApiAssetEntity::getId).distinct().toList();
        List<Long> projectIds = rows.stream().map(HttpApiAssetEntity::getProjectId).distinct().toList();
        List<HttpApiSourceBindingEntity> sourceRows = bindings.selectList(Wrappers.<HttpApiSourceBindingEntity>lambdaQuery()
                .in(HttpApiSourceBindingEntity::getAssetId, assetIds).orderByAsc(HttpApiSourceBindingEntity::getId));
        Map<Long, ScanProjectEntity> projectRows = projects.selectBatchIds(projectIds).stream()
                .collect(Collectors.toMap(ScanProjectEntity::getId, Function.identity()));
        List<HttpApiSourceBindingEntity> active = sourceRows.stream()
                .filter(row -> !HttpApiSourceBindingStatus.REMOVED.name().equals(row.getStatus())).toList();
        Map<InventoryScope, HttpApiInventoryStateEntity> inventoryRows = active.isEmpty() ? Map.of()
                : inventories.selectList(Wrappers.<HttpApiInventoryStateEntity>lambdaQuery()
                        .in(HttpApiInventoryStateEntity::getProjectId, projectIds)
                        .in(HttpApiInventoryStateEntity::getEnvironment,
                                active.stream().map(HttpApiSourceBindingEntity::getEnvironment).distinct().toList())
                        .in(HttpApiInventoryStateEntity::getSourceKind,
                                active.stream().map(HttpApiSourceBindingEntity::getSourceKind).distinct().toList()))
                        .stream().collect(Collectors.toMap(InventoryScope::of, Function.identity()));
        Map<Long, HttpApiInventoryMemberEntity> memberRows = active.isEmpty() ? Map.of()
                : members.selectList(Wrappers.<HttpApiInventoryMemberEntity>lambdaQuery()
                        .in(HttpApiInventoryMemberEntity::getBindingId,
                                active.stream().map(HttpApiSourceBindingEntity::getId).toList()))
                        .stream().collect(Collectors.toMap(HttpApiInventoryMemberEntity::getBindingId, Function.identity()));
        Map<Long, HttpApiAcceptanceEntity> latest = acceptances.selectLatestByAssetIds(assetIds).stream()
                .collect(Collectors.toMap(HttpApiAcceptanceEntity::getAssetId, Function.identity()));
        return new CatalogFacts(sourceRows.stream().collect(Collectors.groupingBy(HttpApiSourceBindingEntity::getAssetId)),
                projectRows, inventoryRows, memberRows, latest);
    }

    private ApiDetail detail(HttpApiAssetEntity asset, CatalogFacts facts) {
        List<HttpApiSourceBindingEntity> sourceRows = facts.sources().getOrDefault(asset.getId(), List.of());
        ScanProjectEntity project = facts.projects().get(asset.getProjectId());
        List<SourceView> sources = new ArrayList<>();
        List<HttpApiSourceBindingEntity> active = new ArrayList<>();
        Set<String> hashes = new LinkedHashSet<>();
        // A source pin describes current semantic facts, not the UUID of the latest observation.
        // Structured hash material also avoids ambiguity in source keys containing ':' or '|'.
        var revisionMaterial = json.createObjectNode().put("format", "http-source-facts-v2")
                .put("assetId", asset.getId()).put("projectId", asset.getProjectId())
                .put("projectCode", asset.getProjectCode()).put("environment", asset.getEnvironment())
                .put("qualifiedName", asset.getQualifiedName()).put("identityHash", asset.getIdentityHash())
                .put("httpMethod", asset.getHttpMethod()).put("routeTemplate", asset.getRouteTemplate());
        var revisionSources = revisionMaterial.putArray("activeSources");
        String reason = null;
        JsonNode firstContract = null;
        for (HttpApiSourceBindingEntity binding : sourceRows) {
            JsonNode sourceContract = contracts.readStoredContract(asset, binding.getSourceContractHash(),
                    binding.getSourceContractJson());
            if (HttpApiSourceBindingStatus.REMOVED.name().equals(binding.getStatus())) {
                sources.add(source(binding, false, "来源已移除", null, null, sourceContract));
                continue;
            }
            if (active.isEmpty()) firstContract = sourceContract;
            active.add(binding);
            hashes.add(binding.getSourceContractHash());
            HttpApiInventoryStateEntity inventory = facts.inventories().get(InventoryScope.of(binding));
            HttpApiInventoryMemberEntity member = facts.members().get(binding.getId());
            boolean scanFailed = isScan(binding.getSourceKind()) && (project == null
                    || "failed".equalsIgnoreCase(project.getStatus()));
            boolean confirmed = !scanFailed && inventory != null && Boolean.TRUE.equals(inventory.getSupported())
                    && member != null && Objects.equals(inventory.getInventoryToken(), member.getInventoryToken());
            String sourceReason = confirmed ? null : scanFailed ? "最近一次扫描失败，请重新扫描项目"
                    : inventory == null ? "来源尚未经过当前清单确认，请重新扫描或同步"
                    : StringUtils.hasText(inventory.getReason()) ? inventory.getReason()
                    : "本次清单未确认该 API，请重新扫描或同步";
            if (!HttpApiSourceKind.supported(binding.getSourceKind()) || !HttpApiSourceKind.validKey(binding.getSourceKey())) {
                confirmed = false;
                sourceReason = "来源类型或标识不受支持";
            }
            if (sourceContract == null) {
                confirmed = false;
                sourceReason = "来源契约缺失、损坏或与指纹不一致，请重新扫描或同步";
            }
            if (reason == null && sourceReason != null) reason = sourceReason;
            sources.add(source(binding, confirmed, sourceReason, inventory, member, sourceContract));
            revisionSources.addObject().put("bindingId", binding.getId()).put("assetId", binding.getAssetId())
                    .put("projectId", binding.getProjectId()).put("projectCode", binding.getProjectCode())
                    .put("environment", binding.getEnvironment()).put("sourceKind", binding.getSourceKind())
                    .put("sourceKey", binding.getSourceKey()).put("sourceLocation", binding.getSourceLocation())
                    .put("contractHash", binding.getSourceContractHash()).put("confirmed", confirmed)
                    // Starter revisions are sync IDs, independent of the operation contract.
                    .put("sourceRevision", HttpApiSourceKind.STARTER_MVC.name().equals(binding.getSourceKind())
                            ? null : binding.getSourceRevision());
        }
        boolean comparable = !active.isEmpty() && hashes.size() == 1;
        if (active.isEmpty()) reason = "当前没有活动来源，请重新扫描或同步";
        else if (hashes.size() > 1) reason = "活动来源契约不一致，请先处理来源冲突";
        boolean confirmed = comparable && reason == null;
        String candidateHash = comparable ? active.get(0).getSourceContractHash() : null;
        JsonNode contract = comparable ? firstContract : null;
        if (comparable && contract == null) {
            confirmed = false;
            reason = "来源契约无法读取，请重新扫描或同步";
        }
        String sourceStatus = active.isEmpty() ? "SOURCE_MISSING"
                : hashes.size() > 1 ? "CONFLICT"
                : !confirmed ? "SOURCE_UNCONFIRMED"
                : !StringUtils.hasText(asset.getAcceptedContractHash()) ? "DISCOVERED"
                : Objects.equals(asset.getAcceptedContractHash(), candidateHash) ? "ACCEPTED" : "CONTRACT_DRIFT";
        HttpApiAcceptanceEntity latest = facts.acceptances().get(asset.getId());
        ApiSummary summary = new ApiSummary(asset.getId(), asset.getQualifiedName(), asset.getProjectId(),
                asset.getProjectCode(), asset.getEnvironment(), asset.getHttpMethod(), asset.getRouteTemplate(),
                sourceStatus, confirmed, reason, candidateHash, asset.getAcceptedContractHash(),
                digest(revisionMaterial.toString()), active.size(),
                sources.stream().filter(item -> !"REMOVED".equals(item.status()))
                        .map(SourceView::sourceKind).distinct().toList(),
                latest == null ? null : latest.getAcceptedBy(), latest == null ? null : latest.getAcceptedAt());
        JsonNode acceptedContract = null;
        if (StringUtils.hasText(asset.getAcceptedContractHash())) {
            acceptedContract = contracts.readStoredContract(asset,
                    asset.getAcceptedContractHash(), asset.getAcceptedContractJson());
            if (acceptedContract == null) throw new IllegalStateException("API 接纳契约损坏或与所属资产身份不一致");
        }
        return new ApiDetail(summary, contract, acceptedContract, List.copyOf(sources));
    }

    private String activeSourceContractJson(long assetId, String contractHash) {
        List<HttpApiSourceBindingEntity> rows = bindings.selectList(
                Wrappers.<HttpApiSourceBindingEntity>lambdaQuery()
                        .eq(HttpApiSourceBindingEntity::getAssetId, assetId)
                        .ne(HttpApiSourceBindingEntity::getStatus, HttpApiSourceBindingStatus.REMOVED.name())
                        .orderByAsc(HttpApiSourceBindingEntity::getId));
        if (rows.isEmpty() || rows.stream().anyMatch(row ->
                !Objects.equals(contractHash, row.getSourceContractHash())
                        || !StringUtils.hasText(row.getSourceContractJson()))) {
            throw new Conflict("HTTP_API_SOURCE_CHANGED", "API 来源契约已变化，请刷新后重试");
        }
        return rows.get(0).getSourceContractJson();
    }

    private SourceView source(HttpApiSourceBindingEntity binding, boolean confirmed, String reason,
                              HttpApiInventoryStateEntity inventory, HttpApiInventoryMemberEntity member, JsonNode contract) {
        return new SourceView(binding.getId(), binding.getSourceKind(), binding.getSourceKey(),
                binding.getSourceLocation(), binding.getSourceRevision(), binding.getSourceContractHash(),
                binding.getStatus(), binding.getObservedAt(), confirmed, reason,
                inventory == null ? null : inventory.getObservedAt(),
                inventory != null && Boolean.TRUE.equals(inventory.getComplete()),
                member == null ? null : member.getObservedAt(), contract);
    }

    private HttpApiAcceptanceEntity latestAcceptance(long assetId) {
        return acceptances.selectOne(Wrappers.<HttpApiAcceptanceEntity>lambdaQuery()
                .eq(HttpApiAcceptanceEntity::getAssetId, assetId)
                .orderByDesc(HttpApiAcceptanceEntity::getId).last("LIMIT 1"));
    }

    private boolean isScan(String kind) {
        return HttpApiSourceKind.OPENAPI_SCAN.name().equals(kind);
    }

    private String digest(String value) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    private String trim(String value) { return value == null ? "" : value.trim(); }
    private String upper(String value) { return trim(value).toUpperCase(java.util.Locale.ROOT); }

    private record CatalogFacts(Map<Long, List<HttpApiSourceBindingEntity>> sources,
                                Map<Long, ScanProjectEntity> projects,
                                Map<InventoryScope, HttpApiInventoryStateEntity> inventories,
                                Map<Long, HttpApiInventoryMemberEntity> members,
            Map<Long, HttpApiAcceptanceEntity> acceptances) { }
    private record InventoryScope(Long projectId, String projectCode, String environment, String sourceKind) {
        static InventoryScope of(HttpApiSourceBindingEntity row) {
            return new InventoryScope(row.getProjectId(), row.getProjectCode(), row.getEnvironment(), row.getSourceKind());
        }
        static InventoryScope of(HttpApiInventoryStateEntity row) {
            return new InventoryScope(row.getProjectId(), row.getProjectCode(), row.getEnvironment(), row.getSourceKind());
        }
    }

    public record ApiPage(List<ApiSummary> records, long total, long current, long size, long pages) { }
    public record BatchAcceptRequest(String environment, String method, String keyword,
                                     List<Long> apiIds, Boolean readOnlyOnly, Integer limit) { }
    public record BatchAcceptResult(Long projectId, String projectCode, int scanned, int accepted,
                                    int alreadyAccepted, int skippedUnconfirmed, int skippedWriteProtected,
                                    boolean readOnlyOnly, List<Long> acceptedApiIds,
                                    List<String> acceptedQualifiedNames) { }
    public record ApiIdentity(Long id, Long projectId, String projectCode, String qualifiedName, String environment) { }
    public record ApiSummary(Long id, String qualifiedName, Long projectId, String projectCode,
                             String environment, String httpMethod, String routeTemplate,
                             String sourceStatus, boolean sourceConfirmed, String sourceReason,
                             String candidateContractHash, String acceptedContractHash,
                             String sourceSetRevision, int activeSourceCount, List<String> sourceKinds,
                             String acceptedBy, @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDateTime acceptedAt) { }
    public record ApiDetail(ApiSummary summary, JsonNode contract, JsonNode acceptedContract,
                            List<SourceView> sources) { }
    public record SourceView(Long id, String sourceKind, String sourceKey, String sourceLocation,
                             String sourceRevision, String sourceContractHash, String status,
                             @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDateTime observedAt, boolean confirmedInLatestInventory,
                             String reason, @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDateTime latestInventoryAt, boolean inventoryComplete,
                             @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDateTime confirmedAt, JsonNode contract) { }

    public static class Conflict extends RuntimeException {
        private final String code;
        public Conflict(String code, String message) { super(message); this.code = code; }
        public String code() { return code; }
    }
}
