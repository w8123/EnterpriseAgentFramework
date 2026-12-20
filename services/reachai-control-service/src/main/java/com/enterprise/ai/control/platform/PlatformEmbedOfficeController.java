package com.enterprise.ai.control.platform;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.runtime.RuntimeOfficeGateway;
import com.enterprise.ai.control.runtime.RuntimeOfficeGateway.GatewayResult;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.Set;

@RestController
@RequestMapping("/api/embed")
public class PlatformEmbedOfficeController {

    private static final String IDENTITY_SOURCE = "EMBED_SESSION";
    private static final String DEFAULT_TENANT_ID = "default";
    private static final int MAX_FILE_NAME_LENGTH = 120;
    private static final int MAX_UPLOAD_BYTES = 4 * 1024 * 1024;
    private static final int READ_BUFFER_BYTES = 8192;
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(
            "xlsx", "docx", "pptx", "csv", "txt", "json", "png", "pdf");

    private final PlatformEmbedTokenService tokenService;
    private final PlatformEmbedSessionService sessionService;
    private final PlatformEmbedChatEventService chatEventService;
    private final RuntimeOfficeGateway officeGateway;

    private record SessionContext(
            String projectCode,
            String agentId,
            String sessionId,
            String tenantId,
            String userId,
            long epoch) {
    }

    public PlatformEmbedOfficeController(
            PlatformEmbedTokenService tokenService,
            PlatformEmbedSessionService sessionService,
            PlatformEmbedChatEventService chatEventService,
            RuntimeOfficeGateway officeGateway) {
        this.tokenService = tokenService;
        this.sessionService = sessionService;
        this.chatEventService = chatEventService;
        this.officeGateway = officeGateway;
    }

