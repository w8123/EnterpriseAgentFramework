package com.enterprise.ai.capability.catalog.scan;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.agent.capability.catalog.scan.ScanModuleMapper;
import com.enterprise.ai.agent.capability.catalog.scan.ScanModuleEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectMapper;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectBlockers;
import com.enterprise.ai.agent.capability.catalog.scan.ScanDefaultFlags;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectToolEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectToolMapper;
import com.enterprise.ai.agent.capability.catalog.scan.ScanSettings;
import com.enterprise.ai.agent.capability.catalog.scan.ScanSettingsJson;
import com.enterprise.ai.agent.capability.catalog.tool.definition.ToolDefinitionEntity;
import com.enterprise.ai.agent.capability.catalog.tool.definition.ToolDefinitionMapper;
import com.enterprise.ai.agent.capability.catalog.tool.definition.ToolDefinitionParameter;
import com.enterprise.ai.agent.registry.RegistryCredentialEntity;
import com.enterprise.ai.agent.registry.RegistryCredentialMapper;
import com.enterprise.ai.agent.registry.RegistryEnrollmentService;
import com.enterprise.ai.agent.registry.RegistrySecurityService;
import com.enterprise.ai.capability.aicoding.AiCodingAccessKeys;
import com.enterprise.ai.capability.catalog.CapabilitySourceOwnership;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiSourceKind;
import com.enterprise.ai.capability.catalog.enrichment.CapabilityCatalogGroupingService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
    private final ScanModuleMapper scanModuleMapper;
    private final RegistryCredentialMapper registryCredentialMapper;
    private final RegistryEnrollmentService registryEnrollmentService;
    private final RegistrySecurityService registrySecurityService;
    private final CapabilityScanProjectBlockerService scanProjectBlockerService;
    private final ToolDefinitionMapper toolDefinitionMapper;
    private final CapabilityScannerClient scannerClient;
    private final ObjectMapper objectMapper;
    private final ScannerHttpApiIntakeService scannerHttpApiIntake;
    private final CapabilityScanProjectReadinessService readinessService;
    private final CapabilityCatalogGroupingService groupingService;
    private org.springframework.transaction.PlatformTransactionManager transactionManager;
    private CapabilityScanRevisionService scanRevisions;

    @org.springframework.beans.factory.annotation.Autowired
    public void setScanTransactions(org.springframework.transaction.PlatformTransactionManager transactionManager,
                                    CapabilityScanRevisionService scanRevisions) {
        this.transactionManager = transactionManager;
        this.scanRevisions = scanRevisions;
    }

    public List<ScanProjectEntity> list() {
        return list(null, null, null, null);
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

    public ScanProjectEntity create(ScanProjectUpsertRequest request) {
        validateRequest(request);
        if (findByName(request.name()).isPresent()) {
            throw new IllegalArgumentException("Scan project already exists: " + request.name());
        }
        ScanProjectEntity entity = applyRequest(new ScanProjectEntity(), request);
        entity.setToolCount(0);
        entity.setStatus("created");
        entity.setErrorMessage(null);
        entity.setAuthType("none");
        entity.setAuthApiKeyIn(null);
        entity.setAuthApiKeyName(null);
        entity.setAuthApiKeyValue(null);
        entity.setAiCodingAccessKey(AiCodingAccessKeys.generate());
        entity.setAiCodingAccessEnabled(true);
        scanProjectMapper.insert(entity);
        return entity;
    }

    @Transactional
    public ScanProjectEntity update(Long id, ScanProjectUpsertRequest request) {
        ScanProjectEntity entity = getForPendingUpdate(id);
        validateRequest(request);
        java.util.Optional<ScanProjectEntity> duplicate = findByName(request.name());
        if (duplicate.isPresent() && !duplicate.get().getId().equals(id)) {
            throw new IllegalArgumentException("Scan project already exists: " + request.name());
        }
        String previousProjectCode = entity.getProjectCode();
        String previousProjectKind = entity.getProjectKind();
        applyRequest(entity, request);
        if (RegistryEnrollmentService.isPending(entity)
                && (!Objects.equals(previousProjectCode, entity.getProjectCode())
                || !Objects.equals(previousProjectKind, entity.getProjectKind()))) {
            throw new IllegalArgumentException("待接入项目的编码和接入方式不可更改");
        }
        scanProjectMapper.updateById(entity);
        if (request.projectBackground() != null) {
            scanProjectMapper.update(null, Wrappers.<ScanProjectEntity>lambdaUpdate()
                    .eq(ScanProjectEntity::getId, entity.getId())
                    .set(ScanProjectEntity::getProjectBackground, entity.getProjectBackground()));
        }
        if (!String.valueOf(previousProjectCode).equals(String.valueOf(entity.getProjectCode()))) {
            registrySecurityService.syncCredentialProjectCode(entity.getId(), entity.getProjectCode());
        }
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
        return entity;
    }

    public boolean hasActiveRegistryCredential(String projectCode) {
        return primaryCredential(projectCode) != null;
    }

    private ScanProjectEntity getForPendingUpdate(Long id) {
        ScanProjectEntity project = get(id);
        if (RegistryEnrollmentService.isPending(project)) {
            project = scanProjectMapper.selectByIdForUpdate(id);
            if (project == null) {
                throw new IllegalArgumentException("Scan project does not exist: " + id);
            }
        }
        return project;
    }

    public Map<String, Object> readinessFacts(Long projectId) {
        return readinessService.readinessFacts(get(projectId));
    }

    public CapabilityScanProjectReadinessService.SdkAccessCheckResponse sdkAccessCheck(Long projectId) {
        return readinessService.sdkAccessCheck(get(projectId));
    }

    @Transactional
    public void delete(Long projectId) {
        scanProjectMapper.lockCapabilityChanges(projectId);
        ScanProjectEntity entity = get(projectId);
        ScanProjectBlockers blockers = scanProjectBlockerService.analyzeDeletion(projectId);
        if (blockers == null) throw new IllegalStateException("Project deletion blockers are unavailable");
        if (blockers.blocked()) {
            throw new ScanProjectBlockedException(blockers);
        }
        groupingService.deleteProject(projectId);
        scanProjectToolMapper.delete(Wrappers.<ScanProjectToolEntity>lambdaQuery()
                .eq(ScanProjectToolEntity::getProjectId, projectId));
        scanModuleMapper.delete(Wrappers.<ScanModuleEntity>lambdaQuery()
                .eq(ScanModuleEntity::getProjectId, projectId));
        registryCredentialMapper.delete(Wrappers.<RegistryCredentialEntity>lambdaQuery()
                .eq(RegistryCredentialEntity::getProjectId, projectId));
        if (RegistryEnrollmentService.isPending(entity)) {
            registryEnrollmentService.revokeActiveTokens(entity.getProjectCode());
        }
        scanProjectMapper.deleteById(entity.getId());
    }

    public List<ScanProjectToolEntity> listTools(Long projectId) {
        if (scanProjectMapper.selectById(projectId) == null) {
            throw new IllegalArgumentException("Scan project does not exist: " + projectId);
        }
        return scanProjectToolMapper.selectList(new LambdaQueryWrapper<ScanProjectToolEntity>()
                .eq(ScanProjectToolEntity::getProjectId, projectId)
                .orderByAsc(ScanProjectToolEntity::getId));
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
            CapabilityScannerClient.ManifestData manifest = scanManifest(prepared.project());
            return shortTransaction(() -> {
                ScanProjectEntity current = requireCurrentScan(projectId, prepared.revision());
                requireScanAllowed(projectId);
                return performScan(current, true, manifest);
            });
        } catch (ScanResultStaleException | ScanProjectBlockedException ex) {
            throw ex;
        } catch (RuntimeException failed) {
            // Only this prepared generation may be marked failed; an obsolete failure cannot
            // overwrite a newer successful sync, changed project, or different inventory.
            shortTransaction(() -> {
                requireCurrentScan(projectId, prepared.revision());
                markFailed(projectId, failed.getMessage());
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

    public void markFailed(Long projectId, String errorMessage) {
        ScanProjectEntity project = scanProjectMapper.selectById(projectId);
        if (project == null) {
            return;
        }
        project.setStatus("failed");
        project.setErrorMessage(errorMessage);
        scanProjectMapper.updateById(project);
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

    private ScanResult performScan(ScanProjectEntity project, boolean merge, CapabilityScannerClient.ManifestData manifest) {
        // OpenAPI HTTP facts reconcile only from a full inventory. Legacy Tool rows remain on their
        // own path; a partial document must never tombstone an unreported source binding.
        HttpApiSourceKind sourceKind = HttpApiSourceKind.OPENAPI_SCAN;
        ScannerHttpApiIntakeService.Plan httpApiPlan = scannerHttpApiIntake.prepare(
                sourceKind, project, manifest.httpApis(), manifest.httpApiInventoryComplete());
        List<String> toolNames = persistManifestTools(project, manifest, merge);
        // Whole-inventory validation precedes source rows; both writes share the project lock/transaction.
        scannerHttpApiIntake.observe(httpApiPlan);
        project.setToolCount(toolNames.size());
        project.setLastScannedAt(LocalDateTime.now(ZoneId.systemDefault()));
        bootstrapModulesFromTools(project.getId());
        updateStatus(project, "scanned", null);
        return new ScanResult(project.getId(), project.getName(), toolNames.size(), List.copyOf(toolNames));
    }

    private CapabilityScannerClient.ManifestData scanManifest(ScanProjectEntity project) {
        String specContent = scanProjectMapper.selectOpenapiDocument(project.getId());
        if (!StringUtils.hasText(specContent)) {
            throw new IllegalArgumentException("请先上传 OpenAPI 文档");
        }
        ScanSettings settings = ScanSettingsJson.parseOrDefault(project.getScanSettings(), objectMapper);
        CapabilityScannerClient.ScanRequest request = new CapabilityScannerClient.ScanRequest(
                scannerProjectMetadataName(project),
                project.getBaseUrl(),
                normalizeContextPath(project.getContextPath()),
                project.getSpecFile(),
                specContent,
                toScannerOptions(settings));
        ApiResult<CapabilityScannerClient.ManifestData> response = scannerClient.scanOpenApi(request);
        if (response == null) {
            throw new IllegalArgumentException("Scanner service returned empty response");
        }
        if (response.getCode() != 200) {
            throw new IllegalArgumentException(response.getMessage() == null ? "Scanner service failed" : response.getMessage());
        }
        if (response.getData() == null) {
            throw new IllegalArgumentException("Scanner service returned empty manifest");
        }
        return response.getData();
    }

    private List<String> persistManifestTools(ScanProjectEntity project,
                                              CapabilityScannerClient.ManifestData manifest,
                                              boolean merge) {
        List<CapabilityScannerClient.ToolData> manifestTools = manifest.tools() == null ? List.of() : manifest.tools();
        List<ScanProjectToolEntity> existing = merge ? listTools(project.getId()) : List.of();
        existing.forEach(this::requireCatalogWritable);
        Map<String, ScanProjectToolEntity> existingByName = new LinkedHashMap<>();
        for (ScanProjectToolEntity tool : existing) {
            existingByName.put(tool.getName(), tool);
        }
        List<String> names = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        for (CapabilityScannerClient.ToolData tool : manifestTools) {
            String name = buildUniqueToolName(project.getName(), tool.name(), seen, existingByName);
            ScanProjectToolEntity entity = merge ? existingByName.get(name) : null;
            boolean inserting = entity == null;
            if (inserting) {
                entity = new ScanProjectToolEntity();
                entity.setProjectId(project.getId());
                entity.setName(name);
            }
            applyManifestTool(project, tool, entity, inserting, name);
            if (inserting) {
                scanProjectToolMapper.insert(entity);
            } else {
                scanProjectToolMapper.updateById(entity);
            }
            names.add(name);
            seen.add(name);
        }
        if (merge) {
            LocalDateTime now = LocalDateTime.now();
            for (ScanProjectToolEntity old : existing) {
                if (seen.contains(old.getName())) {
                    continue;
                }
                old.setRemovedFromSource(true);
                old.setRemovedAt(now);
                scanProjectToolMapper.updateById(old);
            }
        }
        return names;
    }

    private void applyManifestTool(ScanProjectEntity project,
                                   CapabilityScannerClient.ToolData tool,
                                   ScanProjectToolEntity entity,
                                   boolean inserting,
                                   String name) {
        CapabilitySourceOwnership.requireCatalogWritable(entity);
        CapabilitySourceOwnership.requireUnmanagedLocation(tool.source() == null ? null : tool.source().location());
        if (inserting) {
            entity.setName(name);
        }
        ScanSettings settings = ScanSettingsJson.parseOrDefault(project.getScanSettings(), objectMapper);
        ScanDefaultFlags flags = settings.getDefaultFlags() == null ? ScanDefaultFlags.defaults() : settings.getDefaultFlags();
        entity.setTitle(resolveManifestToolTitle(tool, name));
        entity.setDescription(tool.description());
        entity.setParametersJson(writeJson(toToolDefinitionParameters(tool.parameters())));
        entity.setSource("scanner");
        entity.setAssetType("HTTP_API");
        entity.setSourceLocation(tool.source() == null ? null : tool.source().location());
        entity.setHttpMethod(tool.method());
        entity.setBaseUrl(resolveManifestBaseUrl(project));
        entity.setContextPath(normalizeContextPath(project.getContextPath()));
        entity.setEndpointPath(tool.path());
        entity.setRequestBodyType(tool.requestBodyType());
        entity.setResponseType(tool.responseType());
        entity.setCapabilityMetadataJson(tool.capabilityMetadata() == null ? null : writeJson(tool.capabilityMetadata()));
        if (inserting) {
            entity.setEnabled(flags.isEnabled());
        }
        entity.setRemovedFromSource(false);
        entity.setRemovedAt(null);
    }

    private List<ToolDefinitionParameter> toToolDefinitionParameters(List<CapabilityScannerClient.ToolParameterData> parameters) {
        if (parameters == null || parameters.isEmpty()) {
            return List.of();
        }
        return parameters.stream().map(parameter -> new ToolDefinitionParameter(
                parameter.name(),
                parameter.type(),
                parameter.description(),
                parameter.required(),
                parameter.location(),
                toToolDefinitionParameters(parameter.children()),
                parameter.metadata()
        )).toList();
    }

    private String resolveManifestToolTitle(CapabilityScannerClient.ToolData tool, String fallbackName) {
        if (tool.capabilityMetadata() instanceof Map<?, ?> metadata) {
            Object rawTitle = metadata.get("title");
            if (rawTitle != null && StringUtils.hasText(String.valueOf(rawTitle))) {
                return String.valueOf(rawTitle).trim();
            }
        }
        return StringUtils.hasText(tool.name()) ? tool.name().trim() : fallbackName;
    }

    private void bootstrapModulesFromTools(Long projectId) {
        List<ScanProjectToolEntity> tools = scanProjectToolMapper.selectList(new LambdaQueryWrapper<ScanProjectToolEntity>()
                .eq(ScanProjectToolEntity::getProjectId, projectId));
        groupingService.bootstrap(projectId, tools);
    }

    private CapabilityScannerClient.ScanOptions toScannerOptions(ScanSettings settings) {
        return new CapabilityScannerClient.ScanOptions(
                settings.getHttpMethodWhitelist() == null ? List.of() : settings.getHttpMethodWhitelist(),
                settings.isSkipDeprecated());
    }

    private String scannerProjectMetadataName(ScanProjectEntity project) {
        String slug = normalizeName(project.getName());
        if (StringUtils.hasText(slug)) {
            return slug;
        }
        return "project_" + project.getId();
    }

    private String buildUniqueToolName(String projectName,
                                       String rawToolName,
                                       List<String> seen,
                                       Map<String, ScanProjectToolEntity> existingByName) {
        String base = normalizeName(projectName) + "__" + normalizeName(rawToolName);
        if (!StringUtils.hasText(base) || base.endsWith("__")) {
            base = "tool";
        }
        String candidate = base;
        int suffix = 2;
        while (seen.contains(candidate)) {
            candidate = base + "_" + suffix++;
        }
        return candidate;
    }

    private String resolveManifestBaseUrl(ScanProjectEntity project) {
        return StringUtils.hasText(project.getBaseUrl()) ? project.getBaseUrl().trim() : null;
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

    private String normalizeName(String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        return value.trim()
                .replaceAll("([a-z0-9])([A-Z])", "$1_$2")
                .replaceAll("[^A-Za-z0-9]+", "_")
                .replaceAll("_+", "_")
                .replaceAll("^_|_$", "")
                .toLowerCase(Locale.ROOT);
    }

    private RegistryCredentialEntity primaryCredential(String projectCode) {
        return registrySecurityService.findPrimaryActiveCredential(projectCode).orElse(null);
    }

    private void requireCatalogWritable(ScanProjectToolEntity tool) {
        CapabilitySourceOwnership.requireCatalogWritable(tool);
        if (tool.getGlobalToolDefinitionId() != null) {
            CapabilitySourceOwnership.requireCatalogWritable(
                    toolDefinitionMapper.selectOne(new LambdaQueryWrapper<ToolDefinitionEntity>()
                            .eq(ToolDefinitionEntity::getId, tool.getGlobalToolDefinitionId()).last("limit 1 for update")));
        }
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
                : normalizeProjectCode(request.name()));
        entity.setProjectKind(normalizeProjectKind(request.projectKind()));
        entity.setEnvironment(normalizeEnvironment(request.environment()));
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

    private String normalizeEnvironment(String value) {
        return StringUtils.hasText(value) ? value.trim().toLowerCase(Locale.ROOT) : "default";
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

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("Scan tool JSON serialize failed", ex);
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
        public ScanProjectUpsertRequest(String name, String projectCode, String projectKind, String environment, String owner,
                                        String visibility, String baseUrl, String contextPath, String specFile, String specContent) {
            this(name, projectCode, projectKind, environment, owner, visibility, baseUrl, contextPath, specFile, specContent, null, null);
        }

        public ScanProjectUpsertRequest(String name, String projectCode, String projectKind, String environment, String owner,
                                        String visibility, String baseUrl, String contextPath, String specFile, String specContent,
                                        String businessPageUrl) {
            this(name, projectCode, projectKind, environment, owner, visibility, baseUrl, contextPath, specFile, specContent, businessPageUrl, null);
        }
    }

    public record ScanProjectRegistryCredentialSaveRequest(String appKey, String appSecret) {
    }

    public record ScanResult(Long projectId, String projectName, int toolCount, List<String> toolNames) {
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
