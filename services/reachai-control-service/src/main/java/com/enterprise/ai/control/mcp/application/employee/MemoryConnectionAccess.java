package com.enterprise.ai.control.mcp.application.employee;

import com.enterprise.ai.control.mcp.application.port.AiToolConnectionRepository;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.memory.PersonalMemoryProposalService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/** Recheck a proposal's original employee connection without persisting any bearer credentials. */
@Component
@RequiredArgsConstructor
public class MemoryConnectionAccess implements PersonalMemoryProposalService.ConnectionAccess {
    private final AiToolConnectionRepository connections;
    private final EmployeeOperationService operations;
    private final com.enterprise.ai.control.identity.PlatformAiConnectionService platform;

    @Override
    public boolean valid(long id, PersonalMemoryPrincipal principal, String project) {
        if (PersonalMemoryPrincipal.PLATFORM_DOMAIN.equals(principal.ownerDomain())) {
            return platform.permitsMemoryChange(id,principal.platformUserId(),project);
        }
        return connections.findById(id).filter(c -> c.usable(LocalDateTime.now()))
                .filter(c -> EmployeeMemoryTools.owner(c).equals(principal))
                .filter(operations::hasActiveOrigin)
                .filter(c -> c.systems().stream().anyMatch(system ->
                        (project == null || system.projectCode().equalsIgnoreCase(project))
                                && operations.usableSystem(c, system).isPresent())).isPresent();
    }
}
