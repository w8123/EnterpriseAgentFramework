package com.enterprise.ai.capability.externalapi;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ExternalApiCatalogService {

    private static final String PUBLISHED = "PUBLISHED";
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {
    };
    private static final TypeReference<Map<String, Object>> OBJECT_MAP = new TypeReference<>() {
    };
    static final Map<String, String> CATEGORY_NAMES = Map.ofEntries(
            Map.entry("AI", "AI 与智能服务"),
            Map.entry("BUSINESS", "商业服务"),
            Map.entry("DATA", "公共数据"),
            Map.entry("DEVELOPER", "开发者工具"),
            Map.entry("FINANCE", "金融"),
            Map.entry("GEO", "地图与地理"),
            Map.entry("MEDIA", "媒体内容"),
            Map.entry("SCIENCE", "科学"),
            Map.entry("SOCIAL", "社交"),
            Map.entry("TEXT", "文本与翻译"),
            Map.entry("WEATHER", "天气"),
            Map.entry("OTHER", "其他")
    );

    private final ExternalApiSourceMapper sourceMapper;
    private final ExternalApiProviderMapper providerMapper;
    private final ExternalApiEntryMapper entryMapper;
    private final ExternalApiVersionMapper versionMapper;
    private final ExternalApiOperationMapper operationMapper;
    private final ExternalApiVerificationMapper verificationMapper;
    private final ObjectMapper objectMapper;
    private final ApiMarketHttpApiBindingService apiBindings;

    public ExternalApiCatalogViews.PageView listEntries(int current,
                                                         int size,
                                                         String keyword,
                                                         String category,
                                                         String authType,
                                                         String verificationStatus,
                                                         String specStatus,
                                                         String sourceKey,
                                                         Boolean specAvailable) {
        int safeCurrent = Math.max(1, current);
        int safeSize = Math.min(60, Math.max(1, size));
        LambdaQueryWrapper<ExternalApiEntryEntity> query = Wrappers.lambdaQuery();
        query.eq(ExternalApiEntryEntity::getPublicationStatus, PUBLISHED);

        List<Long> keywordProviderIds = providerIdsMatching(keyword);
        if (StringUtils.hasText(keyword)) {
            String term = keyword.trim();
            query.and(nested -> {
                nested.like(ExternalApiEntryEntity::getTitle, term)
                        .or().like(ExternalApiEntryEntity::getSummary, term)
                        .or().like(ExternalApiEntryEntity::getDescription, term)
                        .or().like(ExternalApiEntryEntity::getTagsJson, term)
                        .or().like(ExternalApiEntryEntity::getSourceCategory, term);
                if (!keywordProviderIds.isEmpty()) {
                    nested.or().in(ExternalApiEntryEntity::getProviderId, keywordProviderIds);
                }
            });
        }
        if (StringUtils.hasText(category)) {
            query.eq(ExternalApiEntryEntity::getCategoryCode, normalize(category));
        }
        if (StringUtils.hasText(authType)) {
            query.eq(ExternalApiEntryEntity::getAuthType, normalize(authType));
        }
        if (StringUtils.hasText(verificationStatus)) {
            query.eq(ExternalApiEntryEntity::getVerificationStatus, normalize(verificationStatus));
        }
        if (StringUtils.hasText(specStatus)) {
            query.eq(ExternalApiEntryEntity::getSpecStatus, normalize(specStatus));
        }
        if (StringUtils.hasText(sourceKey)) {
            ExternalApiSourceEntity source = findSource(sourceKey);
            if (source == null) {
                return new ExternalApiCatalogViews.PageView(List.of(), 0, safeCurrent, safeSize, 0);
            }
            query.eq(ExternalApiEntryEntity::getSourceId, source.getId());
        }
        if (Boolean.TRUE.equals(specAvailable)) {
            query.in(ExternalApiEntryEntity::getSpecStatus, List.of("VALID", "CHANGED"));
        } else if (Boolean.FALSE.equals(specAvailable)) {
            query.eq(ExternalApiEntryEntity::getSpecStatus, "NONE");
        }
        query.orderByDesc(ExternalApiEntryEntity::getFeatured)
                .orderByDesc(ExternalApiEntryEntity::getPopularityScore)
                .orderByDesc(ExternalApiEntryEntity::getUpdatedAt);

        IPage<ExternalApiEntryEntity> page = entryMapper.selectPage(
                new Page<>(safeCurrent, safeSize, true), query);
        Lookup lookup = lookup(page.getRecords());
        List<ExternalApiCatalogViews.EntrySummary> records = page.getRecords().stream()
                .map(entry -> summary(entry, lookup.providers(), lookup.sources()))
                .toList();
        return new ExternalApiCatalogViews.PageView(
                records, page.getTotal(), page.getCurrent(), page.getSize(), page.getPages());
    }

    public ExternalApiCatalogViews.EntryDetail getEntry(String entryKey) {
        ExternalApiEntryEntity entry = requireEntry(entryKey);
        Lookup lookup = lookup(List.of(entry));
        List<ExternalApiVersionEntity> versions = versionMapper.selectList(
                Wrappers.<ExternalApiVersionEntity>lambdaQuery()
                        .eq(ExternalApiVersionEntity::getEntryId, entry.getId())
                        .eq(ExternalApiVersionEntity::getPublicationStatus, PUBLISHED)
                        .orderByDesc(ExternalApiVersionEntity::getPublishedAt)
                        .orderByDesc(ExternalApiVersionEntity::getId));
        List<ExternalApiVerificationEntity> verifications = verificationMapper.selectList(
                Wrappers.<ExternalApiVerificationEntity>lambdaQuery()
                        .eq(ExternalApiVerificationEntity::getEntryId, entry.getId())
                        .orderByDesc(ExternalApiVerificationEntity::getCheckedAt)
                        .orderByDesc(ExternalApiVerificationEntity::getId)
                        .last("LIMIT 20"));
        return new ExternalApiCatalogViews.EntryDetail(
                summary(entry, lookup.providers(), lookup.sources()),
                entry.getDescription(),
                entry.getDocsUrl(),
                entry.getTermsUrl(),
                entry.getSourceEntryKey(),
                entry.getSourceCategory(),
                versions.stream().map(this::versionView).toList(),
                verifications.stream().map(this::verificationView).toList()
        );
    }

    public ExternalApiCatalogViews.StatsView stats() {
        long published = countEntries(Wrappers.<ExternalApiEntryEntity>lambdaQuery()
                .eq(ExternalApiEntryEntity::getPublicationStatus, PUBLISHED));
        long verified = countEntries(Wrappers.<ExternalApiEntryEntity>lambdaQuery()
                .eq(ExternalApiEntryEntity::getPublicationStatus, PUBLISHED)
                .eq(ExternalApiEntryEntity::getVerificationStatus, "VERIFIED"));
        long specs = countEntries(Wrappers.<ExternalApiEntryEntity>lambdaQuery()
                .eq(ExternalApiEntryEntity::getPublicationStatus, PUBLISHED)
                .in(ExternalApiEntryEntity::getSpecStatus, List.of("VALID", "CHANGED")));
        return new ExternalApiCatalogViews.StatsView(published, verified, specs);
    }

    public List<ExternalApiCatalogViews.CategoryView> categories() {
        Map<String, Long> counts = entryMapper.selectList(
                        Wrappers.<ExternalApiEntryEntity>lambdaQuery()
                                .select(ExternalApiEntryEntity::getCategoryCode)
                                .eq(ExternalApiEntryEntity::getPublicationStatus, PUBLISHED))
                .stream()
                .map(ExternalApiEntryEntity::getCategoryCode)
                .filter(StringUtils::hasText)
                .collect(Collectors.groupingBy(Function.identity(), LinkedHashMap::new, Collectors.counting()));
        return counts.entrySet().stream()
                .map(item -> new ExternalApiCatalogViews.CategoryView(
                        item.getKey(), CATEGORY_NAMES.getOrDefault(item.getKey(), item.getKey()), item.getValue()))
                .sorted(Comparator.comparingLong(ExternalApiCatalogViews.CategoryView::count).reversed()
                        .thenComparing(ExternalApiCatalogViews.CategoryView::name))
                .toList();
    }

    public List<ExternalApiCatalogViews.SourceView> sources() {
        return sourceMapper.selectList(Wrappers.<ExternalApiSourceEntity>lambdaQuery()
                        .orderByAsc(ExternalApiSourceEntity::getName))
                .stream()
                .map(this::sourceView)
                .toList();
    }

    @Transactional(readOnly = true)
    public ApiMarketHttpApiBindingService.ExecutionContext executionContext(long operationId) {
        var op = operationMapper.selectById(operationId);
        var version = op == null ? null : versionMapper.selectById(op.getVersionId());
        var entry = version == null ? null : entryMapper.selectById(version.getEntryId());
        if (entry == null || !Objects.equals(op.getId(),operationId) || version.getDeprecatedAt() != null
                || !"VERIFIED".equals(entry.getVerificationStatus()) || !Boolean.TRUE.equals(entry.getHttpsSupported())) {
            throw unavailableOperation();
        }
        var provider = providerMapper.selectById(entry.getProviderId());
        var source = sourceMapper.selectById(entry.getSourceId());
        if (provider == null || source == null || !"ACTIVE".equals(provider.getStatus()) || !"ACTIVE".equals(source.getStatus())) {
            throw unavailableOperation();
        }
        var proof = verificationMapper.selectOne(Wrappers.<ExternalApiVerificationEntity>lambdaQuery()
                .eq(ExternalApiVerificationEntity::getEntryId, entry.getId())
                .eq(ExternalApiVerificationEntity::getVersionId, version.getId())
                .eq(ExternalApiVerificationEntity::getVerificationType, "CONNECTIVITY")
                .orderByDesc(ExternalApiVerificationEntity::getCheckedAt)
                .orderByDesc(ExternalApiVerificationEntity::getId).last("LIMIT 1"));
        if (proof == null || !"VERIFIED".equals(proof.getStatus()) || proof.getCheckedAt() == null
                || proof.getHttpStatus() == null || proof.getHttpStatus() / 100 != 2
                || !StringUtils.hasText(proof.getCheckedUrl())) throw unavailableOperation();
        try {
            var context = apiBindings.applicationOperation(entry, version, op);
            var checked = java.net.URI.create(proof.getCheckedUrl());
            if (!"https".equalsIgnoreCase(checked.getScheme()) || checked.getRawUserInfo() != null
                    || !context.origin().equalsIgnoreCase("https://" + checked.getRawAuthority())) throw unavailableOperation();
            return context;
        } catch (IllegalArgumentException invalid) {
            throw unavailableOperation();
        }
    }

    private ExternalApiCatalogException unavailableOperation() {
        return new ExternalApiCatalogException(HttpStatus.CONFLICT, "API_MARKET_VERIFICATION_REQUIRED",
                "市场操作不可用。请确认来源已发布、版本通过同一目标主机的连通性验证且契约完整");
    }

    private ExternalApiCatalogViews.VersionView versionView(ExternalApiVersionEntity version) {
        List<ExternalApiCatalogViews.OperationView> operations = operationMapper.selectList(Wrappers.<ExternalApiOperationEntity>lambdaQuery()
                        .eq(ExternalApiOperationEntity::getVersionId, version.getId())
                        .eq(ExternalApiOperationEntity::getStatus, "ACTIVE")
                        .orderByAsc(ExternalApiOperationEntity::getPath)
                        .orderByAsc(ExternalApiOperationEntity::getHttpMethod))
                        .stream().map(this::operationView).toList();
        return new ExternalApiCatalogViews.VersionView(
                version.getId(), version.getVersionKey(), version.getBaseUrl(), version.getOpenapiUrl(),
                version.getSpecHash(), version.getPublicationStatus(), version.getPublishedAt(),
                version.getDeprecatedAt(), operations);
    }

    private ExternalApiCatalogViews.OperationView operationView(ExternalApiOperationEntity operation) {
        return new ExternalApiCatalogViews.OperationView(
                operation.getId(),
                operation.getOperationKey(),
                operation.getOperationId(),
                operation.getTitle(),
                operation.getDescription(),
                operation.getHttpMethod(),
                operation.getPath(),
                operation.getSideEffect(),
                Boolean.TRUE.equals(operation.getAuthRequired()),
                parseJson(operation.getRequestSchemaJson()),
                parseJson(operation.getResponseSchemaJson()),
                parseObjectMap(operation.getExampleParamsJson()),
                operation.getStatus(),
                operation.getResponseContentType(),
                operation.getResponseStatus()
        );
    }

    private ExternalApiCatalogViews.VerificationView verificationView(
            ExternalApiVerificationEntity verification) {
        return new ExternalApiCatalogViews.VerificationView(
                verification.getId(),
                verification.getVersionId(),
                verification.getVerificationType(),
                verification.getStatus(),
                verification.getHttpStatus(),
                verification.getLatencyMs(),
                verification.getCheckedUrl(),
                verification.getEvidenceSummary(),
                verification.getCheckedAt()
        );
    }

    private ExternalApiCatalogViews.EntrySummary summary(
            ExternalApiEntryEntity entry,
            Map<Long, ExternalApiProviderEntity> providers,
            Map<Long, ExternalApiSourceEntity> sources) {
        return new ExternalApiCatalogViews.EntrySummary(
                entry.getId(),
                entry.getEntryKey(),
                entry.getTitle(),
                entry.getSummary(),
                entry.getCategoryCode(),
                parseTags(entry.getTagsJson()),
                entry.getAuthType(),
                entry.getPricingType(),
                Boolean.TRUE.equals(entry.getHttpsSupported()),
                entry.getCorsPolicy(),
                entry.getPublicationStatus(),
                entry.getVerificationStatus(),
                entry.getSpecStatus(),
                Boolean.TRUE.equals(entry.getFeatured()),
                entry.getPopularityScore() == null ? 0 : entry.getPopularityScore(),
                entry.getLastVerifiedAt(),
                providerView(entry.getProviderId() == null ? null : providers.get(entry.getProviderId())),
                sourceView(entry.getSourceId() == null ? null : sources.get(entry.getSourceId()), false)
        );
    }

    private ExternalApiCatalogViews.ProviderView providerView(ExternalApiProviderEntity provider) {
        if (provider == null) {
            return null;
        }
        return new ExternalApiCatalogViews.ProviderView(
                provider.getId(), provider.getProviderKey(), provider.getName(), provider.getHomepageUrl(),
                provider.getLogoUrl(), Boolean.TRUE.equals(provider.getVerified()), provider.getStatus());
    }

    private ExternalApiCatalogViews.SourceView sourceView(ExternalApiSourceEntity source) {
        return sourceView(source, true);
    }

    private ExternalApiCatalogViews.SourceView sourceView(ExternalApiSourceEntity source, boolean includeCount) {
        if (source == null) {
            return null;
        }
        long entryCount = includeCount
                ? countEntries(Wrappers.<ExternalApiEntryEntity>lambdaQuery()
                        .eq(ExternalApiEntryEntity::getSourceId, source.getId())
                        .eq(ExternalApiEntryEntity::getPublicationStatus, PUBLISHED))
                : 0;
        return new ExternalApiCatalogViews.SourceView(
                source.getId(), source.getSourceKey(), source.getName(), source.getSourceType(),
                source.getSourceUrl(), source.getHomepageUrl(), source.getDescription(),
                source.getSyncStrategy(), source.getTrustLevel(), source.getStatus(),
                source.getLastSyncedAt(), entryCount);
    }

    private Lookup lookup(Collection<ExternalApiEntryEntity> entries) {
        Set<Long> providerIds = entries.stream().map(ExternalApiEntryEntity::getProviderId)
                .filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        Set<Long> sourceIds = entries.stream().map(ExternalApiEntryEntity::getSourceId)
                .filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, ExternalApiProviderEntity> providers = providerIds.isEmpty()
                ? Map.of()
                : providerMapper.selectBatchIds(providerIds).stream()
                .collect(Collectors.toMap(ExternalApiProviderEntity::getId, Function.identity()));
        Map<Long, ExternalApiSourceEntity> sources = sourceIds.isEmpty()
                ? Map.of()
                : sourceMapper.selectBatchIds(sourceIds).stream()
                .collect(Collectors.toMap(ExternalApiSourceEntity::getId, Function.identity()));
        return new Lookup(providers, sources);
    }

    private List<Long> providerIdsMatching(String keyword) {
        if (!StringUtils.hasText(keyword)) {
            return List.of();
        }
        String term = keyword.trim();
        return providerMapper.selectList(Wrappers.<ExternalApiProviderEntity>lambdaQuery()
                        .like(ExternalApiProviderEntity::getName, term)
                        .or().like(ExternalApiProviderEntity::getProviderKey, term))
                .stream().map(ExternalApiProviderEntity::getId).toList();
    }

    private ExternalApiSourceEntity findSource(String sourceKey) {
        return sourceMapper.selectOne(Wrappers.<ExternalApiSourceEntity>lambdaQuery()
                .eq(ExternalApiSourceEntity::getSourceKey, sourceKey.trim())
                .last("LIMIT 1"));
    }

    private ExternalApiEntryEntity requireEntry(String entryKey) {
        if (!StringUtils.hasText(entryKey)) {
            throw badRequest("API_MARKET_ENTRY_KEY_REQUIRED", "API 标识不能为空");
        }
        ExternalApiEntryEntity entry = entryMapper.selectOne(Wrappers.<ExternalApiEntryEntity>lambdaQuery()
                .eq(ExternalApiEntryEntity::getEntryKey, entryKey.trim())
                .eq(ExternalApiEntryEntity::getPublicationStatus, PUBLISHED)
                .last("LIMIT 1"));
        if (entry == null) {
            throw notFound("API_MARKET_ENTRY_NOT_FOUND", "未找到已发布的 API：" + entryKey);
        }
        return entry;
    }

    private long countEntries(LambdaQueryWrapper<ExternalApiEntryEntity> query) {
        Long count = entryMapper.selectCount(query);
        return count == null ? 0 : count;
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private List<String> parseTags(String json) {
        if (!StringUtils.hasText(json)) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, STRING_LIST);
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private Object parseJson(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception ignored) {
            return null;
        }
    }

    private Map<String, Object> parseObjectMap(String json) {
        if (!StringUtils.hasText(json)) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, OBJECT_MAP);
        } catch (Exception ignored) {
            return Map.of();
        }
    }

    private ExternalApiCatalogException badRequest(String code, String message) {
        return new ExternalApiCatalogException(HttpStatus.BAD_REQUEST, code, message);
    }

    private ExternalApiCatalogException notFound(String code, String message) {
        return new ExternalApiCatalogException(HttpStatus.NOT_FOUND, code, message);
    }

    private record Lookup(
            Map<Long, ExternalApiProviderEntity> providers,
            Map<Long, ExternalApiSourceEntity> sources) {
    }
}
