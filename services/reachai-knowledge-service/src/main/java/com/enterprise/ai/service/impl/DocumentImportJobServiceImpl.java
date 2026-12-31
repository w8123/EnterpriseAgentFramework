package com.enterprise.ai.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.enterprise.ai.domain.dto.ChunkPreviewResponse;
import com.enterprise.ai.domain.dto.DocumentImportAccessContext;
import com.enterprise.ai.pipeline.chunk.ChunkStrategyFactory;
import com.enterprise.ai.domain.dto.DocumentImportJobResponse;
import com.enterprise.ai.domain.dto.DocumentImportResourceScope;
import com.enterprise.ai.domain.entity.DocumentImportJob;
import com.enterprise.ai.domain.entity.FileInfo;
import com.enterprise.ai.domain.entity.KnowledgeBase;
import com.enterprise.ai.pipeline.PipelineContext;
import com.enterprise.ai.pipeline.document.DocumentChunkSource;
import com.enterprise.ai.pipeline.document.DocumentFormat;
import com.enterprise.ai.pipeline.document.DocumentParseRequest;
import com.enterprise.ai.pipeline.document.DocumentParseResult;
import com.enterprise.ai.pipeline.document.DocumentParseRouter;
import com.enterprise.ai.pipeline.document.artifact.DocumentArtifactStore;
import com.enterprise.ai.pipeline.document.job.DocumentImportJobProperties;
import com.enterprise.ai.pipeline.document.job.DocumentImportJobStatus;
import com.enterprise.ai.pipeline.document.job.DocumentImportJobWorker;
import com.enterprise.ai.pipeline.step.ChunkStep;
import com.enterprise.ai.pipeline.step.TextCleanStep;
import com.enterprise.ai.repository.DocumentImportJobRepository;
import com.enterprise.ai.repository.FileInfoRepository;
import com.enterprise.ai.repository.KnowledgeBaseRepository;
import com.enterprise.ai.service.DocumentImportJobService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Uploads the original exactly once, then drives parse/index work from durable
 * object storage.  A retry never selects a different parser provider.
 */
@Slf4j
@Service
public class DocumentImportJobServiceImpl implements DocumentImportJobService {

    private static final Set<String> CHUNK_STRATEGIES = Set.of("fixed_length", "paragraph", "semantic");
    private static final int MIN_CHUNK_SIZE = 100;
    private static final int MAX_CHUNK_SIZE = 4_000;
    private static final int MAX_CHUNK_OVERLAP = 1_000;

    private final DocumentImportJobRepository jobRepository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final FileInfoRepository fileInfoRepository;
    private final DocumentArtifactStore artifactStore;
    private final DocumentParseRouter documentParseRouter;
    private final ObjectMapper objectMapper;
    private final DocumentImportJobProperties properties;
    private final DocumentImportJobWorker worker;
    private final TextCleanStep textCleanStep;
    private final ChunkStep chunkStep;

    private final TaskExecutor taskExecutor;
    private final TransactionTemplate submission;

    public DocumentImportJobServiceImpl(DocumentImportJobRepository jobRepository,
                                        KnowledgeBaseRepository knowledgeBaseRepository,
                                        FileInfoRepository fileInfoRepository,
                                        DocumentArtifactStore artifactStore,
                                        DocumentParseRouter documentParseRouter,
                                        ObjectMapper objectMapper,
                                        DocumentImportJobProperties properties,
                                        DocumentImportJobWorker worker,
                                        TextCleanStep textCleanStep,
                                        ChunkStep chunkStep,
                                        @Qualifier("documentImportTaskExecutor") TaskExecutor taskExecutor,
                                        PlatformTransactionManager manager) {
        this.jobRepository = jobRepository;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.fileInfoRepository = fileInfoRepository;
        this.artifactStore = artifactStore;
        this.documentParseRouter = documentParseRouter;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.worker = worker;
        this.textCleanStep = textCleanStep;
        this.chunkStep = chunkStep;
        this.taskExecutor = taskExecutor;
        this.submission = new TransactionTemplate(manager);
        this.submission.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public DocumentImportJobResponse submit(MultipartFile file, String knowledgeBaseCode,
                                            String chunkStrategy, Integer chunkSize, Integer chunkOverlap,
                                            boolean autoCommit, DocumentImportAccessContext accessContext) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("上传文件不能为空");
        }
        KnowledgeBase knowledgeBase = requireKnowledgeBase(knowledgeBaseCode);
        DocumentImportAccessContext verifiedAccess = requireAccessContext(accessContext);
        requireScopeAssertion(knowledgeBase, verifiedAccess);
        com.enterprise.ai.domain.KnowledgeBaseSettings.requireVectorCollectionName(knowledgeBase);
        com.enterprise.ai.domain.KnowledgeBaseSettings.requireLocal(knowledgeBase);
        String normalizedChunkStrategy = (chunkStrategy == null || chunkStrategy.isBlank())
                ? normalizeChunkStrategy(ChunkStrategyFactory.canonicalName(knowledgeBase.getSplitType()))
                : normalizeChunkStrategy(chunkStrategy);
        int normalizedChunkSize = normalizeChunkSize(
                chunkSize != null ? chunkSize : knowledgeBase.getChunkSize());
        int normalizedChunkOverlap = normalizeChunkOverlap(
                chunkOverlap != null ? chunkOverlap : knowledgeBase.getChunkOverlap(),
                normalizedChunkSize);
        DocumentParseRequest parseRequest = DocumentParseRequest.fromMultipartFile(file);
        DocumentFormat format = documentParseRouter.detect(parseRequest);
        String jobId = "dij_" + UUID.randomUUID().toString().replace("-", "");
        String fileId = "file_" + UUID.randomUUID().toString().replace("-", "");
        String sourceObjectKey = sourceObjectKey(jobId);
        String sourceSha256 = sha256(file);

