package com.enterprise.ai.internal;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.pipeline.document.DocumentParseErrorCode;
import com.enterprise.ai.pipeline.document.DocumentParseException;
import com.enterprise.ai.pipeline.document.DocumentParseRequest;
import com.enterprise.ai.pipeline.document.DocumentParseResult;
import com.enterprise.ai.pipeline.document.DocumentParseRouter;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.ByteArrayInputStream;
import java.util.Base64;
import java.util.Locale;

/**
 * Ephemeral in-memory document parsing API for Runtime Workflow DOCUMENT_EXTRACT nodes.
 * Reuses Knowledge's deterministic {@link DocumentParseRouter} (JavaFast / Docling) without
 * persisting files or creating knowledge base documents.
 */
@RestController
@RequestMapping("/internal/knowledge/documents")
public class KnowledgeDocumentParseInternalController {

    static final int MAX_DECODED_BYTES = 12 * 1024 * 1024;
    private static final int MAX_BASE64_CHARS = (MAX_DECODED_BYTES / 3 + 2) * 4;

    private final DocumentParseRouter documentParseRouter;

    public KnowledgeDocumentParseInternalController(DocumentParseRouter documentParseRouter) {
        this.documentParseRouter = documentParseRouter;
    }

    @PostMapping("/parse-ephemeral")
    public ApiResult<EphemeralParseData> parseEphemeral(@RequestBody EphemeralParseRequest request) {
        if (request == null || !StringUtils.hasText(request.base64())) {
            return ApiResult.fail(400, "文档内容不能为空");
        }
        String compact = request.base64().replaceAll("\\s+", "");
        if (compact.isEmpty()) {
            return ApiResult.fail(400, "文档内容不能为空");
        }
        if (compact.length() > MAX_BASE64_CHARS) {
            return ApiResult.fail(4130, "文档体积超出上限（最大 12MB）");
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(compact);
        } catch (IllegalArgumentException ex) {
            return ApiResult.fail(400, "文档 Base64 编码无效");
        }
        if (decoded.length == 0) {
            return ApiResult.fail(400, "文档内容不能为空");
        }
        if (decoded.length > MAX_DECODED_BYTES) {
            return ApiResult.fail(4130, "文档体积超出上限（最大 12MB）");
        }

        String contentType = StringUtils.hasText(request.contentType())
                ? request.contentType().trim()
                : "application/octet-stream";
        String fileName = resolveFileName(request.fileName(), contentType);

        DocumentParseRequest parseRequest = DocumentParseRequest.builder()
                .fileName(fileName)
                .declaredContentType(contentType)
                .fileSize(decoded.length)
                .content(() -> new ByteArrayInputStream(decoded))
                .build();

        try {
            DocumentParseResult parsed = documentParseRouter.parse(parseRequest);
            String format = parsed.getFormat() == null ? null : parsed.getFormat().name();
            String provider = parsed.getProviderType() == null ? null : parsed.getProviderType().name();
            int elementCount = parsed.getElements() == null ? 0 : parsed.getElements().size();
            return ApiResult.ok(new EphemeralParseData(
                    parsed.getNormalizedText(),
                    parsed.getMarkdown(),
                    format,
                    provider,
                    elementCount));
        } catch (DocumentParseException ex) {
            String message = StringUtils.hasText(ex.getMessage()) ? ex.getMessage() : "文档解析失败";
            return ApiResult.fail(mapParseErrorCode(ex), message);
        }
    }

    static int mapParseErrorCode(DocumentParseException ex) {
        if (ex == null) {
            return 400;
        }
        DocumentParseErrorCode code = ex.getErrorCode();
        if (code != null) {
            return switch (code) {
                case DOCLING_DISABLED -> 5031;
                case DOCLING_TIMEOUT, DOCLING_UNAVAILABLE -> 5032;
                case FILE_TOO_LARGE -> 4130;
                default -> 400;
            };
        }
        String msg = ex.getMessage() == null ? "" : ex.getMessage().toUpperCase(Locale.ROOT);
        if (msg.contains("DOCLING_DISABLED")) return 5031;
        if (msg.contains("DOCLING_TIMEOUT") || msg.contains("DOCLING_UNAVAILABLE")) return 5032;
        if (msg.contains("FILE_TOO_LARGE")) return 4130;
        return 400;
    }

    static String resolveFileName(String requestedFileName, String contentType) {
        if (StringUtils.hasText(requestedFileName)) {
            String trimmed = requestedFileName.trim();
            int slash = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
            String base = slash >= 0 ? trimmed.substring(slash + 1) : trimmed;
            if (StringUtils.hasText(base) && base.contains(".")) {
                return base;
            }
        }
        return "document." + extensionFromContentType(contentType);
    }

    private static String extensionFromContentType(String contentType) {
        String lower = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        int semi = lower.indexOf(';');
        if (semi >= 0) {
            lower = lower.substring(0, semi).trim();
        }
        return switch (lower) {
            case "application/pdf" -> "pdf";
            case "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx";
            case "application/msword" -> "doc";
            case "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx";
            case "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx";
            case "image/png" -> "png";
            case "image/jpeg", "image/jpg" -> "jpg";
            case "image/webp" -> "webp";
            case "image/bmp" -> "bmp";
            case "image/tiff" -> "tiff";
            case "text/csv", "application/csv" -> "csv";
            case "text/markdown" -> "md";
            default -> "txt";
        };
    }

    public record EphemeralParseRequest(
            String fileName,
            String contentType,
            String base64) {
    }

    public record EphemeralParseData(
            String normalizedText,
            String markdown,
            String format,
            String providerType,
            int elementCount) {
    }
}
