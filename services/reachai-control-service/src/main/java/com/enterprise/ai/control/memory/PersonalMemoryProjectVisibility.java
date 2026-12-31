package com.enterprise.ai.control.memory;

import com.enterprise.ai.control.identity.BusinessUserSyncService;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/** Only controls the personal management picker. Execution uses the independently verified call scope. */
@Component
@RequiredArgsConstructor
public class PersonalMemoryProjectVisibility {
    private final BusinessUserSyncService businessUsers;
    private final PlatformRequestAuthorization authorization;

    public Predicate<String> permitted(PersonalMemoryPrincipal owner) {
        if (owner.ownerDomain().startsWith("BUSINESS:")) {
            String origin = owner.ownerDomain().substring("BUSINESS:".length());
            Set<String> active = businessUsers.activeBusinessUserId(owner.tenantId(), origin, owner.runtimeUserId())
                    .map(id -> businessUsers.activeAppIds(owner.tenantId(), id)).orElse(Set.of());
            return active::contains;
        }
        if (owner.platformUserId() == null || owner.platformSessionId() == null
                || !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes request)) {
            return code -> false;
        }
        var session = authorization.requireAuthenticated(request.getRequest());
        if (session.user() == null || !owner.platformUserId().equals(session.user().getId())
                || !Objects.equals(owner.platformSessionId(), session.sessionId())) return code -> false;
        return code -> session.hasResourcePermission(PlatformPermissions.PLATFORM_READ, "PROJECT", null, code)
                || session.hasResourcePermission(PlatformPermissions.AGENT_READ, "PROJECT", null, code);
    }
}