        try (InputStream input = file.getInputStream()) {
            artifactStore.put(sourceObjectKey, input, file.getSize(), normalizeContentType(file.getContentType()));
        } catch (IOException e) {
            throw new IllegalStateException("无法读取上传文件", e);
        }

        DocumentImportJob job = baseJob(jobId, fileId, knowledgeBase, file.getOriginalFilename(), format,
                file.getContentType(), file.getSize(), sourceObjectKey, sourceSha256,
                normalizedChunkStrategy, normalizedChunkSize, normalizedChunkOverlap, autoCommit,
                verifiedAccess);
        try {
            persistSubmittedJob(job);
        } catch (RuntimeException e) {
            retireArtifactQuietly(sourceObjectKey);
            throw e;
        }
        dispatchAfterCommit(jobId);
        return toResponse(job, null);
    }

    @Override
    public DocumentImportJobResponse get(String jobId, boolean includePreview,
                                         DocumentImportAccessContext accessContext) {
        DocumentImportJob job = requireJob(jobId, accessContext);
        ChunkPreviewResponse preview = includePreview && job.getParseArtifactObjectKey() != null
                ? preview(job)
                : null;
        return toResponse(job, preview);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DocumentImportJobResponse commit(String jobId, DocumentImportAccessContext accessContext) {
        DocumentImportJob job = requireJob(jobId, accessContext, true);
        if (!DocumentImportJobStatus.PARSED.name().equals(job.getStatus())) {
            throw new IllegalStateException("只有 PARSED 状态的任务可以正式入库，当前状态: " + job.getStatus());
        }
        requireCurrentTarget(job);
        if (Integer.valueOf(1).equals(job.getAutoCommit())) return toResponse(job, null);
        job.setAutoCommit(1);
        jobRepository.update(null, new LambdaUpdateWrapper<DocumentImportJob>()
                .eq(DocumentImportJob::getId, job.getId())
                .set(DocumentImportJob::getAutoCommit, 1));
        dispatchAfterCommit(jobId);
        return toResponse(job, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DocumentImportJobResponse retry(String jobId, DocumentImportAccessContext accessContext) {
        DocumentImportJob job = requireJob(jobId, accessContext, true);
        if (!DocumentImportJobStatus.FAILED.name().equals(job.getStatus())
                && !DocumentImportJobStatus.RETRY_WAIT.name().equals(job.getStatus())) {
            throw new IllegalStateException("只有失败任务可以重试，当前状态: " + job.getStatus());
        }
        requireCurrentTarget(job);
        boolean hasParseArtifact = job.getParseArtifactObjectKey() != null && !job.getParseArtifactObjectKey().isBlank();
        job.setStatus(hasParseArtifact ? DocumentImportJobStatus.PARSED.name() : DocumentImportJobStatus.QUEUED.name());
        // A manual retry of a replacement needs a fresh comparison against the current paragraphs.
        boolean replacement = StringUtils.hasText(job.getReplaceFileId());
        if (replacement) job.setAutoCommit(0);
        job.setStage(hasParseArtifact ? "PARSED" : "PARSING");
        job.setNextAttemptAt(null);
        job.setLeaseOwner(null);
        job.setLeaseUntil(null);
        job.setErrorCode(null);
        job.setErrorMessage(null);
        if (!hasParseArtifact) {
            job.setAttemptCount(0);
        }
        jobRepository.update(null, new LambdaUpdateWrapper<DocumentImportJob>()
                .eq(DocumentImportJob::getId, job.getId())
                .set(DocumentImportJob::getStatus, job.getStatus())
                .set(DocumentImportJob::getStage, job.getStage())
                .set(DocumentImportJob::getNextAttemptAt, null)
                .set(DocumentImportJob::getLeaseOwner, null)
                .set(DocumentImportJob::getLeaseUntil, null)
                .set(DocumentImportJob::getErrorCode, null)
                .set(DocumentImportJob::getErrorMessage, null)
                .set(replacement, DocumentImportJob::getAutoCommit, 0)
                .set(!hasParseArtifact, DocumentImportJob::getAttemptCount, 0));
        dispatchAfterCommit(jobId);
        return toResponse(job, null);
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public DocumentImportJobResponse reparse(String fileId, DocumentImportAccessContext accessContext) {
        DocumentImportAccessContext verifiedAccess = requireAccessContext(accessContext);
        FileInfo oldFile = fileInfoRepository.selectOne(
                new LambdaQueryWrapper<FileInfo>().eq(FileInfo::getFileId, fileId));
        if (oldFile == null) {
            throw new IllegalArgumentException("文件不存在: " + fileId);
        }
        if (oldFile.getSourceObjectKey() == null || oldFile.getSourceObjectKey().isBlank()) {
            throw new IllegalStateException("该文件没有保存原件，无法使用当前 Provider 重新解析");
        }
        KnowledgeBase knowledgeBase = knowledgeBaseRepository.selectById(oldFile.getKnowledgeBaseId());
        if (knowledgeBase == null) {
            throw new IllegalStateException("文件所属知识库不存在");
        }
        requireScopeAssertion(knowledgeBase, verifiedAccess);

        String originalGeneration = oldFile.requireRecordGeneration();
        DocumentFormat format = detectStoredSource(oldFile);
        com.enterprise.ai.domain.KnowledgeBaseSettings.requireVectorCollectionName(knowledgeBase);
        long sourceSize = oldFile.getFileSize() == null ? 0L : oldFile.getFileSize();
        if (sourceSize <= 0) {
            throw new IllegalStateException("保存的原件缺少有效文件大小，无法安全重新解析");
        }
        String jobId = "dij_" + UUID.randomUUID().toString().replace("-", "");
        String sourceObjectKey = sourceObjectKey(jobId);
        try (InputStream input = artifactStore.open(oldFile.getSourceObjectKey())) {
            artifactStore.put(sourceObjectKey, input, sourceSize,
                    normalizeContentType(oldFile.getSourceContentType()));
        } catch (IOException e) {
            throw new IllegalStateException("无法读取保存的原件", e);
        }

        DocumentImportJob job = baseJob(jobId,
                "file_" + UUID.randomUUID().toString().replace("-", ""),
                knowledgeBase, oldFile.getFileName(), format, oldFile.getSourceContentType(), oldFile.getFileSize(),
                sourceObjectKey, oldFile.getSourceSha256(), normalizeChunkStrategy(ChunkStrategyFactory.canonicalName(knowledgeBase.getSplitType())),
                normalizeChunkSize(knowledgeBase.getChunkSize()),
                normalizeChunkOverlap(knowledgeBase.getChunkOverlap(), normalizeChunkSize(knowledgeBase.getChunkSize())),
                false, verifiedAccess);
        job.setReplaceFileId(fileId);
        job.setReplaceFileRowId(oldFile.getId());
        job.setReplaceFileGeneration(originalGeneration);
        try {
            persistSubmittedJob(job);
        } catch (RuntimeException e) {
            retireArtifactQuietly(sourceObjectKey);
            throw e;
        }
        dispatchAfterCommit(jobId);
        return toResponse(job, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void cancel(String jobId, DocumentImportAccessContext accessContext) {
        DocumentImportJob job = requireJob(jobId, accessContext, true);
        DocumentImportJobStatus status = DocumentImportJobStatus.valueOf(job.getStatus());
        if (status.isTerminal()) {
            throw new IllegalStateException("终态任务不能取消: " + job.getStatus());
        }
        if (status == DocumentImportJobStatus.INDEXING) {
            throw new IllegalStateException("任务已进入索引阶段，不能安全取消；请等待完成后删除文件");
        }
        job.setStatus(DocumentImportJobStatus.CANCELLED.name());
        job.setStage("CANCELLED");
        job.setLeaseOwner(null);
        job.setLeaseUntil(null);
        jobRepository.update(null, new LambdaUpdateWrapper<DocumentImportJob>()
                .eq(DocumentImportJob::getId, job.getId())
                .set(DocumentImportJob::getStatus, job.getStatus())
                .set(DocumentImportJob::getStage, job.getStage())
                .set(DocumentImportJob::getLeaseOwner, null)
                .set(DocumentImportJob::getLeaseUntil, null));
        retireJobArtifacts(job);
    }

    @Override
    public DocumentImportResourceScope describeKnowledgeBaseScope(String knowledgeBaseCode) {
        return resourceScope(requireKnowledgeBase(knowledgeBaseCode));
    }

    @Override
    @Transactional(readOnly = true)
    public List<PersonalJob> personalWork(DocumentImportAccessContext accessContext) {
        var access = requireAccessContext(accessContext);
        var jobs = jobRepository.selectList(new LambdaQueryWrapper<DocumentImportJob>()
                .eq(DocumentImportJob::getTenantId, access.tenantId())
                .eq(DocumentImportJob::getCreatedByActorId, access.actorId())
                .and(q -> q.notIn(DocumentImportJob::getStatus, "COMPLETED", "CANCELLED", "FAILED")
                        .or().ge(DocumentImportJob::getUpdateTime, java.time.LocalDateTime.now().minusDays(30))));
        var ids = jobs.stream().map(DocumentImportJob::getKnowledgeBaseId).filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return List.of();
        var bases = knowledgeBaseRepository.selectBatchIds(ids).stream().collect(java.util.stream.Collectors.toMap(
                KnowledgeBase::getId, java.util.function.Function.identity()));
        List<PersonalJob> result = new ArrayList<>();
        for (var job : jobs) {
            var kb = bases.get(job.getKnowledgeBaseId());
            if (kb == null || job.getVectorCollectionName() == null || job.getVectorCollectionName().isBlank()) continue;
            var scope = resourceScope(kb);
            if (!matches(job, access, kb, scope, kb.getVectorCollectionName())) continue;
            var updated = job.getUpdateTime() != null ? job.getUpdateTime() : job.getCreateTime();
            result.add(new PersonalJob(job.getJobId(), kb.getCode(), scope, job.getStatus(),
                    Integer.valueOf(1).equals(job.getAutoCommit()), Objects.requireNonNullElse(job.getAttemptCount(), 0),
                    updated.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()));
        }
        return result;
    }

    private static boolean matches(DocumentImportJob job, DocumentImportAccessContext access, KnowledgeBase kb,
                                   DocumentImportResourceScope scope, String collection) {
        return Objects.equals(access.actorId(), job.getCreatedByActorId())
                && Objects.equals(access.tenantId(), job.getTenantId())
                && Objects.equals(kb.getId(), job.getKnowledgeBaseId())
                && Objects.equals(kb.getCode(), job.getKnowledgeBaseCode())
                && Objects.equals(collection, job.getVectorCollectionName())
                && Objects.equals(scope.getWorkspaceId(), job.getWorkspaceId())
                && Objects.equals(scope.getProjectCode(), job.getProjectCode())
                && Objects.equals(scope.getScope(), job.getResourceScope());
    }

    @Override
    @Transactional(readOnly = true)
    public List<DocumentImportJobResponse> recent(String knowledgeBaseCode, DocumentImportAccessContext accessContext) {
        var access = requireAccessContext(accessContext);
        var kb = requireKnowledgeBase(knowledgeBaseCode);
        requireScopeAssertion(kb, access);
        var scope = resourceScope(kb);
        String collection = com.enterprise.ai.domain.KnowledgeBaseSettings.requireVectorCollectionName(kb);
        String project = scope.getProjectCode();
        var query = new LambdaQueryWrapper<DocumentImportJob>()
                .eq(DocumentImportJob::getTenantId, access.tenantId())
                .eq(DocumentImportJob::getCreatedByActorId, access.actorId())
                .eq(DocumentImportJob::getKnowledgeBaseId, kb.getId())
                .eq(DocumentImportJob::getKnowledgeBaseCode, kb.getCode())
                .eq(DocumentImportJob::getVectorCollectionName, collection)
                .eq(DocumentImportJob::getResourceScope, scope.getScope())
                .eq(DocumentImportJob::getWorkspaceId, scope.getWorkspaceId())
                .eq(project != null, DocumentImportJob::getProjectCode, project)
                .isNull(project == null, DocumentImportJob::getProjectCode)
                .orderByDesc(DocumentImportJob::getId).last("LIMIT 30");
        // Some DB collations compare case-insensitively. Use exact identity before releasing a filename.
        return jobRepository.selectList(query).stream().filter(job -> matches(job, access, kb, scope, collection))
                .map(job -> toResponse(job, null)).toList();
    }

    @Override
    public DocumentImportResourceScope describeJobScope(String jobId,
                                                        DocumentImportAccessContext accessContext) {
        DocumentImportJob job = requireJob(jobId, accessContext);
        return DocumentImportResourceScope.builder()
                .id(job.getKnowledgeBaseId())
                .workspaceId(job.getWorkspaceId())
                .projectCode(job.getProjectCode())
                .scope(job.getResourceScope())
                .build();
    }

    @Override
    public DocumentImportResourceScope describeFileScope(String fileId) {
        FileInfo file = fileInfoRepository.selectOne(
                new LambdaQueryWrapper<FileInfo>().eq(FileInfo::getFileId, fileId));
        if (file == null) {
            throw new IllegalArgumentException("文件不存在: " + fileId);
        }
        KnowledgeBase knowledgeBase = knowledgeBaseRepository.selectById(file.getKnowledgeBaseId());
        if (knowledgeBase == null) {
            throw new IllegalStateException("文件所属知识库不存在");
        }
        return resourceScope(knowledgeBase);
    }

    @Override
    public void dispatch(String jobId) {
        if (!properties.isEnabled()) {
            return;
        }
        try {
            taskExecutor.execute(() -> worker.process(jobId));
        } catch (RuntimeException e) {
            log.warn("文档导入任务无法排队: jobId={}", jobId, e);
        }
    }

    @Override
    public void dispatchPending() {
        if (!properties.isEnabled()) {
            return;
        }
        int recoveredParse = jobRepository.recoverExpiredParsingLeases();
        int failedIndex = jobRepository.failExpiredIndexingLeases();
        if (recoveredParse > 0 || failedIndex > 0) {
            log.warn("文档导入任务租约恢复: parse={}, indexFailed={}", recoveredParse, failedIndex);
        }
        List<String> jobIds = new ArrayList<>(jobRepository.findPendingParseJobIds(properties.getDispatchBatchSize()));
        jobIds.addAll(jobRepository.findPendingAutoCommitJobIds(properties.getDispatchBatchSize()));
        jobIds.stream().distinct().forEach(this::dispatch);
    }

    private DocumentImportJob baseJob(String jobId, String fileId, KnowledgeBase knowledgeBase, String fileName,
                                      DocumentFormat format, String contentType, Long fileSize, String sourceObjectKey,
                                      String sourceSha256, String chunkStrategy, Integer chunkSize, Integer chunkOverlap,
                                      boolean autoCommit, DocumentImportAccessContext accessContext) {
        DocumentImportJob job = new DocumentImportJob();
        job.setJobId(jobId);
        job.setFileId(fileId);
        job.setKnowledgeBaseId(knowledgeBase.getId());
        job.setKnowledgeBaseCode(knowledgeBase.getCode());
        job.setVectorCollectionName(com.enterprise.ai.domain.KnowledgeBaseSettings.requireVectorCollectionName(knowledgeBase));
        job.setTenantId(accessContext.tenantId().trim());
        job.setCreatedByActorId(accessContext.actorId().trim());
        job.setWorkspaceId(normalizeWorkspaceId(knowledgeBase.getWorkspaceId()));
        job.setProjectCode(normalizeProjectCode(knowledgeBase.getProjectCode()));
        job.setResourceScope(normalizeResourceScope(knowledgeBase.getScope()));
        job.setFileName(fileName);
        job.setFileType(format.getExtension());
        job.setContentType(normalizeContentType(contentType));
        job.setFileSize(fileSize == null ? 0L : fileSize);
        job.setSourceObjectKey(sourceObjectKey);
        job.setSourceSha256(sourceSha256);
        job.setProviderType(format.getProviderType().name());
        job.setStatus(DocumentImportJobStatus.QUEUED.name());
        job.setStage("QUEUED");
        job.setChunkStrategy(chunkStrategy);
        job.setChunkSize(chunkSize);
        job.setChunkOverlap(chunkOverlap);
        job.setAutoCommit(autoCommit ? 1 : 0);
        job.setAttemptCount(0);
        job.setMaxAttempts(properties.getMaxAttempts());
        return job;
    }

    private DocumentFormat detectStoredSource(FileInfo file) {
        DocumentParseRequest request = DocumentParseRequest.builder()
                .fileName(file.getFileName())
                .declaredContentType(file.getSourceContentType())
                .fileSize(file.getFileSize() == null ? 0L : file.getFileSize())
                .content(() -> artifactStore.open(file.getSourceObjectKey()))
                .build();
        return documentParseRouter.detect(request);
    }

    private ChunkPreviewResponse preview(DocumentImportJob job) {
        DocumentParseResult result;
        try (InputStream input = artifactStore.open(job.getParseArtifactObjectKey())) {
            result = objectMapper.readValue(input, DocumentParseResult.class);
        } catch (IOException e) {
            throw new IllegalStateException("无法读取已保存的解析结果", e);
        }
        // Preview must run the exact same clean/chunk stages as formal indexing.
        // In particular, Docling elements are chunked independently to preserve
        // their source anchors, which a flat split of normalizedText would lose.
        PipelineContext context = new PipelineContext();
        context.setFileId(job.getFileId());
        context.setFileName(job.getFileName());
        context.setRawText(result.getNormalizedText());
        context.setParsedDocument(result);
        context.setChunkStrategy(job.getChunkStrategy());
        context.setChunkSize(job.getChunkSize() == null ? 500 : job.getChunkSize());
        context.setChunkOverlap(job.getChunkOverlap() == null ? 50 : job.getChunkOverlap());
        textCleanStep.process(context);
        chunkStep.process(context);

        List<String> chunks = context.getChunks();
        List<DocumentChunkSource> sources = context.getChunkSources();
        List<ChunkPreviewResponse.ChunkItem> items = new ArrayList<>();
        for (int index = 0; index < chunks.size(); index++) {
            String chunk = chunks.get(index);
            DocumentChunkSource source = index < sources.size() ? sources.get(index) : null;
            items.add(new ChunkPreviewResponse.ChunkItem(
                    index,
                    chunk,
                    chunk.length(),
                    source == null ? null : source.getElementType(),
                    source == null ? null : source.getSectionPath(),
                    source == null ? null : writeSourceLocator(source)));
        }
        return new ChunkPreviewResponse(job.getFileName(), job.getChunkStrategy(), job.getChunkSize(),
                job.getChunkOverlap(), items.size(), items);
    }

    private DocumentImportJob requireJob(String jobId, DocumentImportAccessContext accessContext) {
        return requireJob(jobId, accessContext, false);
    }

    private DocumentImportJob requireJob(String jobId, DocumentImportAccessContext accessContext, boolean forUpdate) {
        DocumentImportAccessContext verifiedAccess = requireAccessContext(accessContext).identityOnly();
        DocumentImportJob job = jobRepository.selectOne(
                new LambdaQueryWrapper<DocumentImportJob>().eq(DocumentImportJob::getJobId, jobId)
                        .eq(DocumentImportJob::getTenantId, verifiedAccess.tenantId())
                        .eq(DocumentImportJob::getCreatedByActorId, verifiedAccess.actorId())
                        .last(forUpdate, "FOR UPDATE"));
        if (job == null
                || !Objects.equals(job.getTenantId(), verifiedAccess.tenantId())
                || !Objects.equals(job.getCreatedByActorId(), verifiedAccess.actorId())) {
            throw new IllegalArgumentException("文档导入任务不存在: " + jobId);
        }
        return job;
    }

    private void requireCurrentTarget(DocumentImportJob job) {
        String physical = job.getVectorCollectionName();
        if (physical == null || physical.isBlank()) {
            throw new IllegalStateException("任务缺少提交时的物理集合身份，请重新提交");
        }
        KnowledgeBase kb = job.getKnowledgeBaseId() == null ? null
                : knowledgeBaseRepository.selectById(job.getKnowledgeBaseId());
        if (kb == null || !Objects.equals(kb.getCode(), job.getKnowledgeBaseCode())
                || !Objects.equals(kb.getVectorCollectionName(), physical)) {
            throw new IllegalStateException("原知识库已删除或物理集合已变化，请重新提交任务");
        }
        if (job.getReplaceFileId() != null) {
            var original = fileInfoRepository.selectOne(new LambdaQueryWrapper<FileInfo>().eq(FileInfo::getFileId, job.getReplaceFileId()));
            requireReplacementFile(job, original);
        }
    }

    private void persistSubmittedJob(DocumentImportJob job) {
        // Remote source upload has finished. Lock only during final identity checks and database submission.
        submission.executeWithoutResult(status -> {
            var kb = knowledgeBaseRepository.lockById(job.getKnowledgeBaseId());
            if (kb == null || !Objects.equals(kb.getCode(), job.getKnowledgeBaseCode())
                    || !Objects.equals(kb.getVectorCollectionName(), job.getVectorCollectionName())) {
                throw new IllegalStateException("原知识库身份已变化，请重新提交任务");
            }
            if (fileInfoRepository.lockByFileId(job.getFileId()) != null) {
                throw new IllegalStateException("fileId 已存在: " + job.getFileId());
            }
            if (jobRepository.selectCount(new LambdaQueryWrapper<DocumentImportJob>().eq(DocumentImportJob::getFileId, job.getFileId())
                    .notIn(DocumentImportJob::getStatus, "COMPLETED", "CANCELLED")) > 0) {
                throw new IllegalStateException("fileId 仍有未退场的导入任务: " + job.getFileId());
            }
            if (job.getReplaceFileId() != null) requireReplacementFile(job, fileInfoRepository.lockByFileId(job.getReplaceFileId()));
            artifactStore.retain(job.getSourceObjectKey());
            if (jobRepository.insert(job) != 1) throw new IllegalStateException("无法保存导入任务");
        });
    }

    private void requireReplacementFile(DocumentImportJob job, FileInfo original) {
        if (job.getReplaceFileRowId() == null || original == null
                || !original.hasRecordIdentity(job.getReplaceFileRowId(), job.getReplaceFileGeneration())
                || !Objects.equals(original.getKnowledgeBaseId(), job.getKnowledgeBaseId())) {
            throw new IllegalStateException("原文件已删除、重建或缺少提交快照，请重新提交解析任务");
        }
    }

    private KnowledgeBase requireKnowledgeBase(String knowledgeBaseCode) {
        if (knowledgeBaseCode == null || knowledgeBaseCode.isBlank()) {
            throw new IllegalArgumentException("知识库编码不能为空");
        }
        KnowledgeBase knowledgeBase = knowledgeBaseRepository.selectOne(
                new LambdaQueryWrapper<KnowledgeBase>().eq(KnowledgeBase::getCode, knowledgeBaseCode));
        if (knowledgeBase == null) {
            throw new IllegalArgumentException("知识库不存在: " + knowledgeBaseCode);
        }
        return knowledgeBase;
    }

    private DocumentImportAccessContext requireAccessContext(DocumentImportAccessContext accessContext) {
        if (accessContext == null
                || invalidIdentity(accessContext.tenantId(), 96)
                || invalidIdentity(accessContext.actorId(), 128)) {
            throw new IllegalArgumentException("文档导入需要已验证的 Control 身份");
        }
        return new DocumentImportAccessContext(
                accessContext.tenantId().trim(),
                accessContext.actorId().trim(),
                accessContext.workspaceId(),
                accessContext.projectCode(),
                accessContext.scope());
    }

    private void requireScopeAssertion(KnowledgeBase knowledgeBase, DocumentImportAccessContext accessContext) {
        DocumentImportResourceScope actual = resourceScope(knowledgeBase);
        if (accessContext.workspaceId() == null || accessContext.workspaceId().isBlank()
                || accessContext.scope() == null || accessContext.scope().isBlank()
                || ("PROJECT".equals(actual.getScope())
                    && (accessContext.projectCode() == null || accessContext.projectCode().isBlank()))) {
            throw new IllegalArgumentException("知识库授权作用域不能为空");
        }
        String assertedScope = normalizeResourceScope(accessContext.scope());
        String assertedWorkspace = normalizeWorkspaceId(accessContext.workspaceId());
        String assertedProject = normalizeProjectCode(accessContext.projectCode());
        if (!Objects.equals(actual.getScope(), assertedScope)
                || !Objects.equals(actual.getWorkspaceId(), assertedWorkspace)
                || !Objects.equals(actual.getProjectCode(), assertedProject)) {
            throw new IllegalArgumentException("知识库授权作用域已变化，请刷新后重试");
        }
    }

    private static DocumentImportResourceScope resourceScope(KnowledgeBase knowledgeBase) {
        return DocumentImportResourceScope.builder()
                .id(knowledgeBase.getId())
                .workspaceId(normalizeWorkspaceId(knowledgeBase.getWorkspaceId()))
                .projectCode(normalizeProjectCode(knowledgeBase.getProjectCode()))
                .scope(normalizeResourceScope(knowledgeBase.getScope()))
                .build();
    }

    private static boolean invalidIdentity(String value, int maxLength) {
        return value == null || value.isBlank() || value.length() > maxLength
                || value.chars().anyMatch(Character::isISOControl);
    }

    private static String normalizeChunkStrategy(String value) {
        String normalized = defaultString(value, "fixed_length").trim().toLowerCase(Locale.ROOT);
        if (!CHUNK_STRATEGIES.contains(normalized)) {
            throw new IllegalArgumentException("chunkStrategy 仅支持 fixed_length、paragraph 或 semantic");
        }
        return normalized;
    }

    private static int normalizeChunkSize(Integer value) {
        int normalized = value == null ? 500 : value;
        if (normalized < MIN_CHUNK_SIZE || normalized > MAX_CHUNK_SIZE) {
            throw new IllegalArgumentException("chunkSize 必须在 100 到 4000 之间");
        }
        return normalized;
    }

    private static int normalizeChunkOverlap(Integer value, int chunkSize) {
        int normalized = value == null ? 50 : value;
        if (normalized < 0 || normalized > MAX_CHUNK_OVERLAP || normalized >= chunkSize) {
            throw new IllegalArgumentException("chunkOverlap 必须在 0 到 1000 之间且小于 chunkSize");
        }
        return normalized;
    }

    private static String normalizeWorkspaceId(String value) {
        return value == null || value.isBlank() ? "default" : value.trim();
    }

    private static String normalizeProjectCode(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String normalizeResourceScope(String value) {
        String normalized = value == null || value.isBlank()
                ? "WORKSPACE"
                : value.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("SHARED", "WORKSPACE", "PROJECT", "RESOURCE").contains(normalized)) {
            throw new IllegalArgumentException("知识库 scope 仅支持 SHARED、WORKSPACE、PROJECT 或 RESOURCE");
        }
        return normalized;
    }

    private String writeSourceLocator(DocumentChunkSource source) {
        if (source.getSourceLocator() == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(source.getSourceLocator());
        } catch (IOException e) {
            throw new IllegalStateException("无法序列化预览来源定位", e);
        }
    }

    private String sha256(MultipartFile file) {
        try (InputStream input = file.getInputStream()) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8_192];
            for (int read; (read = input.read(buffer)) >= 0; ) {
                digest.update(buffer, 0, read);
            }
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("无法计算上传文件摘要", e);
        }
    }

    private void dispatchAfterCommit(String jobId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatch(jobId);
                }
            });
        } else {
            dispatch(jobId);
        }
    }

    private DocumentImportJobResponse toResponse(DocumentImportJob job, ChunkPreviewResponse preview) {
        return DocumentImportJobResponse.builder()
                .jobId(job.getJobId())
                .fileId(job.getFileId())
                .replaceFileId(job.getReplaceFileId())
                .knowledgeBaseCode(job.getKnowledgeBaseCode())
                .fileName(job.getFileName())
                .fileType(job.getFileType())
                .providerType(job.getProviderType())
                .providerVersion(job.getProviderVersion())
                .status(job.getStatus())
                .stage(job.getStage())
                .attemptCount(job.getAttemptCount())
                .maxAttempts(job.getMaxAttempts())
                .autoCommit(job.getAutoCommit() != null && job.getAutoCommit() == 1)
                .errorCode(job.getErrorCode())
                .errorMessage(job.getErrorMessage())
                .parsedAt(job.getParsedAt())
                .completedAt(job.getCompletedAt())
                .createTime(job.getCreateTime())
                .updateTime(job.getUpdateTime())
                .preview(preview)
                .build();
    }

    private static String sourceObjectKey(String jobId) {
        return "knowledge-document-import/" + jobId + "/source/original";
    }

    private static String defaultString(String value, String defaultValue) {
        return value == null || value.isBlank() ? defaultValue : value;
    }

    private static String normalizeContentType(String contentType) {
        return contentType == null || contentType.isBlank() ? "application/octet-stream" : contentType;
    }

    private void retireArtifactQuietly(String objectKey) {
        try {
            artifactStore.retire(objectKey);
        } catch (Exception cleanupFailure) {
            log.warn("未关联工件的退场登记暂未完成: key={}, errorType={}", objectKey, cleanupFailure.getClass().getSimpleName());
        }
    }

    private void retireJobArtifacts(DocumentImportJob job) {
        artifactStore.retire(job.getSourceObjectKey());
        artifactStore.retire(job.getParseArtifactObjectKey());
    }
}
