package com.enterprise.ai.runtime.agent;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.Objects;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class RuntimeAgentIdentityReader implements RuntimeAgentIdentityQuery {
    private final RuntimeAgentMapper agents;

    @Override
    @Transactional(readOnly = true)
    public Optional<RuntimeAgentExecutionView> find(String idOrKeySlug) {
        if (!StringUtils.hasText(idOrKeySlug)) return Optional.empty();
        return Optional.ofNullable(agents.selectByIdOrKeySlug(idOrKeySlug.trim()))
                .map(RuntimeAgentExecutionView::fromEntity);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<RuntimeAgentView> findSameProjectTarget(String projectCode, Long projectId, String targetRef) {
        if (!StringUtils.hasText(projectCode) || !StringUtils.hasText(targetRef)) {
            return Optional.empty();
        }
        String ref = targetRef.trim();
        RuntimeAgentEntity byId = agents.selectById(ref);
        if (isEligibleSameProject(projectCode, projectId, byId)) {
            return Optional.of(toTargetView(byId));
        }
        RuntimeAgentEntity bySlugOrSource = agents.selectOne(Wrappers.<RuntimeAgentEntity>lambdaQuery()
                .eq(RuntimeAgentEntity::getProjectCode, projectCode.trim())
                .and(q -> q.eq(RuntimeAgentEntity::getKeySlug, ref)
                        .or()
                        .eq(RuntimeAgentEntity::getSourceCode, ref))
                .last("LIMIT 1"));
        return isEligibleSameProject(projectCode, projectId, bySlugOrSource)
                ? Optional.of(toTargetView(bySlugOrSource))
                : Optional.empty();
    }

    private static boolean isEligibleSameProject(String projectCode, Long projectId, RuntimeAgentEntity candidate) {
        if (candidate == null || !Objects.equals(projectCode.trim(), candidate.getProjectCode())) {
            return false;
        }
        if (projectId != null && candidate.getProjectId() != null && !Objects.equals(projectId, candidate.getProjectId())) {
            return false;
        }
        return !Boolean.FALSE.equals(candidate.getEnabled());
    }

    private static RuntimeAgentView toTargetView(RuntimeAgentEntity e) {
        return new RuntimeAgentView(
                e.getId(), e.getProjectId(), e.getProjectCode(), e.getKeySlug(), e.getName(), e.getDescription(),
                e.getVisibility(), e.getAllowedRolesJson(), e.getEnabled(),
                e.getActiveConfigVersionId(), e.getActiveConfigVersionId(), null, "ACTIVE", RuntimeAgentConfigSnapshot.ENGINE,
                0, e.getCreatedAt(), e.getUpdatedAt(), null,
                e.getDefinitionAuthority(), e.getSourceCode(), e.getSourceRevision(), e.getSourceDigest());
    }
}
