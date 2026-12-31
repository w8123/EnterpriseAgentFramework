package com.enterprise.ai.capability.catalog.scan;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiAssetMapper;
import com.enterprise.ai.capability.catalog.scan.openapi.OpenApiHttpApiInventoryExtractor;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectMapper;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectBlockers;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectToolEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectToolMapper;
import com.enterprise.ai.agent.registry.RegistryCredentialEntity;
import com.enterprise.ai.agent.registry.RegistryCredentialMapper;
import com.enterprise.ai.agent.registry.RegistryEnrollmentService;
import com.enterprise.ai.agent.registry.RegistrySecurityService;
import com.enterprise.ai.capability.aicoding.AiCodingAccessKeys;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiSourceKind;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import com.enterprise.ai.agent.capability.catalog.scan.ProjectBackground;

@Service
@RequiredArgsConstructor
public class CapabilityScanProjectCatalogService {

    private static final int MAX_OPENAPI_SPEC_CHARS = 5 * 1024 * 1024;

    private final ScanProjectMapper scanProjectMapper;
    private final ScanProjectToolMapper scanProjectToolMapper;
    private final RegistryCredentialMapper registryCredentialMapper;
    private final RegistryEnrollmentService registryEnrollmentService;
    private final RegistrySecurityService registrySecurityService;
    private final CapabilityScanProjectBlockerService scanProjectBlockerService;
    private final HttpApiAssetMapper apiAssets;
    private final OpenApiHttpApiInventoryExtractor scanner;
    private final ScannerHttpApiIntakeService scannerHttpApiIntake;
    private final CapabilityScanProjectReadinessService readinessService;
    private org.springframework.transaction.PlatformTransactionManager transactionManager;
    private CapabilityScanRevisionService scanRevisions;

    @org.springframework.beans.factory.annotation.Autowired
    public void setScanTransactions(org.springframework.transaction.PlatformTransactionManager transactionManager,
                                    CapabilityScanRevisionService scanRevisions) {
        this.transactionManager = transactionManager;
        this.scanRevisions = scanRevisions;
    }

    public List<ScanProjectEntity> list(String keyword, String projectKind, String status, String sdkRegistrationStatus) {
        String keywordText = trimToNull(keyword);
        String normalizedProjectKind = StringUtils.hasText(projectKind)
                ? projectKind.trim().toUpperCase(Locale.ROOT)
                : null;
        String normalizedStatus = StringUtils.hasText(status)
                ? status.trim().toLowerCase(Locale.ROOT)
                : null;
        String normalizedSdkStatus = StringUtils.hasText(sdkRegistrationStatus)
                ? sdkRegistrationStatus.trim().toUpperCase(Locale.ROOT)
                : null;
        LambdaQueryWrapper<ScanProjectEntity> query = new LambdaQueryWrapper<>();
        if (TableInfoHelper.getTableInfo(ScanProjectEntity.class) != null) {
            query.select(ScanProjectEntity.class,
                    info -> info.isSelect() && !"project_background".equalsIgnoreCase(info.getColumn()));
        }
        return scanProjectMapper.selectList(query
                .and(StringUtils.hasText(keywordText), wrapper -> wrapper
                        .like(ScanProjectEntity::getName, keywordText)
                        .or()
                        .like(ScanProjectEntity::getProjectCode, keywordText)
                        .or()
                        .like(ScanProjectEntity::getOwner, keywordText)
                        .or()
                        .like(ScanProjectEntity::getEnvironment, keywordText)
                        .or()
                        .like(ScanProjectEntity::getBaseUrl, keywordText))
                .eq(StringUtils.hasText(normalizedProjectKind), ScanProjectEntity::getProjectKind, normalizedProjectKind)
                .eq(StringUtils.hasText(normalizedStatus), ScanProjectEntity::getStatus, normalizedStatus)
                .eq(StringUtils.hasText(normalizedSdkStatus), ScanProjectEntity::getSdkRegistrationStatus, normalizedSdkStatus)
                .orderByDesc(ScanProjectEntity::getUpdateTime)
                .orderByDesc(ScanProjectEntity::getId));
    }

    public ScanProjectEntity get(Long id) {
        ScanProjectEntity entity = scanProjectMapper.selectById(id);
        if (entity == null) {
            throw new IllegalArgumentException("Scan project does not exist: " + id);
        }
        return entity;
    }

