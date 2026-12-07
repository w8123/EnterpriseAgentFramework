package com.enterprise.ai.internal;

import com.enterprise.ai.common.dto.ApiResult;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Base64;

/**
 * Internal workflow temporary file storage API backed by Knowledge's object/local artifact store.
 */
@RestController
@RequestMapping("/internal/knowledge/workflow-files")
public class KnowledgeWorkflowFileInternalController {

    private static final int MAX_BASE64_CHARS = (WorkflowEphemeralFileService.MAX_FILE_BYTES / 3 + 2) * 4;

    private final WorkflowEphemeralFileService fileService;

    public KnowledgeWorkflowFileInternalController(WorkflowEphemeralFileService fileService) {
        this.fileService = fileService;
    }

    @PostMapping("/upload")
    public ApiResult<WorkflowEphemeralFileService.UploadedFileView> upload(@RequestBody UploadRequest request) {
        if (request == null || !StringUtils.hasText(request.base64())) {
            return ApiResult.fail("文件内容不能为空");
        }
        String compact = request.base64().replaceAll("\\s+", "");
        if (compact.length() > MAX_BASE64_CHARS) {
            return ApiResult.fail("上传文件超过 12MB 上限");
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(compact);
        } catch (IllegalArgumentException ex) {
            return ApiResult.fail("文件 Base64 编码无效");
        }
        try {
            return ApiResult.ok(fileService.upload(
                    request.workflowId(), request.fileName(), request.contentType(), bytes));
        } catch (IllegalArgumentException ex) {
            return ApiResult.fail(ex.getMessage());
        }
    }

    @GetMapping("/{workflowId}/{fileId}")
    public ApiResult<WorkflowEphemeralFileService.ResolvedFileView> resolve(
            @PathVariable String workflowId,
            @PathVariable String fileId) {
        try {
            return ApiResult.ok(fileService.resolve(workflowId, fileId));
        } catch (IllegalArgumentException ex) {
            return ApiResult.fail(ex.getMessage());
        }
    }

    @DeleteMapping("/{workflowId}/{fileId}")
    public ApiResult<Void> delete(@PathVariable String workflowId, @PathVariable String fileId) {
        try {
            fileService.delete(workflowId, fileId);
            return ApiResult.ok(null);
        } catch (IllegalArgumentException ex) {
            return ApiResult.fail(ex.getMessage());
        }
    }

    public record UploadRequest(String workflowId, String fileName, String contentType, String base64) {
    }
}
