package com.enterprise.ai.control.memory;

import com.enterprise.ai.common.capability.InputDefaultPolicy;
import com.enterprise.ai.control.memory.PersonalInputDefaultStore.Item;
import com.enterprise.ai.control.memory.PersonalInputDefaultStore.Option;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static com.enterprise.ai.control.memory.PersonalInputDefaultStore.changed;

@Service
@RequiredArgsConstructor
public class PersonalInputDefaultService {
    private final PersonalInputDefaultStore store;
    private final PersonalInputDefaultApplier applier;
    private final PersonalMemoryWriteGuard guard;
    private final PersonalMemoryService memories;
    private final AuthorizedInputs employees;

    @FunctionalInterface
    public interface AuthorizedInputs {
        List<InputDefaultPolicy> permittedDefaultTools(String tenant, String project, String user);
    }

    public record Change(Long id, Long revision, String bindingHash, Object value, Boolean enabled, Instant expiresAt) {}
    public record View(List<Item> items, List<Option> options, boolean unavailable) {}

    public View list(PersonalMemoryPrincipal owner) {
        var items = store.list(owner);
        try { return new View(items,options(owner,guard.generation(owner)),false); }
        catch (RuntimeException unavailable) {
            // Failure to read the capability catalog must not block deleting the owner's own historical values.
            return new View(items,List.of(),true);
        }
    }

    private List<Option> options(PersonalMemoryPrincipal owner, long generation) {
        if (!owner.ownerDomain().startsWith("BUSINESS:")) return List.of();
        String project = owner.ownerDomain().substring("BUSINESS:".length());
        var result = new ArrayList<Option>();
        for (var policy : employees.permittedDefaultTools(owner.tenantId(),project,owner.runtimeUserId())) {
            if (!project.equals(policy.projectCode()) || !applier.current(policy)) continue;
            for (var f : policy.fields()) {
                if (f.enabled()) result.add(PersonalInputDefaultApplier.option(owner,generation,policy,f));
            }
        }
        return List.copyOf(result);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Item save(PersonalMemoryPrincipal owner, Change command) {
        if (command == null || command.revision() == null || command.revision() < 0 || command.enabled() == null
                || command.bindingHash() == null || command.value() == null
                || (command.expiresAt() != null && !command.expiresAt().truncatedTo(ChronoUnit.SECONDS).isAfter(Instant.now())))
            throw invalid();
        long generation = guard.generation(owner);
        var opt = options(owner,generation).stream().filter(o -> o.bindingHash().equals(command.bindingHash()))
                .findFirst().orElseThrow(PersonalInputDefaultStore::changed);
        if (!opt.values().contains(command.value())) throw invalid();
        if (guard.lock(owner) != generation) throw changed();
        var current = store.get(owner,opt);
        if (current == null ? command.revision() != 0 || command.id() != null
                : !Objects.equals(current.id(),command.id()) || current.revision() != command.revision()) throw changed();
        if (current == null || current.expired()) memories.ensureQuota(owner);
        return store.save(owner,opt,current,command.value(),command.enabled(),command.expiresAt());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean delete(PersonalMemoryPrincipal owner, long id, long revision) {
        if (id < 1 || revision < 1) throw invalid();
        guard.lock(owner);
        store.delete(owner,id,revision);
        return true;
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,"请核对默认值、可用选项及有效期");
    }
}
