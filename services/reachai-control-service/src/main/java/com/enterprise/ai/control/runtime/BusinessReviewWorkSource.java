package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.BusinessWriteReviewAccess;
import com.enterprise.ai.control.work.PersonalWorkItem;
import com.enterprise.ai.control.work.PersonalWorkSource;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.*;

/** Review authority and the pending state belong to individual steps, not to the entire plan. */
@Component
@RequiredArgsConstructor
class BusinessReviewWorkSource implements PersonalWorkSource {
    private final BusinessWriteStore store;
    private final BusinessWriteReviewAccess reviews;

    public String name() { return "review"; }

    public List<PersonalWorkItem> load(PlatformAuthenticatedSession actor) {
        long user = actor.user().getId();
        long now = System.currentTimeMillis();
        var allowed = new HashMap<String,Boolean>();
        var items = new ArrayList<PersonalWorkItem>();
        for (var p : store.reviewQueue(user, BusinessWriteReviewAccess.projects(actor))) {
            if (p.owner() == user) continue;
            for (int i = 0; i < p.data().steps().size(); i++) {
                var step = p.data().steps().get(i);
                boolean reconcile = BusinessWriteService.needsReconciliation(p, step, now);
                if (!reconcile && !BusinessWriteService.needsApproval(p, step, now)) continue;
                String project = step.step().projectCode();
                if (!allowed.computeIfAbsent(project, code -> reviews.permits(actor.permissionGrants(), code)
                        && reviews.current(user, code))) continue;
                items.add(new PersonalWorkItem(name(), p.id(), project, step.label(), "应用写入 · 第 " + (i + 1) + " 步",
                        "todo", reconcile ? "需核对执行回执" : "待我审批", false, String.valueOf(p.revision()),
                        p.updated(), null, String.valueOf(i)));
            }
        }
        return items;
    }
}