    @GetMapping("/chat/sessions/{sessionId}/files")
    public ResponseEntity<ApiResult<JsonNode>> listFiles(
            @PathVariable String sessionId,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        try {
            SessionContext context = resolveSessionContext(sessionId, authorization);
            if (context == null) {
                return errorResponse(HttpStatus.FORBIDDEN);
            }
            GatewayResult result = officeGateway.list(
                    context.projectCode(),
                    context.agentId(),
                    context.sessionId(),
                    context.epoch(),
                    IDENTITY_SOURCE,
                    context.tenantId(),
                    context.userId());
            if (!result.isSuccess()) {
                return errorResponse(mapUpstreamStatus(result.statusCode()));
            }
            JsonNode body = result.body();
            if (!body.isArray()) {
                return errorResponse(HttpStatus.BAD_GATEWAY);
            }
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(body));
        } catch (PlatformEmbedTokenException tokenException) {
            return errorResponse(HttpStatus.UNAUTHORIZED);
        } catch (ResponseStatusException statusException) {
            return errorResponse(statusException.getStatusCode());
        } catch (IllegalArgumentException invalidArgument) {
            return errorResponse(HttpStatus.BAD_REQUEST);
        } catch (IllegalStateException illegalState) {
            return errorResponse(HttpStatus.SERVICE_UNAVAILABLE);
        } catch (RuntimeException unexpectedException) {
            return errorResponse(HttpStatus.BAD_GATEWAY);
        }
    }

    @PostMapping(value = "/chat/sessions/{sessionId}/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResult<JsonNode>> uploadFile(
            @PathVariable String sessionId,
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        try {
            SessionContext context = resolveSessionContext(sessionId, authorization);
            if (context == null) {
                return errorResponse(HttpStatus.FORBIDDEN);
            }
            if (file == null) {
                return errorResponse(HttpStatus.BAD_REQUEST);
            }
            String originalFileName = file.getOriginalFilename();
            validateUploadFileName(originalFileName);
            byte[] contentBytes = readUploadBytes(file);
            String contentBase64 = Base64.getEncoder().encodeToString(contentBytes);
            GatewayResult result = officeGateway.upload(
                    context.projectCode(),
                    context.agentId(),
                    context.sessionId(),
                    context.epoch(),
                    originalFileName,
                    contentBase64,
                    IDENTITY_SOURCE,
                    context.tenantId(),
                    context.userId());
            if (!result.isSuccess()) {
                return errorResponse(mapUpstreamStatus(result.statusCode()));
            }
            JsonNode body = result.body();
            if (!body.isObject()) {
                return errorResponse(HttpStatus.BAD_GATEWAY);
            }
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(body));
        } catch (PlatformEmbedTokenException tokenException) {
            return errorResponse(HttpStatus.UNAUTHORIZED);
        } catch (ResponseStatusException statusException) {
            return errorResponse(statusException.getStatusCode());
        } catch (IllegalArgumentException invalidArgument) {
            return errorResponse(HttpStatus.BAD_REQUEST);
        } catch (IllegalStateException illegalState) {
            return errorResponse(HttpStatus.SERVICE_UNAVAILABLE);
        } catch (RuntimeException unexpectedException) {
            return errorResponse(HttpStatus.BAD_GATEWAY);
        }
    }

    @DeleteMapping("/chat/sessions/{sessionId}/files/{fileId}")
    public ResponseEntity<ApiResult<Boolean>> deleteFile(
            @PathVariable String sessionId,
            @PathVariable String fileId,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        try {
            SessionContext context = resolveSessionContext(sessionId, authorization);
            if (context == null) {
                return errorResponse(HttpStatus.FORBIDDEN);
            }
            String normalizedFileId = validateFileId(fileId);
            GatewayResult result = officeGateway.delete(
                    context.projectCode(),
                    context.agentId(),
                    context.sessionId(),
                    context.epoch(),
                    normalizedFileId,
                    IDENTITY_SOURCE,
                    context.tenantId(),
                    context.userId());
            if (!result.isSuccess()) {
                return errorResponse(mapUpstreamStatus(result.statusCode()));
            }
            JsonNode body = result.body();
            if (!body.isBoolean() || !body.booleanValue()) {
                return errorResponse(HttpStatus.BAD_GATEWAY);
            }
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(Boolean.TRUE));
        } catch (PlatformEmbedTokenException tokenException) {
            return errorResponse(HttpStatus.UNAUTHORIZED);
        } catch (ResponseStatusException statusException) {
            return errorResponse(statusException.getStatusCode());
        } catch (IllegalArgumentException invalidArgument) {
            return errorResponse(HttpStatus.BAD_REQUEST);
        } catch (IllegalStateException illegalState) {
            return errorResponse(HttpStatus.SERVICE_UNAVAILABLE);
        } catch (RuntimeException unexpectedException) {
            return errorResponse(HttpStatus.BAD_GATEWAY);
        }
    }

    @GetMapping("/chat/sessions/{sessionId}/files/{fileId:[0-9a-f-]+}")
    public ResponseEntity<byte[]> downloadFile(
            @PathVariable String sessionId,
            @PathVariable String fileId,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        try {
            SessionContext context = resolveSessionContext(sessionId, authorization);
            if (context == null) {
                return errorResponse(HttpStatus.FORBIDDEN);
            }
            String normalizedFileId = validateFileId(fileId);
            GatewayResult result = officeGateway.download(
                    context.projectCode(),
                    context.agentId(),
                    context.sessionId(),
                    context.epoch(),
                    normalizedFileId,
                    IDENTITY_SOURCE,
                    context.tenantId(),
                    context.userId());
            if (!result.isSuccess()) {
                return errorResponse(mapUpstreamStatus(result.statusCode()));
            }
            JsonNode body = result.body();
            if (!body.isObject()) {
                return errorResponse(HttpStatus.BAD_GATEWAY);
            }
            JsonNode artifactNode = body.get("artifact");
            JsonNode contentNode = body.get("contentBase64");
            if (artifactNode == null || !artifactNode.isObject() || contentNode == null || !contentNode.isTextual()) {
                return errorResponse(HttpStatus.BAD_GATEWAY);
            }
            byte[] fileBytes;
            try {
                fileBytes = Base64.getDecoder().decode(contentNode.asText());
            } catch (IllegalArgumentException decodeFailure) {
                return errorResponse(HttpStatus.BAD_GATEWAY);
            }
            if (fileBytes.length > MAX_UPLOAD_BYTES) {
                return errorResponse(HttpStatus.BAD_GATEWAY);
            }
            String fileName = extractDownloadFileName(artifactNode);
            ContentDisposition contentDisposition = ContentDisposition.attachment()
                    .filename(fileName, StandardCharsets.UTF_8)
                    .build();
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .contentLength(fileBytes.length)
                    .header(HttpHeaders.CONTENT_DISPOSITION, contentDisposition.toString())
                    .header("X-Content-Type-Options", "nosniff")
                    .body(fileBytes);
        } catch (PlatformEmbedTokenException tokenException) {
            return errorResponse(HttpStatus.UNAUTHORIZED);
        } catch (ResponseStatusException statusException) {
            return errorResponse(statusException.getStatusCode());
        } catch (IllegalArgumentException invalidArgument) {
            return errorResponse(HttpStatus.BAD_REQUEST);
        } catch (IllegalStateException illegalState) {
            return errorResponse(HttpStatus.SERVICE_UNAVAILABLE);
        } catch (RuntimeException unexpectedException) {
            return errorResponse(HttpStatus.BAD_GATEWAY);
        }
    }

    public record ShareRequest(String recipientId) {}

    @PostMapping("/chat/sessions/{sessionId}/files/{fileId}/share")
    public ResponseEntity<ApiResult<JsonNode>> share(@PathVariable String sessionId, @PathVariable String fileId,
            @org.springframework.web.bind.annotation.RequestBody ShareRequest request,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        if (!StringUtils.hasText(request.recipientId()) || request.recipientId().length() > 128) {
            return errorResponse(HttpStatus.BAD_REQUEST);
        }
        return transfer("SHARE", sessionId, fileId, request.recipientId().trim(), authorization);
    }

    @GetMapping("/chat/sessions/{sessionId}/files/{box:inbox|reports}")
    public ResponseEntity<ApiResult<JsonNode>> box(@PathVariable String sessionId, @PathVariable String box,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return transfer("reports".equals(box) ? "REPORTS" : "INBOX", sessionId, null, null, authorization);
    }

    @PostMapping("/chat/sessions/{sessionId}/files/{box:inbox|reports}/{fileId}/receive")
    public ResponseEntity<ApiResult<JsonNode>> receive(@PathVariable String sessionId, @PathVariable String box,
            @PathVariable String fileId, @RequestHeader(value = "Authorization", required = false) String authorization) {
        return transfer("reports".equals(box) ? "RECEIVE_REPORT" : "RECEIVE", sessionId, fileId, null, authorization);
    }

    @DeleteMapping("/chat/sessions/{sessionId}/files/{box:inbox|reports}/{fileId}")
    public ResponseEntity<ApiResult<JsonNode>> dismiss(@PathVariable String sessionId, @PathVariable String box,
            @PathVariable String fileId, @RequestHeader(value = "Authorization", required = false) String authorization) {
        return transfer("reports".equals(box) ? "DISMISS_REPORT" : "DISMISS", sessionId, fileId, null, authorization);
    }

    private ResponseEntity<ApiResult<JsonNode>> transfer(String action, String sessionId, String fileId,
                                                          String recipient, String authorization) {
        try {
            var context = resolveSessionContext(sessionId, authorization);
            if (context == null) return errorResponse(HttpStatus.FORBIDDEN);
            GatewayResult result = officeGateway.transfer(action, context.projectCode(), context.agentId(),
                    context.sessionId(), context.epoch(), context.tenantId(), context.userId(),
                    fileId == null ? null : validateFileId(fileId), recipient);
            if (!result.isSuccess()) return errorResponse(mapUpstreamStatus(result.statusCode()));
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.ok(result.body()));
        } catch (PlatformEmbedTokenException rejected) {
            return errorResponse(HttpStatus.UNAUTHORIZED);
        } catch (ResponseStatusException invalidSession) {
            return errorResponse(invalidSession.getStatusCode());
        } catch (IllegalArgumentException invalid) {
            return errorResponse(HttpStatus.BAD_REQUEST);
        }
    }

    private SessionContext resolveSessionContext(String sessionId, String authorization) {
        PlatformEmbedTokenClaims claims = verifyBearer(authorization);
        if (!StringUtils.hasText(sessionId)) {
            throw new IllegalArgumentException("sessionId is required");
        }
        PlatformEmbedSessionEntity session = sessionService.requireActiveSession(sessionId, claims);
        if (session == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        String trustedUserId = firstText(session.getExternalUserId(), session.getGlobalUserId());
        if (!StringUtils.hasText(trustedUserId)) {
            return null;
        }
        String resolvedSessionId = firstText(session.getSessionId(), sessionId);
        String projectCode = firstText(session.getProjectCode(), null);
        String agentId = firstText(session.getAgentId(), null);
        if (!StringUtils.hasText(resolvedSessionId) || !StringUtils.hasText(projectCode) || !StringUtils.hasText(agentId)) {
            throw new IllegalArgumentException("Session identity is incomplete");
        }
        String tenantId = firstText(session.getTenantId(), DEFAULT_TENANT_ID);
        Long rawEpoch = chatEventService.currentEpochForTransfer(session);
        long epoch = rawEpoch == null ? 0L : rawEpoch;
        return new SessionContext(projectCode, agentId, resolvedSessionId, tenantId, trustedUserId, epoch);
    }

    private PlatformEmbedTokenClaims verifyBearer(String authorization) {
        if (!StringUtils.hasText(authorization) || !authorization.startsWith("Bearer ")) {
            throw new PlatformEmbedTokenException("Authorization Bearer embed token is required");
        }
        String rawToken = authorization.substring("Bearer ".length()).trim();
        if (!StringUtils.hasText(rawToken)) {
            throw new PlatformEmbedTokenException("Authorization Bearer embed token is required");
        }
        return tokenService.verify(rawToken);
    }

    private static byte[] readUploadBytes(MultipartFile file) {
        if (file.getSize() < 0 || file.getSize() > MAX_UPLOAD_BYTES) {
            throw new IllegalArgumentException("File exceeds maximum allowed size");
        }
        try (InputStream inputStream = file.getInputStream()) {
            if (inputStream != null) {
                return readBoundedBytes(inputStream, MAX_UPLOAD_BYTES);
            }
            byte[] rawBytes = file.getBytes();
            if (rawBytes == null) {
                return new byte[0];
            }
            if (rawBytes.length > MAX_UPLOAD_BYTES) {
                throw new IllegalArgumentException("File exceeds maximum allowed size");
            }
            return rawBytes;
        } catch (IOException ioFailure) {
            throw new IllegalArgumentException("Unable to read uploaded file");
        }
    }

    private static byte[] readBoundedBytes(InputStream inputStream, int maxBytes) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[READ_BUFFER_BYTES];
        int totalRead = 0;
        int bytesRead;
        while ((bytesRead = inputStream.read(buffer)) != -1) {
            if (bytesRead > maxBytes - totalRead) {
                throw new IllegalArgumentException("File exceeds maximum allowed size");
            }
            output.write(buffer, 0, bytesRead);
            totalRead += bytesRead;
        }
        return output.toByteArray();
    }

    private static void validateUploadFileName(String fileName) {
        if (fileName == null || fileName.isBlank() || fileName.length() > MAX_FILE_NAME_LENGTH) {
            throw new IllegalArgumentException("Invalid file name");
        }
        if (fileName.startsWith(".") || fileName.endsWith(".") || fileName.endsWith(" ")) {
            throw new IllegalArgumentException("Invalid file name");
        }
        for (int index = 0; index < fileName.length(); index++) {
            char currentChar = fileName.charAt(index);
            if (currentChar < 0x20 || currentChar == 0x7F
                    || currentChar == '/' || currentChar == '\\'
                    || currentChar == '~' || currentChar == ':'
                    || currentChar == '*' || currentChar == '?'
                    || currentChar == '"' || currentChar == '<'
                    || currentChar == '>' || currentChar == '|') {
                throw new IllegalArgumentException("Invalid file name");
            }
        }
        int dotIndex = fileName.lastIndexOf('.');
        if (dotIndex <= 0 || dotIndex == fileName.length() - 1) {
            throw new IllegalArgumentException("File extension is required");
        }
        String extension = fileName.substring(dotIndex + 1).toLowerCase(Locale.ROOT);
        if (!ALLOWED_EXTENSIONS.contains(extension)) {
            throw new IllegalArgumentException("Unsupported file extension");
        }
    }

    private static String validateFileId(String fileId) {
        if (!StringUtils.hasText(fileId)) {
            throw new IllegalArgumentException("fileId is required");
        }
        String trimmed = fileId.trim();
        if (trimmed.length() > 256) {
            throw new IllegalArgumentException("Invalid fileId");
        }
        for (int index = 0; index < trimmed.length(); index++) {
            char currentChar = trimmed.charAt(index);
            if (currentChar < 0x20 || currentChar == 0x7F || currentChar == '/' || currentChar == '\\') {
                throw new IllegalArgumentException("Invalid fileId");
            }
        }
        return trimmed;
    }

    private static String extractDownloadFileName(JsonNode artifactNode) {
        JsonNode nameNode = artifactNode.get("name");
        if (nameNode == null || !nameNode.isTextual()) {
            return "download.bin";
        }
        String rawName = nameNode.asText();
        if (!StringUtils.hasText(rawName)) {
            return "download.bin";
        }
        StringBuilder cleaned = new StringBuilder(rawName.length());
        for (int index = 0; index < rawName.length(); index++) {
            char currentChar = rawName.charAt(index);
            if (currentChar >= 0x20 && currentChar != 0x7F && currentChar != '/' && currentChar != '\\') {
                cleaned.append(currentChar);
            }
        }
        String fileName = cleaned.toString().trim();
        return StringUtils.hasText(fileName) ? fileName : "download.bin";
    }

    private static HttpStatus mapUpstreamStatus(int statusCode) {
        return switch (statusCode) {
            case 400 -> HttpStatus.BAD_REQUEST;
            case 401 -> HttpStatus.UNAUTHORIZED;
            case 403 -> HttpStatus.FORBIDDEN;
            case 404 -> HttpStatus.NOT_FOUND;
            case 409 -> HttpStatus.CONFLICT;
            case 413 -> HttpStatus.PAYLOAD_TOO_LARGE;
            case 429 -> HttpStatus.TOO_MANY_REQUESTS;
            case 503 -> HttpStatus.SERVICE_UNAVAILABLE;
            default -> HttpStatus.BAD_GATEWAY;
        };
    }

    private static <BodyType> ResponseEntity<BodyType> errorResponse(HttpStatusCode status) {
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .build();
    }

    private static String firstText(String first, String second) {
        if (StringUtils.hasText(first)) {
            return first.trim();
        }
        if (StringUtils.hasText(second)) {
            return second.trim();
        }
        return null;
    }
}
