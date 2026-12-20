package com.enterprise.ai.document;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Persistent document workspace domain service isolated by verified
 * {@code (tenantId, source, userId, projectCode)} across sessions and Agents.
 */
@Service
public class DocumentWorkspaceService {

    public static final String SOURCE_PLATFORM = "PLATFORM";
    public static final String SOURCE_EMBED_SESSION = "EMBED_SESSION";
    public static final String PERSONAL_PROJECT_CODE = "_personal";

    private static final int MAX_TENANT_ID_LENGTH = 96;
    private static final int MAX_USER_ID_LENGTH = 128;
    private static final int MAX_PROJECT_CODE_LENGTH = 96;
    private static final int MAX_DOC_ID_LENGTH = 64;
    private static final int MAX_TITLE_LENGTH = 255;
    private static final int MAX_LABEL_LENGTH = 128;
    private static final int MAX_EXTERNAL_REF_LENGTH = 512;

    private final DocumentWorkspaceRepository repository;
    private final DocumentContentValidator contentValidator;
    private final PdfEngine pdf;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate writeTx;
    private final TransactionTemplate requiresNewWriteTx;
    private final TransactionTemplate readTx;

    @Autowired
    public DocumentWorkspaceService(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager,
            ObjectMapper objectMapper,
            @Value("${reachai.document.max-content-bytes:12582912}") int maxContentBytes,
            @Value("${reachai.document.pdf.python:${REACHAI_PDF_PYTHON:}}") String interpreter,
            @Value("${reachai.document.pdf.font:${REACHAI_PDF_FONT:}}") String font) {
        Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        Objects.requireNonNull(transactionManager, "transactionManager must not be null");
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.repository = new DocumentWorkspaceRepository(jdbcTemplate);
        this.pdf = new PdfEngine(this.objectMapper, interpreter, font);
        this.contentValidator = new DocumentContentValidator(this.objectMapper, maxContentBytes);

        this.writeTx = new TransactionTemplate(transactionManager);
        this.writeTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);

