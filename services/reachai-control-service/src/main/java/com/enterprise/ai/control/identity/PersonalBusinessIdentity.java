package com.enterprise.ai.control.identity;

import com.enterprise.ai.control.identity.BusinessUserSyncService.BusinessSystemAccount;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

/** Resolve one personnel affiliation and one current account, including its own tenant and roles. */
@Service
@RequiredArgsConstructor
public class PersonalBusinessIdentity {
    private final JdbcTemplate db;

    public record Target(String tenant, long businessUserId, BusinessSystemAccount account) {}
    public enum Problem { MISSING, AMBIGUOUS }
    public record Resolution(Target target, Problem problem) {}
    private record Binding(String tenant, long businessUserId, String project, String account, String name) {}

    /** Same-person checks must also include linked employees with missing or ambiguous accounts. */
    public List<Long> personnel(long platformUser) {
        return db.queryForList("select business_user_id from control_personnel_identity where user_id=?",
                Long.class, platformUser);
    }

    /** Only verified, unambiguous current accounts may contribute employee work. */
    public List<Target> activeTargets(long platformUser) {
        return db.queryForList("""
                select distinct e.app_id from control_personnel_identity i
                join control_external_user_binding e on e.business_user_id=i.business_user_id
                where i.user_id=? and e.status='ACTIVE'
                """, String.class, platformUser).stream().filter(Objects::nonNull)
                .map(project -> resolve(platformUser, project).target()).filter(Objects::nonNull).toList();
    }

    public Resolution resolve(long platformUser, String project) {
        var bindings = db.query("""
                select b.tenant_id, b.id, e.app_id, e.external_user_id, e.external_user_name, e.tenant_id
                  from control_platform_user u
                  join control_personnel_identity i on i.user_id=u.id
                  join control_business_user b on b.id=i.business_user_id
                  join control_external_user_binding e on e.business_user_id=b.id and e.tenant_id=b.tenant_id
                 where u.id=? and u.status='ACTIVE' and b.status='ACTIVE' and e.status='ACTIVE' and e.app_id=?
                 limit 2
                """, (rs,row) -> {
            var tenant = rs.getString(1);
            var account = rs.getString(4);
            if (!project.equals(rs.getString(3)) || tenant == null || tenant.isBlank()
                    || !tenant.equals(rs.getString(6)) || !tenant.equals(tenant.trim())
                    || account == null || account.isBlank() || !account.equals(account.trim())) return null;
            return new Binding(tenant, rs.getLong(2), project, account, rs.getString(5));
        }, platformUser, project);
        if (bindings.isEmpty()) return new Resolution(null, Problem.MISSING);
        if (bindings.size() != 1 || bindings.get(0) == null) return new Resolution(null, Problem.AMBIGUOUS);
        Binding b = bindings.get(0);
        List<String> roles = db.query("""
                select tenant_id,app_id,external_user_id,role_code
                  from control_external_user_role_binding
                 where business_user_id=? and tenant_id=? and app_id=? and external_user_id=? and status='ACTIVE'
                """, (rs,row) -> b.tenant().equals(rs.getString(1)) && b.project().equals(rs.getString(2))
                && b.account().equals(rs.getString(3)) ? rs.getString(4) : null,
                b.businessUserId(), b.tenant(), project, b.account()).stream()
                .filter(Objects::nonNull).filter(role -> !role.isBlank()).distinct().toList();
        return new Resolution(new Target(b.tenant(), b.businessUserId(),
                new BusinessSystemAccount(project, b.account(), b.name(), roles)), null);
    }
}
