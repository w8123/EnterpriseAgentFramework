package com.enterprise.ai.control.aicoding.work;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.work.PersonalWorkItem;

import java.time.LocalDateTime;
import java.time.ZoneId;

record AiWorkProjection(String title, String description, String state, String label, boolean report) {
    static boolean allowed(PlatformAuthenticatedSession actor, String code) {
        return code != null && !code.isBlank()
                && actor.hasResourcePermission(PlatformPermissions.PLATFORM_READ, "PROJECT", null, code);
    }

    PersonalWorkItem item(PlatformAuthenticatedSession actor, String kind, String ref, String project,
                          String revision, LocalDateTime changedAt) {
        boolean actionable = actor.hasResourcePermission(PlatformPermissions.PLATFORM_WRITE, "PROJECT", null, project)
                || ("coding".equals(kind)
                && actor.hasResourcePermission(PlatformPermissions.WORKFLOW_WRITE, "PROJECT", null, project));
        boolean readOnly = "todo".equals(state) && !actionable;
        return new PersonalWorkItem(kind, ref, project, title, description, readOnly ? "follow" : state,
                readOnly ? "仅可查看" : label, report, revision,
                changedAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), null, null);
    }
}
