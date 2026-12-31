package com.enterprise.ai.capability.registry;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectMapper;
import com.enterprise.ai.agent.registry.RegistryContracts.ProjectRegisterRequest;
import com.enterprise.ai.agent.registry.RegistryContracts.RegistryProjectResponse;
import com.enterprise.ai.agent.registry.RegistrySecurityService;
import com.enterprise.ai.agent.registry.RegistryEnrollmentService;
import com.enterprise.ai.agent.registry.RegistryEnrollmentService.RegistryCredential;
import com.enterprise.ai.capability.aicoding.AiCodingAccessKeys;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Objects;

/** Owns project enrollment and registration metadata inside the registry transaction. */
@Service
@RequiredArgsConstructor
public class RegistryProjectRegistrationService {
    private final ScanProjectMapper scanProjectMapper;
    private final RegistrySecurityService registrySecurityService;
    private final RegistryEnrollmentService registryEnrollmentService;

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public RegistryProjectResponse registerProject(ProjectRegisterRequest request,
                                                   String enrollmentToken,
                                                   RegistrySecurityService.RegistrySignatureHeaders signatureHeaders) {
        String serviceCode = validateProjectRequest(request);
        String projectCode = RegistryEnrollmentService.normalizeProjectCode(request.projectCode());
        ScanProjectEntity project = findProject(projectCode);
        if (project == null) {
            throw new IllegalArgumentException("请先在平台创建待接入项目，再使用绑定的接入令牌注册");
        }
        boolean enrolling = RegistryEnrollmentService.isPending(project);
        if (!enrolling) registrySecurityService.verifyRequired(projectCode, signatureHeaders);
        project = scanProjectMapper.selectByIdForUpdate(project.getId());
        if (project == null || !projectCode.equals(project.getProjectCode())
                || enrolling != RegistryEnrollmentService.isPending(project)) {
            throw new IllegalArgumentException("项目接入状态已变化，请重试注册");
        }
        String environment = ScanProjectEntity.normalizeEnvironment(request.environment());
        String current = ScanProjectEntity.normalizeEnvironment(project.getEnvironment());
        boolean bound = project.getSdkPartitioned() != null
                || RegistryEnrollmentService.REGISTERED.equals(project.getSdkRegistrationStatus());
        if ((bound || !"default".equals(current)) && !current.equals(environment)) {
            throw new IllegalArgumentException("SDK environment 与项目环境不一致，请使用相同环境或独立项目");
        }
        if (enrolling) registryEnrollmentService.consume(enrollmentToken, projectCode, project.getId());
        ServicePartitionSupport.bindProjectMode(scanProjectMapper, project, serviceCode);
        boolean subService = !enrolling && serviceCode != null;
        boolean preserveEndpoint = subService && StringUtils.hasText(project.getBaseUrl());
        String name = subService && StringUtils.hasText(project.getName()) ? project.getName() : request.name();
        String baseUrl = preserveEndpoint ? project.getBaseUrl() : request.baseUrl();
        String contextPath = preserveEndpoint ? project.getContextPath() : defaultString(request.contextPath(), "");
        String owner = subService ? project.getOwner() : request.owner();
        String visibility = subService && StringUtils.hasText(project.getVisibility())
                ? project.getVisibility() : defaultString(request.visibility(), "PRIVATE");
        String kind = subService && "HYBRID".equals(project.getProjectKind()) ? "HYBRID" : "REGISTERED";
        boolean registrationChanged = !Objects.equals(project.getName(), name)
                || !Objects.equals(project.getProjectCode(), projectCode)
                || !Objects.equals(project.getProjectKind(), kind)
                || !Objects.equals(project.getSdkRegistrationStatus(), RegistryEnrollmentService.REGISTERED)
                || !Objects.equals(project.getEnvironment(), environment)
                || !Objects.equals(project.getOwner(), owner)
                || !Objects.equals(project.getVisibility(), visibility)
                || !Objects.equals(project.getBaseUrl(), baseUrl)
                || !Objects.equals(project.getContextPath(), contextPath);
        if (enrolling) {
            project.setAiCodingAccessKey(AiCodingAccessKeys.generate());
            project.setAiCodingAccessEnabled(true);
        }
        project.setName(name);
        project.setProjectCode(projectCode);
        project.setProjectKind(kind);
        project.setSdkRegistrationStatus(RegistryEnrollmentService.REGISTERED);
        project.setEnvironment(environment);
        project.setOwner(owner);
        project.setVisibility(visibility);
        project.setBaseUrl(baseUrl);
        project.setContextPath(contextPath);
        if (registrationChanged) {
            project.setUpdateTime(LocalDateTime.now());
        }
        if (registrationChanged) {
            updateRegistrationMetadata(project, enrolling);
        }
        RegistryCredential issuedCredential = null;
        if (enrolling) {
            issuedCredential = registryEnrollmentService.issueCredential(projectCode);
            registrySecurityService.savePrimaryCredential(project.getId(), project.getProjectCode(),
                    issuedCredential.appKey(), issuedCredential.appSecret());
        }
        // A fresh enrollment can seed the policy. Signed retries and sibling services
        // must not undo subsequent project-owner decisions.
        if (enrolling) {
            java.util.Set<String> initialOrigins = new java.util.LinkedHashSet<>();
            String businessOrigin = RegistrySecurityService.extractHttpOrigin(project.getBusinessPageUrl());
            if (businessOrigin != null) {
                initialOrigins.add(businessOrigin);
            }
            if (request.allowedOrigins() != null) {
                request.allowedOrigins().stream()
                        .filter(org.springframework.util.StringUtils::hasText)
                        .map(String::trim)
                        .forEach(initialOrigins::add);
            }
            registrySecurityService.updateEmbedPolicy(projectCode,
                    issuedCredential.appKey(),
                    java.util.List.copyOf(initialOrigins), request.allowedAgentIds(), request.tokenTtlSeconds());
        } else if (registrySecurityService.embedPolicyDiffers(projectCode, signatureHeaders.appKey(),
                request.allowedOrigins(), request.allowedAgentIds(), request.tokenTtlSeconds())) {
            org.slf4j.LoggerFactory.getLogger(RegistryProjectRegistrationService.class)
                    .warn("SDK embed settings differ from project {}. Retaining the project embed policy.", projectCode);
        }
        return toProjectResponse(project, issuedCredential);
    }

