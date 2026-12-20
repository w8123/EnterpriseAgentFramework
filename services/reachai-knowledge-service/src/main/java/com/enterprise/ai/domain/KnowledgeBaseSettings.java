package com.enterprise.ai.domain;

import com.enterprise.ai.domain.entity.KnowledgeBase;
import java.util.Locale;
import java.util.Set;

/** Shared Knowledge Base configuration semantics for catalog commands and retrieval execution. */
public final class KnowledgeBaseSettings {
    private KnowledgeBaseSettings() { }

    public static final String SOURCE_LOCAL = "LOCAL";
    public static final String SOURCE_EXTERNAL = "EXTERNAL";
    public static final Set<String> ALLOWED_SCOPES = Set.of("SHARED", "WORKSPACE", "PROJECT");

    /** External knowledge bases keep their content in another system and are searched through a connector. */
    public static boolean isExternal(KnowledgeBase kb) {
        return kb != null && SOURCE_EXTERNAL.equalsIgnoreCase(kb.getSourceType());
    }

    /** Local knowledge bases store chunks and vectors inside ReachAI. */
    public static boolean isLocal(KnowledgeBase kb) {
        return kb != null && !isExternal(kb);
    }

    /** File upload, chunk import and re-embedding only exist for knowledge bases stored in ReachAI. */
    public static void requireLocal(KnowledgeBase kb) {
        if (isExternal(kb)) {
            throw new IllegalArgumentException("这是外部知识库，内容请在外部系统里维护，这里不能上传文件或修改段落");
        }
    }

    public static String requireVectorCollectionName(KnowledgeBase kb) {
        if (kb == null || kb.getVectorCollectionName() == null || kb.getVectorCollectionName().isBlank()) {
            throw new IllegalStateException("知识库缺少物理向量集合身份");
        }
        return kb.getVectorCollectionName();
    }

    public static String normalizeSearchMode(String requested, String fallback) {
        String value = requested != null && !requested.isBlank() ? requested : fallback;
        if (value == null || value.isBlank()) {
            return "hybrid";
        }
        value = value.toLowerCase(Locale.ROOT);
        return switch (value) {
            case "vector", "embedding" -> "vector";
            case "keyword", "keywords" -> "keyword";
            default -> "hybrid";
        };
    }

    public static String normalizeScope(String requested) {
        String normalized = requested == null || requested.isBlank()
                ? "WORKSPACE"
                : requested.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_SCOPES.contains(normalized)) {
            throw new IllegalArgumentException("知识库可见范围仅支持 SHARED、WORKSPACE 或 PROJECT");
        }
        return normalized;
    }

    public static String normalizeProjectCode(String scope, String requestedProjectCode) {
        String normalizedProject = requestedProjectCode == null || requestedProjectCode.isBlank()
                ? null
                : requestedProjectCode.trim();
        if ("PROJECT".equals(scope)) {
            if (normalizedProject == null) {
                throw new IllegalArgumentException("项目范围知识库必须指定所属项目编码");
            }
            if (!normalizedProject.matches("[A-Za-z0-9._:-]{1,96}")) {
                throw new IllegalArgumentException("项目编码格式不合法");
            }
            return normalizedProject;
        }
        return null;
    }

    public static String requireEmbeddingModelInstanceId(KnowledgeBase kb) {
        if (kb == null) {
            throw new IllegalArgumentException("knowledge base is required");
        }
        return requireEmbeddingModelInstanceId(kb.getEmbeddingModelInstanceId(), kb.getCode());
    }

    public static String requireEmbeddingModelInstanceId(String modelInstanceId, String owner) {
        if (modelInstanceId == null || modelInstanceId.isBlank()) {
            throw new IllegalArgumentException("embeddingModelInstanceId is required for " + owner);
        }
        return modelInstanceId.trim();
    }
}
