package com.enterprise.ai.control.aicoding.onboarding;

import com.enterprise.ai.control.aicoding.onboarding.OnboardingProjectCatalog.ProjectMeta;
import com.enterprise.ai.control.mcp.application.employee.McpEmployeeAccessService;
import com.enterprise.ai.control.mcp.application.port.McpPublicationRepository;
import com.enterprise.ai.control.mcp.application.publication.McpPrecheckService;
import com.enterprise.ai.control.mcp.application.publication.McpPublicationApplicationService;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import com.enterprise.ai.control.mcp.domain.employee.McpEmployeeAccess;
import com.enterprise.ai.control.mcp.domain.publication.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.function.Supplier;

/** Preflight external contracts without row locks. Apply the exact reviewed draft in the checkpoint transaction. */
@Service
@RequiredArgsConstructor
class OnboardingEmployeePublication {
    private final McpEmployeeAccessService access;
    private final McpPublicationApplicationService publications;
    private final McpPublicationRepository repository;
    private final McpPrecheckService precheck;
    private final ObjectMapper json;

    List<McpToolProjection> published(ProjectMeta project) {
        return access.findByProjectCode(project.projectCode())
                .filter(a -> a.enabled() && Objects.equals(a.projectId(), project.projectId()))
                .flatMap(a -> repository.findById(a.publicationId()))
                .filter(p -> p.state() == McpPublicationStatus.PUBLISHED && p.currentRevisionId() != null)
                .flatMap(p -> repository.findRevision(p.id(), p.currentRevisionId()))
                .map(McpPublicationRevision::tools).orElse(List.of());
    }

    private record Draft(Optional<McpEmployeeAccess> binding, McpPublication publication,
                         List<McpPublicationItem> items) {}

    private Draft draft(ProjectMeta project) {
        var binding = access.findByProjectCode(project.projectCode());
        McpPublication publication;
        if (binding.isPresent()) {
            var employee = binding.get();
            if (!employee.enabled() || !Objects.equals(employee.projectId(), project.projectId()))
                throw new IllegalStateException("请先核实本项目员工服务的绑定和启用状态");
            publication = repository.findById(employee.publicationId())
                    .orElseThrow(() -> new IllegalStateException("员工发布不存在，请核实绑定"));
        } else {
            String name = project.projectCode() + "-employee";
            publication = repository.findByName(name)
                    .orElseGet(() -> McpPublication.draft(name, project.projectName() + " 员工 AI 工具服务"));
            if (publication.currentRevisionId() != null || publication.id() != null && access.find(publication.id()).isPresent())
                throw new IllegalStateException("同名服务已有发布或绑定，请先在员工服务中确认项目绑定");
        }
        if (publication.state() == McpPublicationStatus.SUSPENDED || publication.state().terminal())
            throw new IllegalStateException("员工发布已暂停或归档，请先核实发布状态");
        return new Draft(binding, publication, publication.id() == null ? List.of() : List.copyOf(repository.findItems(publication.id())));
    }

    Supplier<Map<String, Object>> prepare(ProjectMeta project, ObjectNode root, Boolean approval,
                                          List<Map<String, Object>> methods) {
        var expected = draft(project);
        var required = new LinkedHashSet<String>();
        for (var module : root.path("modules")) {
            if (module.path("selected").asBoolean())
                for (var cap : module.path("capabilities")) required.add(cap.path("name").asText());
        }
        var refs = new LinkedHashSet<String>();
        for (var method : methods) {
            if ("ACCEPTED".equals(method.get("state")) && method.get("qualifiedName") instanceof String ref
                    && !ref.isBlank() && required.remove(method.get("name"))) refs.add(ref);
        }
        if (!required.isEmpty() || refs.isEmpty()) throw new IllegalStateException("项目方法状态已变化，请重新核对覆盖率");
        var additions = new LinkedHashSet<>(refs);
        for (var tool : published(project)) {
            if (tool.sourceKind() == McpPublicationItemKind.CAPABILITY) additions.remove(tool.sourceRef());
        }
        for (var item : expected.items()) {
            if (!item.enabled() && item.sourceKind() == McpPublicationItemKind.CAPABILITY && additions.contains(item.sourceRef()))
                throw new IllegalStateException("所选方法已在员工发布中停用，请先核对");
        }
        McpPrecheckService.PreparedSources sources;
        try {
            sources = precheck.prepare(additions.isEmpty() ? List.of() : expected.items(), refs);
        } catch (McpDomainException failure) {
            throw new IllegalStateException("无法核实员工发布中的工具契约，请核对后重试", failure);
        }
        var checked = ProjectOperationCoverage.inspect(json, root.path("modules"), methods, sources::capability, published(project));
        if (!Boolean.TRUE.equals(checked.get("ready"))) throw new IllegalStateException("来源契约已变化，请重新核对覆盖率");
        return () -> {
            if (!expected.equals(draft(project))) throw new IllegalStateException("员工发布或绑定已变化，请刷新后重新核对");
            var pub = expected.publication();
            if (pub.id() == null) pub = publications.create(pub.name(), pub.description());
            if (!additions.isEmpty()) {
                if (!publications.matchesPublishedRevision(pub, sources))
                    throw new IllegalStateException("员工发布有其他待核对的改动，请先单独处理");
                for (String ref : additions) publications.addItem(pub.id(), McpPublicationItemKind.CAPABILITY, ref, null, null, null);
                publications.publish(pub.id(), false, sources);
            }
            var saved = access.bindProjectPublication(pub.id(), project.projectId(), project.projectCode(), project.projectName(),
                    true, approval == null || approval);
            var result = ProjectOperationCoverage.inspect(json, root.path("modules"), methods, sources::capability, published(project));
            if (!Boolean.TRUE.equals(result.get("ready")) || !Objects.equals(result.get("published"), result.get("required")))
                throw new IllegalStateException("员工版尚未包含全部当前契约，请核对发布版本");
            return Map.of("publicationId", pub.id(), "publicationName", pub.name(),
                    "employeeAccessEnabled", saved.enabled(), "writeApprovalRequired", saved.writeApprovalRequired());
        };
    }
}
