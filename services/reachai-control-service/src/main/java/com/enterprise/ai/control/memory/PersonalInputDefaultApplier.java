package com.enterprise.ai.control.memory;

import com.enterprise.ai.common.capability.InputDefaultPolicy;
import com.enterprise.ai.control.memory.PersonalInputDefaultStore.Option;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

import static com.enterprise.ai.common.capability.InputDefaultPolicy.fingerprint;

/** Called after the final employee ACL check for a pinned read. Never invoked by a write or a workflow. */
@Service
@RequiredArgsConstructor
public class PersonalInputDefaultApplier {
    private final PersonalInputDefaultStore store;
    private final PersonalMemorySettingsService settings;
    private final Catalog catalog;
    private final PersonalMemoryWriteGuard guard;

    /** Supplied by signed Runtime calls only, not part of the model's argument schema. */
    public record Context(int version, String identitySource, boolean memoryRead,
                          String agentId, String sessionId, String turnId) {
        public boolean trusted() {
            // v1 authorizes a lookup. v2 only asks us to prevent widening a query during a CONTEXT outage.
            return ((version == 1 && memoryRead) || (version == 2 && !memoryRead))
                    && "EMBED_SESSION".equals(identitySource)
                    && valid(agentId) && valid(sessionId) && valid(turnId);
        }
        private static boolean valid(String id) { return id != null && !id.isBlank() && id.length() <= 256; }
    }

    public record Applied(Map<String,Object> arguments, List<String> labels) {}

    @FunctionalInterface
    public interface Catalog {
        InputDefaultPolicy currentPolicy(String project, String kind, String ref);
    }

    boolean current(InputDefaultPolicy p) {
        return p.equals(catalog.currentPolicy(p.projectCode(),p.sourceKind(),p.sourceRef()).enabledOnly());
    }

    static Option option(PersonalMemoryPrincipal owner, long generation, InputDefaultPolicy p, InputDefaultPolicy.Field f) {
        String token = fingerprint(PersonalMemoryWriteGuard.ownerKey(owner),Long.toString(generation),p.projectCode(),
                p.environment(),p.sourceKind(),p.sourceRef(),p.contractHash(),Long.toString(p.revision()),f.key());
        return new Option(p.projectCode(),p.environment(),p.sourceKind(),p.sourceRef(),f.key(),f.label(),token,f.values());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Applied apply(PersonalMemoryPrincipal owner, String project, InputDefaultPolicy policy, Context context,
                         Map<String,Object> arguments) {
        var unchanged = new Applied(arguments,List.of());
        if (context == null || !context.trusted() || policy == null || !project.equals(policy.projectCode())
                || !owner.ownerDomain().equals("BUSINESS:" + project)) return unchanged;
        boolean http = "HTTP_API".equals(policy.sourceKind());
        var missing = policy.fields().stream().filter(f -> f.enabled() && !arguments.containsKey(f.key()))
                .filter(f -> !http || !arguments.containsKey("queryParams." + f.key())
                        && !(arguments.get("queryParams") instanceof Map<?,?> query && query.containsKey(f.key())))
                .toList();
        if (!context.memoryRead()) {
            // Use only the published declaration. Never read private settings or values on a v2 request.
            if (missing.stream().anyMatch(InputDefaultPolicy.Field::affectsScope)) throw reconfirm();
            return unchanged;
        }
        boolean malformedQuery = http && arguments.containsKey("queryParams")
                && !(arguments.get("queryParams") instanceof Map<?,?>);
        var scoped = policy.fields().stream().filter(f -> f.enabled() && f.affectsScope()).toList();
        if (missing.isEmpty() && scoped.isEmpty()) return unchanged;
        try {
            // Only consult the catalog if we might apply a default. Never hold a lock across dispatch.
            boolean mayRead = !missing.isEmpty() && !malformedQuery && settings.get(owner).readEnabled();
            boolean current = mayRead && current(policy);
            long generation = guard.lock(owner);
            // A model may retry the tool with new arguments after seeing a narrow result.
            // Keep each scope already supplied by Control fixed for this turn only. Other
            // fields (pagination, etc.) may vary, and a new user turn may override it.
            String turn = fingerprint(PersonalMemoryWriteGuard.ownerKey(owner),context.agentId(),
                    context.sessionId(),context.turnId(),project,policy.sourceKind(),policy.sourceRef());
            Map<String,String> pinned = new HashMap<>();
            for (var field : scoped) {
                String key = scopeReceipt(turn,field.key());
                var previous = guard.lookup(key,generation);
                if (previous == null) continue;
                if (!missing.contains(field)) throw reconfirm();
                pinned.put(field.key(),previous.digest());
            }
            if (!mayRead || !settings.get(owner).readEnabled()) {
                if (!pinned.isEmpty()) throw reconfirm();
                return unchanged;
            }
            var merged = new LinkedHashMap<>(arguments);
            var labels = new ArrayList<String>();
            var evidence = new ArrayList<String>();
            for (var f : missing) {
                var opt = option(owner,generation,policy,f);
                var item = store.get(owner,opt);
                if (item == null || !item.enabled()) {
                    if (pinned.containsKey(f.key())) throw reconfirm();
                    continue;
                }
                if (!current || item.expired() || !opt.bindingHash().equals(item.bindingHash())
                        || !opt.values().contains(item.value())) {
                    if (f.affectsScope()) throw reconfirm();
                    continue;
                }
                merged.put(f.key(),item.value());
                labels.add(f.label());
                String proof = fingerprint(opt.bindingHash(), Long.toString(item.id()), Long.toString(item.revision()));
                if (f.affectsScope()) {
                    String prior = pinned.get(f.key());
                    if (prior == null) guard.record(scopeReceipt(turn,f.key()),generation,0,proof);
                    else if (!prior.equals(proof)) throw reconfirm();
                }
                evidence.add(proof);
            }
            // Pin the selected defaults (including absence) per request and omitted field set.
            String receipt = "input:" + fingerprint(PersonalMemoryWriteGuard.ownerKey(owner),context.agentId(),
                    context.sessionId(),context.turnId(),project,policy.sourceKind(),policy.sourceRef(),
                    fingerprint(missing.stream().map(InputDefaultPolicy.Field::key).sorted().toArray(String[]::new)));
            String digest = fingerprint(evidence.toArray(String[]::new));
            var previous = guard.lookup(receipt,generation);
            if (previous == null) guard.record(receipt,generation,0,digest);
            else if (!previous.digest().equals(digest)) throw reconfirm();
            return labels.isEmpty() ? unchanged : new Applied(Collections.unmodifiableMap(merged),List.copyOf(labels));
        } catch (ReconfirmationRequired stale) {
            throw stale;
        } catch (RuntimeException unavailable) {
            if (!scoped.isEmpty()) throw reconfirm();
            return unchanged;
        }
    }

    private static String scopeReceipt(String turn, String field) {
        return "scope:" + fingerprint(turn,field);
    }

    public static final class ReconfirmationRequired extends RuntimeException {}
    private static ReconfirmationRequired reconfirm() { return new ReconfirmationRequired(); }
}