        this.requiresNewWriteTx = new TransactionTemplate(transactionManager);
        this.requiresNewWriteTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_SUPPORTS);
        this.readTx.setReadOnly(true);
    }

    public DocumentWorkspaceService(JdbcTemplate jdbcTemplate, PlatformTransactionManager transactionManager,
                                    ObjectMapper objectMapper, int maxContentBytes) {
        this(jdbcTemplate, transactionManager, objectMapper, maxContentBytes, "", "");
    }

    public DocumentWorkspaceService(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager,
            ObjectMapper objectMapper) {
        this(jdbcTemplate, transactionManager, objectMapper, DocumentContentValidator.DEFAULT_MAX_CONTENT_BYTES);
    }

    public DocumentWorkspaceService(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager) {
        this(jdbcTemplate, transactionManager, new ObjectMapper(), DocumentContentValidator.DEFAULT_MAX_CONTENT_BYTES);
    }

    public Object execute(
            String source,
            String tenantId,
            String userId,
            String projectCode,
            JsonNode command) {
        DocumentWorkspaceRepository.IdentityScope scope = validateIdentity(source, tenantId, userId, projectCode);
        if (command == null || !command.isObject()) {
            throw badRequest("command 必须为 JSON 对象");
        }

        JsonNode actionNode = command.get("action");
        if (actionNode == null || !actionNode.isTextual()) {
            throw badRequest("command.action 必须为大写枚举字符串");
        }
        String action = actionNode.asText();

        try {
            return switch (action) {
                case "LIST" -> handleList(scope);
                case "GET" -> handleGet(scope, command);
                case "CREATE", "PDF_CREATE" -> handleCreate(scope, command);
                case "SAVE" -> handleSave(scope, command, false);
                case "PDF_PAGE", "PDF_PREVIEW", "PDF_APPLY", "PDF_RESTORE" -> handlePdf(scope, command, action);
                case "HISTORY" -> handleHistory(scope, command);
                case "VERSION" -> handleVersion(scope, command);
                default -> throw badRequest("不支持的文档操作 action: " + action);
            };
        } catch (ResponseStatusException expected) {
            throw expected;
        } catch (DataAccessResourceFailureException
                 | CannotCreateTransactionException
                 | QueryTimeoutException unavailable) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "文档存储服务暂时不可用",
                    unavailable);
        }
    }

    private Map<String, Object> handleList(DocumentWorkspaceRepository.IdentityScope scope) {
        List<DocumentWorkspaceRepository.DocMetaRow> rows =
                Objects.requireNonNullElse(readTx.execute(status -> repository.listSummaries(scope)), List.of());
        List<Map<String, Object>> documents = new ArrayList<>(rows.size());
        for (DocumentWorkspaceRepository.DocMetaRow row : rows) {
            documents.add(toSummaryMap(
                    row.id(),
                    row.title(),
                    row.currentRevision(),
                    row.updatedAt(),
                    row.label(),
                    row.externalRef()));
        }
        return Collections.singletonMap("documents", Collections.unmodifiableList(documents));
    }

    private Map<String, Object> handleGet(DocumentWorkspaceRepository.IdentityScope scope, JsonNode command) {
        String id = DocumentContentValidator.requireNonBlankSingleLine(command.get("id"), "id", MAX_DOC_ID_LENGTH);
        DocumentWorkspaceRepository.DocFullRow row = readTx.execute(status -> repository.findById(scope, id));
        if (row == null) {
            throw notFound("文档不存在");
        }
        return toDocMap(
                row.id(),
                row.title(),
                row.currentRevision(),
                row.updatedAt(),
                row.label(),
                row.externalRef(),
                parseStoredContent(row.contentJson()));
    }

    private Map<String, Object> handleCreate(DocumentWorkspaceRepository.IdentityScope scope, JsonNode command) {
        String title = DocumentContentValidator.requireNonBlankSingleLine(
                command.get("title"), "title", MAX_TITLE_LENGTH);
        String externalRef = parseOptionalExternalRef(command.get("externalRef"));
        JsonNode content = command.get("content");
        if ("PDF_CREATE".equals(command.path("action").asText()) != PdfEngine.isPdf(content))
            throw badRequest("请使用 PDF 导入命令创建 PDF 草稿");
        DocumentContentValidator.ValidatedContent validatedContent =
                contentValidator.validateAndSerialize(PdfEngine.isPdf(content) ? pdf.inspect(content) : content);

        if (externalRef == null) {
            String docId = UUID.randomUUID().toString();
            String externalRefHash = DocumentContentValidator.sha256Hex("doc:" + docId);
            Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
            writeTx.executeWithoutResult(status -> repository.insertDocumentAndInitialVersion(
                    scope, docId, null, externalRefHash, title, validatedContent, now));
            return toDocMap(docId, title, 1, now, null, null, validatedContent.node());
        }

        String externalRefHash = DocumentContentValidator.sha256Hex("ref:" + externalRef);
        for (int attempt = 0; attempt < 4; attempt++) {
            DocumentWorkspaceRepository.DocFullRow existing =
                    readTx.execute(status -> repository.findByExternalRef(scope, externalRef, externalRefHash));
            if (existing != null) {
                return toDocMapFromRow(existing);
            }

            String candidateId = UUID.randomUUID().toString();
            Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
            try {
                requiresNewWriteTx.executeWithoutResult(status -> repository.insertDocumentAndInitialVersion(
                        scope, candidateId, externalRef, externalRefHash, title, validatedContent, now));
                return toDocMap(candidateId, title, 1, now, null, externalRef, validatedContent.node());
            } catch (DuplicateKeyException | ConcurrencyFailureException concurrentCreateContention) {
                DocumentWorkspaceRepository.DocFullRow winner =
                        readTx.execute(status -> repository.findByExternalRef(scope, externalRef, externalRefHash));
                if (winner != null) {
                    return toDocMapFromRow(winner);
                }
                if (attempt + 1 < 4) {
                    try {
                        Thread.sleep(5L * (attempt + 1));
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }
        throw conflict("文档关联创建并发冲突，请重试");
    }

    private Object handlePdf(DocumentWorkspaceRepository.IdentityScope scope, JsonNode command, String action) {
        if ("PDF_PAGE".equals(action)) {
            var stored = handleVersion(scope, command);
            return pdf.page((JsonNode) stored.get("content"), requirePositiveInt(command.get("page"), "page"));
        }
        int revision = requirePositiveInt(command.get("baseRevision"), "baseRevision");
        var current = handleGet(scope, command);
        if (!Integer.valueOf(revision).equals(current.get("revision"))) throw conflict("草稿已更新，请重新打开");
        JsonNode source = (JsonNode) current.get("content");
        if (!PdfEngine.isPdf(source)) throw badRequest("当前文档不是 PDF");
        var next = objectMapper.createObjectNode();
        next.put("id", (String) current.get("id")).put("baseRevision", revision);
        if ("PDF_RESTORE".equals(action)) {
            int old = requirePositiveInt(command.get("revision"), "revision");
            if (old >= revision) throw badRequest("请选择较早的版本");
            var version = handleVersion(scope, command);
            JsonNode prior = (JsonNode) version.get("content");
            if (!PdfEngine.isPdf(prior)) throw badRequest("历史版本不是 PDF");
            next.put("label", "恢复 PDF V" + old);
            next.set("content", prior);
        } else {
            int page = requirePositiveInt(command.get("page"), "page");
            if ("PDF_PREVIEW".equals(action)) return pdf.edit(source, page, command, null);
            // Verification runs outside the transaction. updateDocumentAndInsertVersion
            // checks the revision again when committing the verified bytes.
            ObjectNode target = source.deepCopy();
            pdf.edit(source, page, command, target);
            for (String field : List.of("suggestions", "comments")) {
                if (!command.path(field).isArray()) throw badRequest("请提交完整的审阅记录");
                target.set(field, command.get(field));
            }
            next.put("label", "PDF 第 " + page + " 页改字");
            next.set("content", target);
        }
        return handleSave(scope, next, true);
    }

    private void verifyOrdinarySave(JsonNode previous, JsonNode next) {
        if (!PdfEngine.isPdf(previous) && !PdfEngine.isPdf(next)) return;
        if (!PdfEngine.isPdf(previous) || !PdfEngine.isPdf(next)
                || !previous.path("originalPdf").equals(next.path("originalPdf"))
                || !previous.path("blocks").equals(next.path("blocks"))
                || !next.path("suggestions").isArray() || !next.path("comments").isArray()
                || next.size() != 5)
            throw badRequest("PDF 正文只能通过核验后的单处修改或版本恢复更新");
    }

    private Map<String, Object> handleSave(DocumentWorkspaceRepository.IdentityScope scope, JsonNode command, boolean verifiedPdf) {
        String id = DocumentContentValidator.requireNonBlankSingleLine(command.get("id"), "id", MAX_DOC_ID_LENGTH);
        int baseRevision = requirePositiveInt(command.get("baseRevision"), "baseRevision");
        String optionalTitle = parseOptionalNonBlankTitle(command.get("title"));
        String optionalLabel = parseOptionalLabel(command.get("label"));
        DocumentContentValidator.ValidatedContent validatedContent =
                contentValidator.validateAndSerialize(command.get("content"));

        try {
            return writeTx.execute(status -> {
                DocumentWorkspaceRepository.DocFullRow current = repository.findById(scope, id);
                if (current == null) {
                    throw notFound("文档不存在");
                }
                if (current.currentRevision() != baseRevision) {
                    throw conflict("文档版本冲突：当前版本为 " + current.currentRevision()
                            + "，请求 baseRevision 为 " + baseRevision);
                }
                if (current.currentRevision() == Integer.MAX_VALUE) {
                    throw conflict("文档版本号已达上限");
                }
                if (!verifiedPdf && (PdfEngine.isPdf(validatedContent.node()) || current.contentJson().contains("\"pdf-v1\""))) {
                    verifyOrdinarySave(parseStoredContent(current.contentJson()), validatedContent.node());
                }
                int newRevision = baseRevision + 1;
                String effectiveTitle = optionalTitle != null ? optionalTitle : current.title();
                Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
                if (!now.isAfter(current.updatedAt())) {
                    now = current.updatedAt().plusMillis(1);
                }
                boolean updated = repository.updateDocumentAndInsertVersion(
                        scope,
                        id,
                        baseRevision,
                        newRevision,
                        effectiveTitle,
                        optionalLabel,
                        validatedContent,
                        now);
                if (!updated) {
                    throw conflict("文档已被并发更新，请刷新最新版本后重试");
                }
                return toDocMap(
                        id,
                        effectiveTitle,
                        newRevision,
                        now,
                        optionalLabel,
                        current.externalRef(),
                        validatedContent.node());
            });
        } catch (DuplicateKeyException | ConcurrencyFailureException versionConflict) {
            throw conflict("文档版本已被并发写入，请刷新最新版本后重试");
        }
    }

    private Map<String, Object> handleHistory(DocumentWorkspaceRepository.IdentityScope scope, JsonNode command) {
        String id = DocumentContentValidator.requireNonBlankSingleLine(command.get("id"), "id", MAX_DOC_ID_LENGTH);
        return readTx.execute(status -> {
            DocumentWorkspaceRepository.DocMetaRow meta = repository.findMetaById(scope, id);
            if (meta == null) {
                throw notFound("文档不存在");
            }
            List<DocumentWorkspaceRepository.VersionSummaryRow> rows = repository.listVersions(id);
            List<Map<String, Object>> versions = new ArrayList<>(rows.size());
            for (DocumentWorkspaceRepository.VersionSummaryRow row : rows) {
                versions.add(toSummaryMap(
                        meta.id(),
                        row.title(),
                        row.revision(),
                        row.createdAt(),
                        row.label(),
                        meta.externalRef()));
            }
            return Collections.singletonMap("versions", Collections.unmodifiableList(versions));
        });
    }

    private Map<String, Object> handleVersion(DocumentWorkspaceRepository.IdentityScope scope, JsonNode command) {
        String id = DocumentContentValidator.requireNonBlankSingleLine(command.get("id"), "id", MAX_DOC_ID_LENGTH);
        int revision = requirePositiveInt(command.get("revision"), "revision");
        return readTx.execute(status -> {
            DocumentWorkspaceRepository.DocMetaRow meta = repository.findMetaById(scope, id);
            if (meta == null) {
                throw notFound("文档不存在");
            }
            DocumentWorkspaceRepository.VersionFullRow version = repository.findVersion(id, revision);
            if (version == null) {
                throw notFound("文档历史版本不存在: " + revision);
            }
            return toDocMap(
                    meta.id(),
                    version.title(),
                    version.revision(),
                    version.createdAt(),
                    version.label(),
                    meta.externalRef(),
                    parseStoredContent(version.contentJson()));
        });
    }

    private static DocumentWorkspaceRepository.IdentityScope validateIdentity(
            String source,
            String tenantId,
            String userId,
            String projectCode) {
        String cleanSource = requireIdentitySegment(source, "source", 32);
        if (!SOURCE_PLATFORM.equals(cleanSource) && !SOURCE_EMBED_SESSION.equals(cleanSource)) {
            throw forbidden("非法的身份来源: " + cleanSource);
        }
        String cleanTenant = requireIdentitySegment(tenantId, "tenantId", MAX_TENANT_ID_LENGTH);
        String cleanUser = requireIdentitySegment(userId, "userId", MAX_USER_ID_LENGTH);
        String cleanProject = requireIdentitySegment(projectCode, "projectCode", MAX_PROJECT_CODE_LENGTH);

        if (SOURCE_PLATFORM.equals(cleanSource) && !PERSONAL_PROJECT_CODE.equals(cleanProject)) {
            throw forbidden("平台身份的 projectCode 必须固定为 _personal");
        }
        if (SOURCE_EMBED_SESSION.equals(cleanSource) && PERSONAL_PROJECT_CODE.equals(cleanProject)) {
            throw forbidden("嵌入会话身份禁止访问 _personal 项目空间");
        }
        return DocumentWorkspaceRepository.IdentityScope.of(cleanSource, cleanTenant, cleanUser, cleanProject);
    }

    private static String requireIdentitySegment(String raw, String name, int maxLength) {
        if (raw == null) {
            throw forbidden("缺少受验证身份字段: " + name);
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > maxLength || DocumentContentValidator.containsControlChars(trimmed)) {
            throw forbidden("非法的受验证身份字段: " + name);
        }
        return trimmed;
    }

    private static int requirePositiveInt(JsonNode node, String fieldName) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToInt()) {
            throw badRequest(fieldName + " 必须为正整数");
        }
        int value = node.intValue();
        if (value < 1) {
            throw badRequest(fieldName + " 必须大于等于 1");
        }
        return value;
    }

    private static String parseOptionalNonBlankTitle(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        return DocumentContentValidator.requireNonBlankSingleLine(node, "title", MAX_TITLE_LENGTH);
    }

    private static String parseOptionalLabel(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw badRequest("label 必须为字符串");
        }
        String trimmed = node.asText().trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > MAX_LABEL_LENGTH || DocumentContentValidator.containsControlChars(trimmed)) {
            throw badRequest("label 长度或字符非法");
        }
        return trimmed;
    }

    private static String parseOptionalExternalRef(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw badRequest("externalRef 必须为字符串");
        }
        String trimmed = node.asText().trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > MAX_EXTERNAL_REF_LENGTH || DocumentContentValidator.containsControlChars(trimmed)) {
            throw badRequest("externalRef 长度或字符非法");
        }
        return trimmed;
    }

    private JsonNode parseStoredContent(String contentJson) {
        try {
            return objectMapper.readTree(contentJson);
        } catch (JsonProcessingException corrupted) {
            throw new IllegalStateException("持久化文档内容 JSON 解析失败", corrupted);
        }
    }

    private Map<String, Object> toDocMapFromRow(DocumentWorkspaceRepository.DocFullRow row) {
        return toDocMap(
                row.id(),
                row.title(),
                row.currentRevision(),
                row.updatedAt(),
                row.label(),
                row.externalRef(),
                parseStoredContent(row.contentJson()));
    }

    private static Map<String, Object> toSummaryMap(
            String id,
            String title,
            int revision,
            Instant updatedAt,
            String label,
            String externalRef) {
        Map<String, Object> map = new LinkedHashMap<>(6);
        map.put("id", id);
        map.put("title", title);
        map.put("revision", revision);
        map.put("updatedAt", updatedAt.truncatedTo(ChronoUnit.MILLIS).toString());
        if (label != null && !label.isEmpty()) {
            map.put("label", label);
        }
        if (externalRef != null && !externalRef.isEmpty()) {
            map.put("externalRef", externalRef);
        }
        return Collections.unmodifiableMap(map);
    }

    private static Map<String, Object> toDocMap(
            String id,
            String title,
            int revision,
            Instant updatedAt,
            String label,
            String externalRef,
            JsonNode content) {
        Map<String, Object> map = new LinkedHashMap<>(7);
        map.put("id", id);
        map.put("title", title);
        map.put("revision", revision);
        map.put("updatedAt", updatedAt.truncatedTo(ChronoUnit.MILLIS).toString());
        if (label != null && !label.isEmpty()) {
            map.put("label", label);
        }
        if (externalRef != null && !externalRef.isEmpty()) {
            map.put("externalRef", externalRef);
        }
        map.put("content", content);
        return Collections.unmodifiableMap(map);
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException forbidden(String message) {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, message);
    }

    private static ResponseStatusException notFound(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
}
