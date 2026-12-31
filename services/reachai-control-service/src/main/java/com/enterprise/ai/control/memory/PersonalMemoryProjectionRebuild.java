package com.enterprise.ai.control.memory;

import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/** Operator-invoked backfill for one attested business account. No HTTP or agent write surface. */
@Component
@ConditionalOnProperty(name = "reachai.context.personal-memory.rebuild", havingValue = "true")
@RequiredArgsConstructor
@Slf4j
public class PersonalMemoryProjectionRebuild implements ApplicationRunner {
    private final PersonalMemoryMapper memories;
    private final PersonalMemoryIndexOutboxService outbox;
    private final PersonalMemorySettingsService settings;
    private final PersonalMemoryWriteGuard guard;

    @Override
    @Transactional
    public void run(ApplicationArguments arguments) {
        if (!arguments.containsOption("reindex-personal-memory")) return;
        String tenant = option(arguments, "memory-tenant");
        String project = option(arguments, "memory-project");
        var scope = PersonalMemoryScope.of(project);
        var owner = PersonalMemoryPrincipal.business(tenant, option(arguments, "memory-owner"), project);
        if (!outbox.acceptsProject(project)) throw new IllegalStateException("memory projection not enabled for project");
        guard.lock(owner);
        if (!settings.get(owner).readEnabled()) throw new IllegalStateException("owner has disabled memory reads");
        // Take the same writer lock as deletion. A concurrent delete either wins before
        // this snapshot, or gets the later outbox version and supersedes this rebuild.
        var rows = memories.selectOwnedForUpdate(owner.tenantId(), owner.runtimeUserId(), owner.ownerDomain());
        var now = LocalDateTime.now();
        int queued = 0;
        for (var row : rows) {
            if (!owner.tenantId().equals(row.getTenantId()) || !owner.runtimeUserId().equals(row.getOwnerId())
                    || !owner.ownerDomain().equals(row.getOwnerDomain()) || row.getRevisionKey() == null
                    || row.getExpiresAt() != null && !row.getExpiresAt().isAfter(now)) continue;
            boolean personal = row.getProjectCode() == null && PersonalMemoryScope.PERSONAL_KEY.equals(row.getScopeKey());
            boolean current = project.equals(row.getProjectCode()) && scope.key().equals(row.getScopeKey());
            if (!personal && !current) continue;
            outbox.enqueueUpsert(owner, row);
            queued++;
        }
        log.info("Personal memory projection rebuild: scanned={}, enqueued={}", rows.size(), queued);
    }

    private static String option(ApplicationArguments args, String name) {
        List<String> values = args.getOptionValues(name);
        if (values == null || values.size() != 1 || values.get(0).isBlank()) {
            throw new IllegalArgumentException("exactly one " + name + " is required");
        }
        return values.get(0).trim();
    }
}
