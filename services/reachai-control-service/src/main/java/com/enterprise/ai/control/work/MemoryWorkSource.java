package com.enterprise.ai.control.work;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver;
import com.enterprise.ai.control.memory.PersonalMemoryProposalService;
import org.springframework.stereotype.Component;
import java.time.ZoneOffset;
import java.util.List;

@Component
public class MemoryWorkSource implements PersonalWorkSource {
    private final PersonalMemoryIdentityResolver identities;
    private final PersonalMemoryProposalService proposals;

    public MemoryWorkSource(PersonalMemoryIdentityResolver identities, PersonalMemoryProposalService proposals) {
        this.identities = identities;
        this.proposals = proposals;
    }
    public String name() { return "memory"; }

    public List<PersonalWorkItem> load(PlatformAuthenticatedSession actor) {
        var owner = identities.resolveAttestedPlatformPrincipal(actor.user(), actor.sessionId(), null);
        return proposals.pendingWork(owner).stream().map(p -> new PersonalWorkItem(
                name(), p.id(), null, "确认个人记忆变更", "在我的记忆中核对变更内容和使用范围",
                "todo", "待确认", false, p.id(),
                p.createdAt().toInstant(ZoneOffset.UTC).toEpochMilli(), null, null)).toList();
    }
}