    private void updateRegistrationMetadata(ScanProjectEntity project, boolean enrolling) {
        // Registration owns only these fields; do not write back a stale platform configuration.
        scanProjectMapper.update(null, Wrappers.<ScanProjectEntity>lambdaUpdate()
                .eq(ScanProjectEntity::getId, project.getId())
                .set(ScanProjectEntity::getName, project.getName())
                .set(ScanProjectEntity::getProjectCode, project.getProjectCode())
                .set(ScanProjectEntity::getProjectKind, project.getProjectKind())
                .set(ScanProjectEntity::getSdkRegistrationStatus, project.getSdkRegistrationStatus())
                .set(ScanProjectEntity::getEnvironment, project.getEnvironment())
                .set(ScanProjectEntity::getOwner, project.getOwner())
                .set(ScanProjectEntity::getVisibility, project.getVisibility())
                .set(ScanProjectEntity::getBaseUrl, project.getBaseUrl())
                .set(ScanProjectEntity::getContextPath, project.getContextPath())
                .set(ScanProjectEntity::getUpdateTime, project.getUpdateTime())
                .set(enrolling, ScanProjectEntity::getAiCodingAccessKey, project.getAiCodingAccessKey())
                .set(enrolling, ScanProjectEntity::getAiCodingAccessEnabled, project.getAiCodingAccessEnabled()));
    }

    private ScanProjectEntity findProject(String projectCode) {
        return scanProjectMapper.selectOne(Wrappers.<ScanProjectEntity>lambdaQuery()
                .eq(ScanProjectEntity::getProjectCode, projectCode)
                .last("limit 1"));
    }

    private RegistryProjectResponse toProjectResponse(ScanProjectEntity project, RegistryCredential issuedCredential) {
        return new RegistryProjectResponse(project.getId(), project.getProjectCode(), project.getName(),
                project.getEnvironment(), project.getVisibility(),
                issuedCredential == null ? null : issuedCredential.appKey(),
                issuedCredential == null ? null : issuedCredential.appSecret());
    }

    private String validateProjectRequest(ProjectRegisterRequest request) {
        if (request == null || !StringUtils.hasText(request.projectCode())) {
            throw new IllegalArgumentException("projectCode 不能为空");
        }
        if (!StringUtils.hasText(request.name())) {
            throw new IllegalArgumentException("项目名称不能为空");
        }
        if (!StringUtils.hasText(request.baseUrl())) {
            throw new IllegalArgumentException("baseUrl 不能为空");
        }
        return ServicePartitionSupport.fromMetadataMap(request.metadata());
    }

    private String defaultString(String value, String fallback) {
        return StringUtils.hasText(value) ? value.trim() : fallback;
    }
}
