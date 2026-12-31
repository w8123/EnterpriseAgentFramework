package com.enterprise.ai.control.businessresources;

import com.enterprise.ai.common.capability.ProjectModuleCatalog.*;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.control.aicoding.onboarding.OnboardingModuleReferences;
import com.enterprise.ai.control.businessresources.BusinessResourceDirectory.Project;
import com.enterprise.ai.control.client.capability.ProjectModuleClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.enterprise.ai.control.pageworkbench.application.PageModuleAssignments;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class BusinessModuleArchive {
    private static final String PATH = "/internal/runtime/project-module-references";
    private final ProjectModuleClient modules;
    private final PageModuleAssignments pages;
    private final OnboardingModuleReferences onboarding;
    private final RuntimeProxyClient runtime;
    private final InternalServiceAuthSigner signer;
    private final ObjectMapper json;
    private final ProjectModuleEpoch epochs;

    // Only the owner changes the lifecycle. Do not retain any local transaction during the RPCs.
    public void archive(Project project, String key, Long revision, Long actorId) {
        if (!project.canManage() || actorId == null || actorId < 1) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if (key == null || !key.matches("m_[0-9a-f]{32}") || revision == null || revision < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "归档需要有效模块和当前修订号");
        }
        var pending = transition(project, key, revision, "PREPARE", "ARCHIVING");
        try {
            epochs.advance(project.id());
            if (onboarding.isOpen(project.id(), project.code(), key) || pages.inUse(project.id(), project.code(), key)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "业务资源接入批次或页面仍在引用模块");
            }
            var query = new ReferenceQuery(project.id(), project.code(), key);
            byte[] body = json.writeValueAsBytes(query);
            var evidence = runtime.projectModuleReferences(signer.sign("POST", PATH,
                    InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, actorId.toString(), body), body);
            if (evidence == null || !query.equals(evidence.query()) || evidence.inUse() == null) {
                throw new IllegalStateException("缺少当前模块的完整引用证据");
            }
            if (evidence.inUse()) throw new ResponseStatusException(HttpStatus.CONFLICT, "智能体草稿或已发布版本仍在引用模块");
            transition(project, key, pending.revision(), "COMMIT", "ARCHIVED");
        } catch (Exception failure) {
            // A timed-out commit may already have succeeded. CAS prevents CANCEL from reviving it.
            try {
                transition(project, key, pending.revision(), "CANCEL", "ACTIVE");
            } catch (RuntimeException indeterminate) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "归档状态待确认，请刷新后核对", indeterminate);
            }
            if (failure instanceof ResponseStatusException original) throw original;
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "无法核对全部引用，已停止归档", failure);
        }
    }

    private Entry transition(Project project, String key, long revision, String phase, String status) {
        try {
            var result = modules.archive(project.id(), key, new Archive(phase, revision));
            if (result != null && key.equals(result.moduleKey()) && status.equals(result.status())
                    && result.revision() == revision + 1) return result;
        } catch (FeignException failure) {
            if (failure.status() == 409 || failure.status() == 400) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "模块已变化或仍有能力引用");
            }
        }
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "无法确认模块状态，请刷新后核对");
    }
}
