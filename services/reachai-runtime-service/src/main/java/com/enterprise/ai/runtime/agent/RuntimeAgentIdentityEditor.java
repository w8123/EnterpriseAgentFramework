package com.enterprise.ai.runtime.agent;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentIdentityEdit;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Objects;

/** Runs inside the draft writer's transaction, after the original revision was checked under row lock. */
final class RuntimeAgentIdentityEditor {
    private RuntimeAgentIdentityEditor() {}

    static boolean apply(RuntimeAgentMapper agents, RuntimeAgentSkillBindingMapper skills, ObjectMapper json,
                      RuntimeAgentEntity current, AgentIdentityEdit edit) {
        if (!StringUtils.hasText(edit.name()) || edit.name().length() > 128
                || edit.description() != null && edit.description().length() > 512
                || edit.allowedRoles() == null || edit.allowedRoles().stream().anyMatch(role -> !StringUtils.hasText(role))) {
            throw new IllegalArgumentException("Invalid Agent name, description or role list");
        }
        boolean move = !Objects.equals(current.getProjectId(), edit.projectId())
                || !Objects.equals(current.getProjectCode(), edit.projectCode());
        if (move && (edit.projectId() == null || edit.projectId() <= 0 || !StringUtils.hasText(edit.projectCode()))) {
            throw new IllegalArgumentException("A project change requires both project id and code");
        }
        if (move && skills.selectCount(Wrappers.<RuntimeAgentSkillBindingEntity>lambdaQuery()
                .eq(RuntimeAgentSkillBindingEntity::getAgentId, current.getId())
                .eq(RuntimeAgentSkillBindingEntity::getVisibility, "PROJECT")) > 0) {
            throw new RuntimeAgentDraftConflictException();
        }
        String roles;
        try {
            roles = edit.allowedRoles().isEmpty() ? null
                    : json.writeValueAsString(edit.allowedRoles().stream().map(String::trim).distinct().toList());
        } catch (JsonProcessingException malformed) {
            throw new IllegalArgumentException("Invalid Agent role list", malformed);
        }
        agents.update(null, Wrappers.<RuntimeAgentEntity>lambdaUpdate()
                .eq(RuntimeAgentEntity::getId, current.getId())
                .set(RuntimeAgentEntity::getName, edit.name().trim())
                .set(RuntimeAgentEntity::getDescription, StringUtils.hasText(edit.description()) ? edit.description() : null)
                .set(RuntimeAgentEntity::getAllowedRolesJson, roles)
                .set(RuntimeAgentEntity::getProjectId, edit.projectId())
                .set(RuntimeAgentEntity::getProjectCode, edit.projectCode())
                .set(RuntimeAgentEntity::getUpdatedAt, LocalDateTime.now()));
        return move || !Objects.equals(roles, current.getAllowedRolesJson());
    }
}
