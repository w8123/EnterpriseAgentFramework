package com.enterprise.ai.control.memory;

import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.memory.PersonalMemoryService.ForgetView;
import com.enterprise.ai.control.memory.PersonalMemoryService.MemoryView;
import com.enterprise.ai.control.memory.PersonalMemoryService.UpdateCommand;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Set;

/** Edit only a verified linked personal layer, rechecking both owners and the link in the write transaction. */
@Service
public class PersonalMemorySharedMutationService {
    private final PersonalMemoryService memories;
    private final PersonalMemoryIdentityLinkLookup links;
    private final JdbcTemplate jdbc;
    private PersonalMemoryWriteGuard guard;

    @Autowired
    void useGuard(PersonalMemoryWriteGuard guard) {
        this.guard = guard;
    }

    public PersonalMemorySharedMutationService(PersonalMemoryService memories,
            PersonalMemoryIdentityLinkLookup links, JdbcTemplate jdbc) {
        this.memories = memories;
        this.links = links;
        this.jdbc = jdbc;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public MemoryView updateLinked(PersonalMemoryPrincipal owner, long linkId, long memoryId, UpdateCommand command) {
        var peer = requirePeer(owner, linkId);
        lockAndValidate(owner, peer);
        return memories.updatePersonalOnly(peer.owner(), memoryId, command);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ForgetView forgetLinked(PersonalMemoryPrincipal owner, long linkId, long memoryId, String expectedRevision) {
        var peer = requirePeer(owner, linkId);
        lockAndValidate(owner, peer);
        return memories.forgetInProjects(peer.owner(), memoryId, Set.of(), expectedRevision);
    }

    private PersonalMemoryIdentityLinkLookup.LinkedOwner requirePeer(PersonalMemoryPrincipal owner, long linkId) {
        if (owner == null || linkId <= 0 || !PersonalMemorySharedQueryService.supportsSharing(owner)) throw notFound();
        return links.linkedOwners(owner).stream().filter(link -> link.linkId() == linkId).findFirst().orElseThrow(
                PersonalMemorySharedMutationService::notFound);
    }

    private void lockAndValidate(PersonalMemoryPrincipal owner, PersonalMemoryIdentityLinkLookup.LinkedOwner peer) {
        // Lock both sharing settings in the same order in either direction.
        List.of(owner, peer.owner()).stream()
                .sorted(java.util.Comparator.comparing(PersonalMemoryWriteGuard::ownerKey))
                .forEach(guard::lock);
        if (PersonalMemoryIdentityLinkLookup.isPersonnelLink(peer.linkId())) {
            lockAndValidatePersonnelLink(owner, peer);
            return;
        }
        List<Pair> rows = jdbc.query("""
                SELECT left_binding_id, right_binding_id, state, active_marker
                FROM control_personal_memory_identity_link WHERE id=? FOR UPDATE
                """, (rs, row) -> new Pair(rs.getLong(1), rs.getLong(2), rs.getString(3),
                rs.getObject(4) == null ? null : rs.getInt(4)), peer.linkId());
        if (rows.size() != 1 || !"ACTIVE".equals(rows.get(0).state()) || !Integer.valueOf(1).equals(rows.get(0).active())) throw notFound();
        Pair pair = rows.get(0);
        lockAccount(Math.min(pair.left(), pair.right()));
        lockAccount(Math.max(pair.left(), pair.right()));
        if (!links.linkedOwnerForUpdate(owner, peer.linkId()).contains(peer)) throw notFound();
    }

    private void lockAndValidatePersonnelLink(PersonalMemoryPrincipal owner, PersonalMemoryIdentityLinkLookup.LinkedOwner peer) {
        Long platformUserId = owner.platformUserId();
        if (PersonalMemoryIdentityLinkLookup.isPersonnelPlatformLink(peer.linkId())) {
            platformUserId = peer.linkId() - PersonalMemoryIdentityLinkLookup.PERSONNEL_PLATFORM_LINK_BASE;
        }
        if (platformUserId != null && platformUserId > 0) {
            List<Long> lockedUsers = jdbc.query(
                    "SELECT id FROM control_platform_user WHERE id = ? AND status = 'ACTIVE' FOR UPDATE",
                    (rs, row) -> rs.getLong(1), platformUserId);
            if (lockedUsers.size() != 1) throw notFound();
        }
        if (peer.bindingId() > 0) {
            lockAccount(peer.bindingId());
        }
        if (!links.linkedOwnerForUpdate(owner, peer.linkId()).contains(peer)) throw notFound();
    }

    private void lockAccount(long bindingId) {
        List<Long> locked = jdbc.query("""
                SELECT a.id FROM control_external_user_binding a
                JOIN control_business_user u ON u.id=a.business_user_id
                WHERE a.id=? FOR UPDATE
                """, (rs, row) -> rs.getLong(1), bindingId);
        if (locked.size() != 1) throw notFound();
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "personal memory not found");
    }

    private record Pair(long left, long right, String state, Integer active) { }
}
