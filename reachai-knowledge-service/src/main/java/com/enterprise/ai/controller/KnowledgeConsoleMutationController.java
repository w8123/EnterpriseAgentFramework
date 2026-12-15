package com.enterprise.ai.controller;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.domain.dto.ChunkUpdateRequest;
import com.enterprise.ai.domain.dto.ChunkVO;
import com.enterprise.ai.domain.dto.ExternalKnowledgeConnectionRequest;
import com.enterprise.ai.domain.dto.KnowledgeBaseRequest;
import com.enterprise.ai.domain.dto.RetrievalTestRequest;
import com.enterprise.ai.domain.dto.RetrievalTestResponse;
import com.enterprise.ai.domain.entity.Chunk;
import com.enterprise.ai.external.ExternalKnowledgeConnection;
import com.enterprise.ai.external.ExternalKnowledgeException;
import com.enterprise.ai.external.ExternalKnowledgeService;
import com.enterprise.ai.internalauth.KnowledgeInternalAuthFilter;
import com.enterprise.ai.repository.ChunkRepository;
import com.enterprise.ai.service.KnowledgeService;
import com.enterprise.ai.service.impl.KnowledgeChunkProjection;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Signed Control → Knowledge console operations for knowledge bases, external connections,
 * files, chunks, and retrieval tests.
 */
@RestController
@RequestMapping(KnowledgeInternalAuthFilter.CONSOLE_PREFIX)
@RequiredArgsConstructor
public class KnowledgeConsoleMutationController {

    private final KnowledgeService knowledgeService;
    private final ExternalKnowledgeService externalKnowledgeService;
    private final ChunkRepository chunkRepository;

    @PostMapping("/bases")
    public ApiResult<Void> createBase(HttpServletRequest request,
                                      @Valid @RequestBody KnowledgeBaseRequest body) {
        requireVerifiedConsoleActor(request);
        knowledgeService.create(body);
        return ApiResult.ok();
    }

    @DeleteMapping("/bases/{code}")
    public ApiResult<Void> deleteBase(HttpServletRequest request, @PathVariable String code) {
        requireVerifiedConsoleActor(request);
        knowledgeService.deleteByCode(code);
        return ApiResult.ok();
    }

    @PostMapping("/external/test")
    public ApiResult<List<ExternalKnowledgeConnection.RemoteDataset>> testExternal(
            HttpServletRequest request,
            @RequestBody ExternalKnowledgeConnectionRequest body) {
        requireVerifiedConsoleActor(request);
        try {
            return ApiResult.ok(externalKnowledgeService.testConnection(body));
        } catch (ExternalKnowledgeException | IllegalArgumentException failure) {
            return ApiResult.fail(failure.getMessage());
        }
    }

    @PutMapping("/bases/{code}/external")
    public ApiResult<Void> updateExternal(HttpServletRequest request,
                                          @PathVariable String code,
                                          @RequestBody ExternalKnowledgeConnectionRequest body) {
        requireVerifiedConsoleActor(request);
        try {
            externalKnowledgeService.updateConnection(code, body);
            return ApiResult.ok();
        } catch (ExternalKnowledgeException | IllegalArgumentException failure) {
            return ApiResult.fail(failure.getMessage());
        }
    }

    @DeleteMapping("/files/{fileId}")
    public ApiResult<Void> deleteFile(HttpServletRequest request, @PathVariable String fileId) {
        requireVerifiedConsoleActor(request);
        knowledgeService.deleteFileById(fileId);
        return ApiResult.ok();
    }

    @PutMapping("/chunks/{chunkId}")
    public ApiResult<ChunkVO> updateChunk(HttpServletRequest request,
                                          @PathVariable Long chunkId,
                                          @RequestBody ChunkUpdateRequest body) {
        requireVerifiedConsoleActor(request);
        Chunk previous = chunkRepository.selectById(chunkId);
        ChunkVO updated = knowledgeService.updateChunk(chunkId, body);
        if (body != null && body.getContent() != null && previous != null
                && !Objects.equals(previous.getContent(), updated.getContent())) {
            knowledgeService.reembedChunk(chunkId);
            Chunk refreshed = chunkRepository.selectById(chunkId);
            if (refreshed != null) {
                updated = KnowledgeChunkProjection.toChunkVO(refreshed);
            }
        }
        return ApiResult.ok(updated);
    }

    @PostMapping("/chunks/{chunkId}/toggle")
    public ApiResult<ChunkVO> toggleChunk(HttpServletRequest request,
                                          @PathVariable Long chunkId,
                                          @RequestParam(required = false) Integer enabled,
                                          @RequestBody(required = false) Map<String, Object> body) {
        requireVerifiedConsoleActor(request);
        Integer resolved = enabled;
        if (resolved == null && body != null && body.containsKey("enabled")) {
            Object raw = body.get("enabled");
            if (raw instanceof Boolean flag) {
                resolved = flag ? 1 : 0;
            } else if (raw instanceof Number number) {
                resolved = number.intValue() == 0 ? 0 : 1;
            }
        }
        return ApiResult.ok(knowledgeService.toggleChunk(chunkId, resolved == null ? 1 : resolved));
    }

    @PostMapping("/chunks/{chunkId}/reembed")
    public ApiResult<Void> reembedChunk(HttpServletRequest request, @PathVariable Long chunkId) {
        requireVerifiedConsoleActor(request);
        knowledgeService.reembedChunk(chunkId);
        return ApiResult.ok();
    }

    @PostMapping("/retrieval/test")
    public ApiResult<RetrievalTestResponse> retrievalTest(HttpServletRequest request,
                                                          @Valid @RequestBody RetrievalTestRequest body) {
        requireVerifiedConsoleActor(request);
        return ApiResult.ok(knowledgeService.retrievalTest(body));
    }

    private static void requireVerifiedConsoleActor(HttpServletRequest request) {
        if (request == null
                || !(request.getAttribute(KnowledgeInternalAuthFilter.VERIFIED_ACTOR_ATTRIBUTE) instanceof String actor)
                || actor.isBlank()
                || !(request.getAttribute(KnowledgeInternalAuthFilter.VERIFIED_TENANT_ATTRIBUTE) instanceof String tenant)
                || tenant.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "verified Control identity is required");
        }
    }
}