    @Transactional
    public ScanProjectEntity create(ScanProjectUpsertRequest request) {
        validateRequest(request);
        if (findByName(request.name()).isPresent()) {
            throw new IllegalArgumentException("Scan project already exists: " + request.name());
        }
        ScanProjectEntity entity = applyRequest(new ScanProjectEntity(), request);
        entity.setStatus("created");
        entity.setErrorMessage(null);
        entity.setAiCodingAccessKey(AiCodingAccessKeys.generate());
        entity.setAiCodingAccessEnabled(true);
        scanProjectMapper.insert(entity);
        // The unique project code lock is held here. A concurrent retirement must be visible.
        if (scanProjectMapper.retiredId(entity.getProjectCode()).isPresent()) {
            throw new IllegalArgumentException("此业务系统编码已经停用，请使用新编码");
        }
        return entity;
    }

    @Transactional
    public ScanProjectEntity update(Long id, ScanProjectUpsertRequest request) {
        ScanProjectEntity entity = scanProjectMapper.selectByIdForUpdate(id);
        if (entity == null) throw new IllegalArgumentException("Scan project does not exist: " + id);
        validateRequest(request);
        if (entity.getSdkPartitioned() != null && !ScanProjectEntity.normalizeEnvironment(entity.getEnvironment())
                .equals(ScanProjectEntity.normalizeEnvironment(request.environment()))) {
            throw new IllegalArgumentException("SDK 项目接入后不能更改环境，请为另一环境创建独立项目");
        }
        java.util.Optional<ScanProjectEntity> duplicate = findByName(request.name());
        if (duplicate.isPresent() && !duplicate.get().getId().equals(id)) {
            throw new IllegalArgumentException("Scan project already exists: " + request.name());
        }
        String previousProjectCode = entity.getProjectCode();
        String previousProjectKind = entity.getProjectKind();
        String previousBusinessOrigin = RegistrySecurityService.extractHttpOrigin(entity.getBusinessPageUrl());
        applyRequest(entity, request);
        if (!Objects.equals(previousProjectCode, entity.getProjectCode())) {
            throw new IllegalArgumentException("业务系统编码创建后不可修改");
        }
        if (RegistryEnrollmentService.isPending(entity)
                && !Objects.equals(previousProjectKind, entity.getProjectKind())) {
            throw new IllegalArgumentException("待接入项目的编码和接入方式不可更改");
        }
        scanProjectMapper.updateById(entity);
        if (request.projectBackground() != null) {
            scanProjectMapper.update(null, Wrappers.<ScanProjectEntity>lambdaUpdate()
                    .eq(ScanProjectEntity::getId, entity.getId())
                    .set(ScanProjectEntity::getProjectBackground, entity.getProjectBackground()));
        }
        registrySecurityService.syncBusinessPageOrigin(
                entity.getProjectCode(),
                previousBusinessOrigin,
                RegistrySecurityService.extractHttpOrigin(entity.getBusinessPageUrl()));
        return entity;
    }

    public ScanProjectEntity updateRegistryCredential(Long id, ScanProjectRegistryCredentialSaveRequest request) {
        ScanProjectEntity entity = get(id);
        if (RegistryEnrollmentService.isPending(entity)) {
            throw new IllegalArgumentException("请先完成 SDK 首次注册，再管理项目凭据");
        }
        if (request == null) {
            throw new IllegalArgumentException("Registry credential is required");
        }
        registrySecurityService.savePrimaryCredential(
                entity.getId(),
                entity.getProjectCode(),
                request.appKey(),
                request.appSecret());
        registrySecurityService.syncBusinessPageOrigin(
                entity.getProjectCode(),
                null,
                RegistrySecurityService.extractHttpOrigin(entity.getBusinessPageUrl()));
        return entity;
    }

    public boolean hasActiveRegistryCredential(String projectCode) {
        return primaryCredential(projectCode) != null;
    }

    public Map<String, Object> readinessFacts(Long projectId) {
        return readinessService.readinessFacts(get(projectId));
    }

    public CapabilityScanProjectReadinessService.SdkAccessCheckResponse sdkAccessCheck(Long projectId) {
        return readinessService.sdkAccessCheck(get(projectId));
    }

