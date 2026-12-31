package com.enterprise.ai.control.businessresources;

import com.enterprise.ai.control.capability.BusinessMethodRevocationPort;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** Revoke name-based Control bindings only after Capability has committed a reviewed deletion. */
@Service
@RequiredArgsConstructor
public class BusinessMethodRevocation implements BusinessMethodRevocationPort {
    private final BusinessResourceDirectory projects;
    private final InternalToolReleaseService releases;
    private final JdbcTemplate db;

    @Override
    @Transactional
    public void revoke(PlatformAuthenticatedSession actor, String code, String qualifiedName, String storageName) {
        var project = projects.project(code, false);
        releases.removeMethod(actor, project, qualifiedName);
        db.update("""
                delete from control_personal_input_default
                where project_code=? and source_kind='CAPABILITY' and source_ref=?
                """, code, qualifiedName);
        var drafts = db.query("""
                select id,source_ref from control_mcp_publication_item
                where source_kind='CAPABILITY' and source_ref=? for update
                """, (rs, i) -> qualifiedName.equals(rs.getString(2)) ? rs.getLong(1) : null, qualifiedName);
        for (Long id : drafts) {
            if (id != null) db.update("delete from control_mcp_publication_item where id=?", id);
        }
        // The default database collation can ignore case. Recheck exact literals under the row lock.
        // Global, wildcard and deny rules are independent policies, never grants from this method.
        var names = List.of(qualifiedName, storageName);
        var ids = db.query("""
                select id,project_code,target_name from control_tool_acl
                where target_kind='TOOL' and permission='ALLOW' and target_name in (?,?) and target_name <> '*'
                  and ((project_id=? and (project_code=? or project_code is null))
                    or (project_id is null and project_code=?)) for update
                """, (rs, i) -> (rs.getString(2) == null || code.equals(rs.getString(2))) && names.contains(rs.getString(3))
                ? rs.getLong(1) : null, qualifiedName, storageName, project.id(), code, code);
        for (Long id : ids) {
            if (id != null) db.update("delete from control_tool_acl where id=?", id);
        }
    }
}
