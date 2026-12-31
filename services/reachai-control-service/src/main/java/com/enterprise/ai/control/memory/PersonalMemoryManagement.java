package com.enterprise.ai.control.memory;

import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.memory.PersonalMemorySettingsService.Settings;
import com.enterprise.ai.control.memory.PersonalMemoryProposalService.Pending;
import com.enterprise.ai.control.memory.PersonalMemoryProposalService.Receipt;
import com.enterprise.ai.control.memory.PersonalMemoryService.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@Service
@RequiredArgsConstructor
public class PersonalMemoryManagement {
    private final PersonalMemoryService memories;
    private final PersonalMemorySettingsService settings;
    private final PersonalMemoryProposalService proposals;
    private final PersonalMemorySharedManagementService shared;

    public record Preferences(Settings settings, List<Pending> proposals, String account, String domain,
                              List<PersonalMemorySharedManagementService.SharedSystem> sharedSystems,
                              boolean sharingUnavailable) {}
    public record Decision(boolean confirm) {}
    public record Preview(String revision, int total, int groups, int defaults, String account, String domain) {}

    public Preferences preferences(PersonalMemoryPrincipal owner) {
        var local = settings.get(owner);
        var pending = proposals.list(owner);
        List<PersonalMemorySharedManagementService.SharedSystem> systems;
        try {
            systems = local.sharingEnabled() ? shared.systems(owner) : List.of();
        } catch (org.springframework.dao.DataAccessException unavailable) {
            return new Preferences(local,pending,owner.runtimeUserId(),owner.ownerDomain(),List.of(),true);
        }
        return new Preferences(local,pending,owner.runtimeUserId(),owner.ownerDomain(),systems,false);
    }
    public Settings configure(PersonalMemoryPrincipal owner, Settings value) {
        return settings.save(owner,value);
    }
    public Receipt decide(PersonalMemoryPrincipal owner, String id, Decision decision) {
        return proposals.decide(owner,id,decision.confirm());
    }
    public Preview preview(PersonalMemoryPrincipal owner) {
        var before = memories.erasePreview(owner);
        return new Preview(before.revision(),before.total(),before.groups(),before.defaults(),owner.runtimeUserId(),owner.ownerDomain());
    }
    public EraseAllView erase(PersonalMemoryPrincipal owner, EraseAllCommand command) {
        if (command.expectedRevision() == null || command.expectedRevision().isBlank())
            throw new ResponseStatusException(HttpStatus.CONFLICT,"请刷新清空范围并确认记录数量");
        return memories.eraseAll(owner,command);
    }
}