    @Transactional
    public void delete(Long projectId, String projectCode, Long actorId) {
        if (!StringUtils.hasText(projectCode) || actorId == null || actorId < 1
                || !Objects.equals(projectId, scanProjectMapper.lockCapabilityChanges(projectId))) {
            throw new IllegalStateException("无法锁定业务系统");
        }
        ScanProjectEntity entity = get(projectId);
        if (!projectCode.equals(entity.getProjectCode())) throw new IllegalStateException("业务系统身份已变化");
        ScanProjectBlockers blockers = scanProjectBlockerService.analyzeDeletion(projectId);
        if (blockers == null) throw new IllegalStateException("Project deletion blockers are unavailable");
        if (blockers.blocked()) {
            throw new ScanProjectBlockedException(blockers);
        }
        if (scanProjectMapper.retire(projectId, projectCode, actorId) != 1)
            throw new IllegalStateException("无法保留已移除的系统编码");
        scanProjectMapper.deleteModuleReferences(projectId);
        scanProjectMapper.deleteModuleAssignments(projectId);
        scanProjectMapper.deleteProjectModules(projectId);
        scanProjectToolMapper.delete(Wrappers.<ScanProjectToolEntity>lambdaQuery()
                .eq(ScanProjectToolEntity::getProjectId, projectId));
        registryCredentialMapper.delete(Wrappers.<RegistryCredentialEntity>lambdaQuery()
                .eq(RegistryCredentialEntity::getProjectId, projectId));
        if (RegistryEnrollmentService.isPending(entity)) {
            registryEnrollmentService.revokeActiveTokens(entity.getProjectCode());
        }
        if (scanProjectMapper.deleteById(entity.getId()) != 1) throw new IllegalStateException("业务系统状态已变化");
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public ScanResult rescan(Long projectId) {
        return scanProject(projectId);
    }

    private ScanResult scanProject(Long projectId) {
        ScanPreparation prepared = shortTransaction(() -> {
            scanProjectMapper.lockCapabilityChanges(projectId);
            ScanProjectEntity project = get(projectId);
            requireSdkRegisteredForScan(project);
            requireScanAllowed(projectId);
            return new ScanPreparation(project, scanRevision(project));
        });
        try {
            var inventory = scanInventory(prepared.project());
            return shortTransaction(() -> {
                ScanProjectEntity current = requireCurrentScan(projectId, prepared.revision());
                requireScanAllowed(projectId);
                return performScan(current, inventory);
            });
        } catch (ScanResultStaleException | ScanProjectBlockedException ex) {
            throw ex;
        } catch (RuntimeException failed) {
            // Only this prepared generation may be marked failed; an obsolete failure cannot
            // overwrite a newer successful sync, changed project, or different inventory.
            shortTransaction(() -> {
                ScanProjectEntity current = requireCurrentScan(projectId, prepared.revision());
                current.setStatus("failed");
                current.setErrorMessage(failed.getMessage());
                scanProjectMapper.updateById(current);
                return null;
            });
            throw new ScanExecutionFailedException(failed.getMessage(), failed);
        }
    }

    private void requireScanAllowed(Long projectId) {
        ScanProjectBlockers blockers = scanProjectBlockerService.analyze(projectId);
        if (blockers != null && blockers.blocked()) throw new ScanProjectBlockedException(blockers);
    }

    private void requireSdkRegisteredForScan(ScanProjectEntity project) {
        if (RegistryEnrollmentService.isPending(project)) {
            throw new SdkRegistrationPendingException();
        }
    }

    private record ScanPreparation(ScanProjectEntity project, String revision) { }

    private ScanProjectEntity requireCurrentScan(Long projectId, String expectedRevision) {
        scanProjectMapper.lockCapabilityChanges(projectId);
        ScanProjectEntity current = get(projectId);
        if (!Objects.equals(expectedRevision, scanRevision(current))) {
            throw new ScanResultStaleException("项目接入或来源已变化，本次扫描结果已丢弃，请重新扫描");
        }
        return current;
    }

    private String scanRevision(ScanProjectEntity project) {
        if (scanRevisions == null) throw new IllegalStateException("Scan revision boundary is unavailable");
        return scanRevisions.revision(project);
    }

    private <T> T shortTransaction(java.util.function.Supplier<T> action) {
        if (transactionManager == null) throw new IllegalStateException("Scan transaction boundary is unavailable");
        var transaction = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return transaction.execute(status -> action.get());
    }

    public static class ScanResultStaleException extends IllegalStateException {
        public ScanResultStaleException(String message) { super(message); }
    }

    static final class SdkRegistrationPendingException extends IllegalStateException {
        SdkRegistrationPendingException() {
            super("请先完成 SDK 首次注册，再扫描项目");
        }
    }

    public static class ScanExecutionFailedException extends IllegalStateException {
        public ScanExecutionFailedException(String message, Throwable cause) { super(message, cause); }
    }

    public ScanProjectBlockers operationBlockers(Long projectId, ScanProjectBlockers.Operation operation) {
        if (scanProjectMapper.selectById(projectId) == null) {
            throw new IllegalArgumentException("Scan project does not exist: " + projectId);
        }
        if (operation == null) throw new IllegalArgumentException("Project operation is required");
        return operation == ScanProjectBlockers.Operation.DELETE
                ? scanProjectBlockerService.analyzeDeletion(projectId)
                : scanProjectBlockerService.analyze(projectId);
    }

    private ScanResult performScan(ScanProjectEntity project, OpenApiHttpApiInventoryExtractor.Result inventory) {
        var plan = scannerHttpApiIntake.prepare(HttpApiSourceKind.OPENAPI_SCAN, project,
                inventory.operations(), inventory.complete());
        var summary = scannerHttpApiIntake.observe(plan);
        project.setLastScannedAt(LocalDateTime.now(ZoneId.systemDefault()));
        updateStatus(project, "scanned", null);
        return new ScanResult(project.getId(), project.getName(), summary.observed(),
                summary.inventoryComplete(), summary.removed());
    }

    private OpenApiHttpApiInventoryExtractor.Result scanInventory(ScanProjectEntity project) {
        String specContent = scanProjectMapper.selectOpenapiDocument(project.getId());
        if (!StringUtils.hasText(specContent)) throw new IllegalArgumentException("请先上传 OpenAPI 文档");
        return scanner.scan(project.getSpecFile(), specContent, normalizeContextPath(project.getContextPath()));
    }

    /** Count catalog assets once per project, including sources other than the most recent scan. */
    public Map<Long, Long> apiCounts(List<ScanProjectEntity> projects) {
        if (projects.isEmpty()) return Map.of();
        return apiAssets.countByProject(projects.stream().map(ScanProjectEntity::getId).toList()).stream()
                .collect(java.util.stream.Collectors.toMap(HttpApiAssetMapper.ProjectCount::projectId,
                        HttpApiAssetMapper.ProjectCount::apiCount));
    }

    private void updateStatus(ScanProjectEntity project, String status, String errorMessage) {
        project.setStatus(status);
        project.setErrorMessage(errorMessage);
        scanProjectMapper.updateById(project);
        if (errorMessage == null) {
            scanProjectMapper.update(null, Wrappers.<ScanProjectEntity>update()
                    .eq("id", project.getId())
                    .set("error_message", null));
        }
    }

    private RegistryCredentialEntity primaryCredential(String projectCode) {
        return registrySecurityService.findPrimaryActiveCredential(projectCode).orElse(null);
    }

    private java.util.Optional<ScanProjectEntity> findByName(String name) {
        if (!StringUtils.hasText(name)) {
            return java.util.Optional.empty();
        }
        ScanProjectEntity entity = scanProjectMapper.selectOne(new LambdaQueryWrapper<ScanProjectEntity>()
                .eq(ScanProjectEntity::getName, name.trim())
                .last("limit 1"));
        return java.util.Optional.ofNullable(entity);
    }

    private void validateRequest(ScanProjectUpsertRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("Request is required");
        }
        if (!StringUtils.hasText(request.name())) {
            throw new IllegalArgumentException("Project name is required");
        }
        if (!StringUtils.hasText(request.baseUrl())) {
            throw new IllegalArgumentException("Project baseUrl is required");
        }
        String normalizedBaseUrl = normalizeHttpBaseUrl(request.baseUrl());
        if (!isValidRestClientBaseUrl(normalizedBaseUrl)) {
            throw new IllegalArgumentException("Project baseUrl must be an absolute URL with host");
        }
        if (StringUtils.hasText(request.businessPageUrl())) {
            String pageUrl = request.businessPageUrl().trim();
            try {
                URI uri = URI.create(pageUrl);
                if (pageUrl.length() > 2048 || uri.getHost() == null || uri.getUserInfo() != null
                        || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))) {
                    throw new IllegalArgumentException();
                }
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("业务系统页面地址必须是有效的 HTTP 或 HTTPS 地址，且不能包含账号密码");
            }
        }
        normalizeProjectKind(request.projectKind());
        if (request.specContent() != null && request.specContent().length() > MAX_OPENAPI_SPEC_CHARS) {
            throw new IllegalArgumentException("OpenAPI 文档过大（上限 5 MB）");
        }
    }


    private ScanProjectEntity applyRequest(ScanProjectEntity entity, ScanProjectUpsertRequest request) {
        entity.setName(request.name().trim());
        entity.setProjectCode(StringUtils.hasText(request.projectCode())
                ? normalizeProjectCode(request.projectCode())
                : entity.getId() == null ? normalizeProjectCode(request.name()) : entity.getProjectCode());
        entity.setProjectKind(normalizeProjectKind(request.projectKind()));
        entity.setEnvironment(ScanProjectEntity.normalizeEnvironment(request.environment()));
        entity.setOwner(StringUtils.hasText(request.owner()) ? request.owner().trim() : null);
        entity.setVisibility(normalizeVisibility(request.visibility()));
        entity.setBaseUrl(normalizeHttpBaseUrl(request.baseUrl()));
        if (request.businessPageUrl() != null) {
            entity.setBusinessPageUrl(request.businessPageUrl().trim());
        }
        entity.setContextPath(normalizeContextPath(request.contextPath()));
        if (request.projectBackground() != null) {
            entity.setProjectBackground(ProjectBackground.normalize(request.projectBackground()));
        }
        if (StringUtils.hasText(request.specContent())) {
            // A new upload replaces the stored document; omitting it keeps the current one.
            entity.setOpenapiDocument(request.specContent());
            entity.setOpenapiDocumentSha256(sha256(request.specContent()));
            entity.setSpecFile(StringUtils.hasText(request.specFile()) ? request.specFile().trim() : "openapi.yaml");
        }
        return entity;
    }

    private String normalizeProjectCode(String value) {
        String source = StringUtils.hasText(value) ? value.trim() : "project";
        String normalized = source.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_-]+", "-")
                .replaceAll("-+", "-")
                .replaceAll("^-|-$", "");
        return normalized.isBlank() ? "project" : normalized;
    }

    private String normalizeProjectKind(String value) {
        String normalized = StringUtils.hasText(value) ? value.trim().toUpperCase(Locale.ROOT) : "SCAN";
        if (!List.of("SCAN", "REGISTERED", "HYBRID").contains(normalized)) {
            throw new IllegalArgumentException("Unsupported project kind: " + value);
        }
        return normalized;
    }

    private String normalizeVisibility(String value) {
        String normalized = StringUtils.hasText(value) ? value.trim().toUpperCase(Locale.ROOT) : "PRIVATE";
        if (!List.of("PRIVATE", "PROJECT", "SHARED", "PUBLIC").contains(normalized)) {
            throw new IllegalArgumentException("Unsupported visibility: " + value);
        }
        return normalized;
    }

    private static String sha256(String value) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private String normalizeContextPath(String contextPath) {
        if (!StringUtils.hasText(contextPath)) {
            return "";
        }
        String trimmed = contextPath.trim();
        return trimmed.startsWith("/") ? trimmed : "/" + trimmed;
    }

    private String normalizeHttpBaseUrl(String baseUrl) {
        if (!StringUtils.hasText(baseUrl)) {
            return "";
        }
        return baseUrl.trim()
                .replaceFirst("^http:(?!//)", "http://")
                .replaceFirst("^https:(?!//)", "https://");
    }

    private boolean isValidRestClientBaseUrl(String baseUrl) {
        if (!StringUtils.hasText(baseUrl)) {
            return false;
        }
        try {
            URI uri = URI.create(baseUrl.trim());
            return uri.isAbsolute()
                    && StringUtils.hasText(uri.getScheme())
                    && StringUtils.hasText(uri.getHost());
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    public record ScanProjectUpsertRequest(
            String name,
            String projectCode,
            String projectKind,
            String environment,
            String owner,
            String visibility,
            String baseUrl,
            String contextPath,
            String specFile,
            String specContent,
            String businessPageUrl,
            String projectBackground
    ) {
    }

    public record ScanProjectRegistryCredentialSaveRequest(String appKey, String appSecret) {
    }

    public record ScanResult(Long projectId, String projectName, int apiCount, boolean inventoryComplete, int removedCount) {
    }

    public static class ScanProjectBlockedException extends RuntimeException {

        private final ScanProjectBlockers blockers;

        public ScanProjectBlockedException(ScanProjectBlockers blockers) {
            super("Scan project is still referenced");
            this.blockers = blockers;
        }

        public ScanProjectBlockers blockers() {
            return blockers;
        }
    }
}
