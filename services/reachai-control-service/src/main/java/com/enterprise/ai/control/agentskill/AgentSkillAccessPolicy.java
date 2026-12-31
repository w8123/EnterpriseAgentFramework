package com.enterprise.ai.control.agentskill;

import com.enterprise.ai.control.agentskill.AgentSkillContracts.SkillSummary;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.ResourceAccessService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Locale;
import java.util.Set;

/** Enforces real owner/project visibility instead of treating scope as a display label. */
@Component
public class AgentSkillAccessPolicy {

    private static final Set<String> GLOBAL_GOVERNANCE_PERMISSIONS = Set.of(
            "skill:review", "skill:publish", "skill:script:approve");

    private ResourceAccessService resources;

    @Autowired
    void setResources(ResourceAccessService resources) {
        this.resources = resources;
    }

    public boolean independent(SkillSummary skill) {
        return skill != null && "INDEPENDENT".equals(normalizedVisibility(skill.visibility()));
    }

    private boolean resource(PlatformAuthenticatedSession session, SkillSummary skill, String action) {
        return resources != null && skill.id() != null && !StringUtils.hasText(skill.projectCode())
                && resources.allows(session, "SKILL", skill.id().toString(), action);
    }

    public boolean canManage(PlatformAuthenticatedSession session, SkillSummary skill) {
        return independent(skill) && resource(session, skill, "MANAGE");
    }

    public boolean canReadFiles(PlatformAuthenticatedSession session, SkillSummary skill) {
        return canAccess(session, "skill:read", skill)
                && (!independent(skill) || resource(session, skill, "FILE_READ"));
    }

    public boolean canDownload(PlatformAuthenticatedSession session, SkillSummary skill) {
        return canAccess(session, "skill:read", skill)
                && (!independent(skill) || resource(session, skill, "DOWNLOAD"));
    }

    public void requirePermission(PlatformAuthenticatedSession session, String permission) {
        if (!hasAnyPermission(session, permission)) {
            throw AgentSkillException.forbidden(
                    "platform permission is required: " + permission);
        }
    }

    public boolean canAccess(PlatformAuthenticatedSession session,
                             String permission,
                             SkillSummary skill) {
        if (skill == null || !hasAnyPermission(session, permission)) return false;
        if (independent(skill)) {
            return switch (permission) {
                case "skill:read" -> resource(session, skill, "READ");
                case "skill:import" -> resource(session, skill, "IMPORT");
                case "skill:publish" -> resource(session, skill, "PUBLISH");
                case "skill:review" -> resource(session, skill, "REVIEW");
                case "skill:bind" -> independentBindingPermission(session) && resource(session, skill, "USE");
                case "skill:script:approve" -> resource(session, skill, "SCRIPT");
                default -> false;
            };
        }
        if (isPlatformAdmin(session)) return true;
        String visibility = normalizedVisibility(skill.visibility());
        return switch (visibility) {
            case "PRIVATE" -> sameUser(skill.ownerUserId(), session);
            case "PROJECT" -> StringUtils.hasText(skill.projectCode())
                    && session.hasResourcePermission(permission, "PROJECT", null, skill.projectCode());
            case "SHARED", "PUBLIC" -> !GLOBAL_GOVERNANCE_PERMISSIONS.contains(permission)
                    || session.hasGlobalPermission(permission);
            default -> false;
        };
    }

    public void requireAccess(PlatformAuthenticatedSession session,
                              String permission,
                              SkillSummary skill) {
        requirePermission(session, permission);
        if (!canAccess(session, permission, skill)) {
            // Do not reveal private package identities to callers outside the scope.
            throw AgentSkillException.notFound("Skill not found in the caller's accessible scope");
        }
    }

    public boolean canEditMetadata(PlatformAuthenticatedSession session, SkillSummary skill) {
        if (skill == null || session == null) return false;
        if (independent(skill)) return resource(session, skill, "WRITE");
        if (isPlatformAdmin(session)) return true;
        String visibility = normalizedVisibility(skill.visibility());
        return switch (visibility) {
            case "PRIVATE" -> sameUser(skill.ownerUserId(), session)
                    && (hasAnyPermission(session, "skill:import") || hasAnyPermission(session, "skill:publish"));
            case "PROJECT" -> StringUtils.hasText(skill.projectCode())
                    && (session.hasResourcePermission("skill:import", "PROJECT", null, skill.projectCode())
                    || session.hasResourcePermission("skill:publish", "PROJECT", null, skill.projectCode()));
            case "SHARED", "PUBLIC" -> session.hasGlobalPermission("skill:publish");
            default -> false;
        };
    }

