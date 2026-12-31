package com.enterprise.ai.control.knowledge;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.work.PersonalWorkItem;
import com.enterprise.ai.control.work.PersonalWorkSource;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.control.knowledge.KnowledgeDocumentImportController.READ_PERMISSION;
import static com.enterprise.ai.control.knowledge.KnowledgeDocumentImportController.WRITE_PERMISSION;

@Component
final class KnowledgeImportWorkSource implements PersonalWorkSource {
    private final KnowledgeBizIndexGateway gateway;
    private final ResourceAccessService resources;
    private final ObjectMapper json;
    private final String tenant;

    KnowledgeImportWorkSource(KnowledgeBizIndexGateway gateway, ResourceAccessService resources, ObjectMapper json,
                              @Value("${reachai.knowledge.console-ingress.tenant-id:default}") String tenant) {
        this.gateway = gateway;
        this.resources = resources;
        this.json = json;
        this.tenant = tenant.trim();
    }

    public String name() { return "knowledge"; }

    record Scope(String id, String workspaceId, String projectCode, String scope) {}
    record Job(String jobId, String knowledgeBaseCode, Scope scope, String status,
               boolean autoCommit, int attempt, long updatedAt) {}

    public List<PersonalWorkItem> load(PlatformAuthenticatedSession actor) {
        if (actor.permissionGrants().stream().noneMatch(g ->
                READ_PERMISSION.equals(g.permissionCode()) || "*".equals(g.permissionCode()))) return List.of();
        var result = gateway.exchange("GET", KnowledgeBizIndexGateway.DOCUMENT_IMPORT_INTERNAL_ROOT + "/personal-work",
                tenant, actor.user().getId().toString(), null, null);
        List<Job> jobs;
        try {
            var data = json.readTree(result.body()).path("data");
            if (result.status() != 200 || !data.isArray()) throw new IllegalStateException();
            jobs = json.convertValue(data, new TypeReference<List<Job>>() {});
        } catch (Exception invalid) {
            throw new IllegalStateException("Knowledge personal work unavailable", invalid);
        }
        Map<String, Set<String>> grants = jobs.stream().anyMatch(j -> "RESOURCE".equals(j.scope().scope()))
                ? resources.actionsById(actor, "KNOWLEDGE") : Map.of();
        return jobs.stream().filter(j -> allowed(actor, grants, j.scope(), false))
                .map(j -> project(j, allowed(actor, grants, j.scope(), true))).toList();
    }

    static boolean allowed(PlatformAuthenticatedSession actor, Map<String, Set<String>> grants, Scope s, boolean write) {
        if ("RESOURCE".equals(s.scope())) return s.id() != null &&
                grants.getOrDefault(s.id(), Set.of()).contains(write ? "WRITE" : "READ");
        return Set.of("SHARED", "WORKSPACE", "PROJECT").contains(s.scope())
                && actor.hasResourcePermission(write ? WRITE_PERMISSION : READ_PERMISSION,
                s.scope(), s.workspaceId(), s.projectCode());
    }

    static PersonalWorkItem project(Job j, boolean writable) {
        boolean confirm = "PARSED".equals(j.status()) && !j.autoCommit();
        boolean closed = Set.of("FAILED", "CANCELLED", "COMPLETED").contains(j.status());
        String status = switch (j.status()) {
            case "PARSED" -> !confirm ? "解析完成" : writable ? "待确认入库" : "待入库";
            case "RETRY_WAIT" -> "等待重试";
            case "COMPLETED" -> "入库完成";
            case "FAILED" -> "导入失败";
            case "CANCELLED" -> "已取消";
            case "INDEXING" -> "正在入库";
            default -> "正在解析";
        };
        return new PersonalWorkItem("knowledge", j.jobId(), j.scope().projectCode(),
                "知识库导入 · " + j.knowledgeBaseCode(),
                confirm && writable ? "请预览解析结果，确认后内容才能写入知识库。" : "查看文档导入任务及处理结果。",
                closed ? "done" : confirm && writable ? "todo" : "follow", status,
                closed && !"CANCELLED".equals(j.status()), j.status() + ":" + j.attempt(),
                j.updatedAt(), null, j.knowledgeBaseCode()).withException("FAILED".equals(j.status()));
    }
}
