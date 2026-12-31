package com.enterprise.ai.control.memory;

import com.enterprise.ai.control.memory.PersonalMemoryIdentityLinkLookup.LinkedOwner;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.memory.PersonalMemoryService.QueryCommand;
import com.enterprise.ai.control.memory.PersonalMemoryService.QueryHit;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/** Internal query for a verified owner; not an authorization boundary for request parameters. */
@Service
public class PersonalMemorySharedQueryService {
    private static final int MAX_LINKS = 32;
    private final PersonalMemoryService memories;
    private final PersonalMemoryIdentityLinkLookup links;

    public PersonalMemorySharedQueryService(PersonalMemoryService memories, PersonalMemoryIdentityLinkLookup links) {
        this.memories = memories;
        this.links = links;
    }

    public SharedResult query(PersonalMemoryPrincipal owner, QueryCommand command) {
        if (owner == null || command == null) throw new IllegalArgumentException("verified owner and query are required");
        var plan = new PersonalMemoryLocalRecall(command);
        var own = memories.queryCandidates(owner,command,plan);
        var candidates = new ArrayList<SharedHit>();
        own.hits().forEach(hit -> candidates.add(new SharedHit(owner,null,hit)));
        boolean truncated = own.truncated();
        if (!supportsSharing(owner)) return plan.select(candidates,truncated,false);
        long started = System.nanoTime();
        List<LinkedOwner> linked;
        try { linked = links.linkedOwners(owner); }
        catch (RuntimeException unavailable) { return plan.select(candidates,truncated,true); }
        if (linked.isEmpty()) return plan.select(candidates,truncated,false);
        boolean partial = linked.size() > MAX_LINKS;
        var peers = linked.stream().limit(MAX_LINKS).toList();
        var verified = new LinkedHashMap<LinkedOwner,List<QueryHit>>();
        for (int start = 0; start < peers.size(); start += BATCH_SIZE) {
            if (overBudget(started)) { partial = true; break; }
            var batch = peers.subList(start,Math.min(peers.size(),start+BATCH_SIZE));
            try {
                var rows = memories.linkedCandidates(batch.stream().map(LinkedOwner::owner).toList(),command,plan);
                for (var peer : batch) {
                    if (rows.containsKey(peer.owner())) verified.put(peer,rows.get(peer.owner()));
                    else partial = true;
                }
            } catch (RuntimeException unavailable) { partial = true; }
        }
        // Recheck the exact link, binding, account and sharing grants after every canonical read.
        if (!verified.isEmpty()) {
            try {
                var current = Set.copyOf(links.linkedOwners(owner));
                for (var entry : verified.entrySet()) {
                    var peer = entry.getKey();
                    if (!current.contains(peer)) continue;
                    for (var hit : entry.getValue()) {
                        if (hit.projectCode() == null && (!partial || hit.semanticKey() == null))
                            candidates.add(new SharedHit(peer.owner(),peer.linkId(),hit));
                    }
                }
            } catch (RuntimeException unavailable) { return plan.select(candidates,truncated,true); }
        }
        return plan.select(candidates,truncated || partial,partial);
    }

    // Do not launch another peer batch after the deadline. A single batch also has a JDBC timeout.
    private static final int BATCH_SIZE = 8;
    private boolean overBudget(long started) {
        return System.nanoTime()-started >= java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(1500);
    }

    public static boolean supportsSharing(PersonalMemoryPrincipal owner) {
        return owner != null && (!PersonalMemoryPrincipal.PLATFORM_DOMAIN.equals(owner.ownerDomain())
                || (owner.platformUserId() != null && owner.platformUserId() > 0));
    }

    public record SharedHit(PersonalMemoryPrincipal owner, Long linkId, QueryHit hit) { }
    public record SharedResult(List<SharedHit> hits, int usedChars, boolean truncated, boolean sharingUnavailable) { }
}