    public void requireEditMetadata(PlatformAuthenticatedSession session, SkillSummary skill) {
        requireAccess(session, "skill:read", skill);
        if (!canEditMetadata(session, skill)) {
            throw AgentSkillException.forbidden("当前账号没有编辑该 Skill 基本信息的权限");
        }
    }

    public boolean canAuthorVersion(PlatformAuthenticatedSession session, SkillSummary skill) {
        if (skill == null || session == null) return false;
        if ("reachai".equalsIgnoreCase(skill.publisher())) return false;
        if (independent(skill)) return resource(session, skill, "WRITE") && canReadFiles(session, skill);
        if (isPlatformAdmin(session)) return true;
        String visibility = normalizedVisibility(skill.visibility());
        return switch (visibility) {
            case "PRIVATE" -> sameUser(skill.ownerUserId(), session) && hasAnyPermission(session, "skill:import");
            case "PROJECT" -> StringUtils.hasText(skill.projectCode())
                    && session.hasResourcePermission("skill:import", "PROJECT", null, skill.projectCode());
            case "SHARED", "PUBLIC" -> session.hasGlobalPermission("skill:import")
                    && session.hasGlobalPermission("skill:publish");
            default -> false;
        };
    }

    public void requireAuthorVersion(PlatformAuthenticatedSession session, SkillSummary skill) {
        requireAccess(session, "skill:read", skill);
        if ("reachai".equalsIgnoreCase(skill.publisher())) {
            throw AgentSkillException.forbidden("官方内置 Skill 内容只读，仅支持修改显示名称与简介");
        }
        if (!canAuthorVersion(session, skill)) {
            throw AgentSkillException.forbidden("当前账号没有在线编辑该 Skill 内容并生成新版本的权限");
        }
    }

    public boolean canDirectPublish(PlatformAuthenticatedSession session, SkillSummary skill, boolean hasScripts) {
        return !hasScripts
                && canAccess(session, "skill:review", skill)
                && canAccess(session, "skill:publish", skill);
    }

    public boolean canReadAgent(PlatformAuthenticatedSession session, String agentId, String projectCode) {
        if (registeredApp("AGENT", agentId, projectCode)) {
            return resources.allows(session, "AGENT", agentId, "READ");
        }
        return canReadAgentProject(session, projectCode);
    }

    public boolean canReadAgentProject(PlatformAuthenticatedSession session, String projectCode) {
        if (session == null || !hasAnyPermission(session, "agent:read")) return false;
        if (isPlatformAdmin(session)) return true;
        return StringUtils.hasText(projectCode)
                ? session.hasResourcePermission("agent:read", "PROJECT", null, projectCode.trim())
                : session.hasGlobalPermission("agent:read");
    }

    public void requireImportScope(PlatformAuthenticatedSession session,
                                   String permission,
                                   String visibility,
                                   String projectCode) {
        requirePermission(session, permission);
        String normalized = normalizedVisibility(visibility);
        if ("INDEPENDENT".equals(normalized)) {
            if (StringUtils.hasText(projectCode) || resources == null || !resources.canCreate(session, "SKILL")) {
                throw AgentSkillException.forbidden("Independent Skill creation denied");
            }
            return;
        }
        if ("PROJECT".equals(normalized)) {
            if (!StringUtils.hasText(projectCode)
                    || !session.hasResourcePermission(permission, "PROJECT", null, projectCode.trim())) {
                throw AgentSkillException.forbidden(
                        "Project-scoped Skill import requires permission for the target project");
            }
            return;
        }
        if (("SHARED".equals(normalized) || "PUBLIC".equals(normalized))
                && !session.hasGlobalPermission(permission)) {
            throw AgentSkillException.forbidden(
                    "Shared or public Skill import requires a global platform permission");
        }
    }

    public void requireAgentProject(SkillSummary skill, String agentProjectCode) {
        if (!canBindToAgentProject(skill, agentProjectCode)) {
            throw AgentSkillException.forbidden(
                    "Project-scoped Skill can only be bound to an Agent in the same project");
        }
    }

    /** A readable/public Skill never grants write access to an Agent in another project. */
    public void requireAgentBindScope(PlatformAuthenticatedSession session,
                                      String permission,
                                      String agentProjectCode) {
        requirePermission(session, permission);
        boolean allowed = StringUtils.hasText(agentProjectCode)
                ? session.hasResourcePermission(permission, "PROJECT", null, agentProjectCode.trim())
                : session.hasGlobalPermission(permission);
        if (!allowed) {
            throw AgentSkillException.forbidden(
                    "Binding a Skill requires permission for the target Agent project");
        }
    }

    public boolean registeredApp(String kind, String id, String projectCode) {
        return resources != null && !StringUtils.hasText(projectCode) && StringUtils.hasText(id)
                && resources.isRegistered(kind, id);
    }

    private boolean independentBindingPermission(PlatformAuthenticatedSession session) {
        return session.hasGlobalPermission("skill:bind")
                || session.permissionGrants().stream().anyMatch(grant -> "INDEPENDENT".equals(grant.scopeType())
                        && "*".equals(grant.scopeValue()) && "skill:bind".equals(grant.permissionCode()));
    }

    public void requireAppScope(PlatformAuthenticatedSession session, String kind, String id) {
        requirePermission(session, "skill:bind");
        if (!independentBindingPermission(session) || resources == null || !resources.allows(session, kind, id, "READ")) {
            throw AgentSkillException.forbidden("Application resource access denied");
        }
    }

    public boolean canBindToApp(SkillSummary skill, String kind, String id) {
        if (independent(skill)) {
            return resources != null && skill.id() != null && !StringUtils.hasText(skill.projectCode())
                    && resources.allowsUse(kind, id, "SKILL", skill.id().toString());
        }
        return skill != null && Set.of("SHARED", "PUBLIC").contains(normalizedVisibility(skill.visibility()))
                && "reachai".equalsIgnoreCase(skill.publisher());
    }

    public boolean canBindToAgentProject(SkillSummary skill, String agentProjectCode) {
        if (independent(skill)) return false;
        if (skill == null || !"PROJECT".equals(normalizedVisibility(skill.visibility()))) return true;
        return StringUtils.hasText(skill.projectCode())
                && StringUtils.hasText(agentProjectCode)
                && skill.projectCode().trim().equals(agentProjectCode.trim());
    }

    /**
     * Project AI Coding credentials do not carry a human owner identity. They
     * may bind shared/public packages and project packages from the exact same
     * project, but can never discover or bind a user's PRIVATE package.
     */
    public boolean canBindWithProjectCredential(SkillSummary skill, String agentProjectCode) {
        if (skill == null) return false;
        return switch (normalizedVisibility(skill.visibility())) {
            case "PROJECT" -> StringUtils.hasText(skill.projectCode())
                    && StringUtils.hasText(agentProjectCode)
                    && skill.projectCode().trim().equals(agentProjectCode.trim());
            case "SHARED", "PUBLIC" -> true;
            default -> false;
        };
    }

    public void requireProjectCredentialBind(SkillSummary skill, String agentProjectCode) {
        if (!canBindWithProjectCredential(skill, agentProjectCode)) {
            // Keep PRIVATE and out-of-project package identities undiscoverable.
            throw AgentSkillException.notFound(
                    "Skill not found in the AI Coding project's bindable scope");
        }
    }

    private boolean hasAnyPermission(PlatformAuthenticatedSession session, String permission) {
        return session != null && session.permissions() != null
                && (session.permissions().contains(permission) || session.permissions().contains("*"));
    }

    private boolean sameUser(Long ownerUserId, PlatformAuthenticatedSession session) {
        return ownerUserId != null && session != null && session.user() != null
                && ownerUserId.equals(session.user().getId());
    }

    private boolean isPlatformAdmin(PlatformAuthenticatedSession session) {
        return session != null && session.roles() != null
                && session.roles().stream().anyMatch("PLATFORM_ADMIN"::equalsIgnoreCase);
    }

    private String normalizedVisibility(String value) {
        return StringUtils.hasText(value) ? value.trim().toUpperCase(Locale.ROOT) : "PRIVATE";
    }
}
