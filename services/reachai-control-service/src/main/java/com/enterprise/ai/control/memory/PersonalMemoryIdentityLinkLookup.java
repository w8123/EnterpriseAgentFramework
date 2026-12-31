package com.enterprise.ai.control.memory;

import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Resolves cross-system personal-memory peers from two verified sources:
 * 1. Explicit self-service or administrator-attested links ({@code control_personal_memory_identity_link});
 * 2. Enterprise personnel directory bindings ({@code control_personnel_identity}), uniting an active
 *    employee's platform personal space and active business-system accounts without copying rows.
 */
@Service
public class PersonalMemoryIdentityLinkLookup {
    public static final long PERSONNEL_BINDING_LINK_BASE = 1_000_000_000_000L;
    public static final long PERSONNEL_PLATFORM_LINK_BASE = 2_000_000_000_000L;

    private final JdbcTemplate jdbc;
    private final PersonalMemorySettingsService settings;
    private final String defaultTenant;

    public PersonalMemoryIdentityLinkLookup(JdbcTemplate jdbc, PersonalMemorySettingsService settings,
            @Value("${reachai.context.personal-memory.default-tenant:default}") String defaultTenant) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.defaultTenant = PersonalMemoryIdentityResolver.normalizeTenant(defaultTenant, "default");
    }

    private boolean sharing(PersonalMemoryPrincipal owner) {
        return settings.get(owner).sharingEnabled();
    }

    public static boolean isPersonnelLink(long linkId) {
        return linkId >= PERSONNEL_BINDING_LINK_BASE;
    }

    public static boolean isPersonnelPlatformLink(long linkId) {
        return linkId >= PERSONNEL_PLATFORM_LINK_BASE;
    }

    public List<LinkedOwner> linkedOwners(PersonalMemoryPrincipal owner) {
        return linkedOwners(owner, null);
    }

    /** Use within a transaction after locking the target link; obtains a current, locked read. */
    public List<LinkedOwner> linkedOwnerForUpdate(PersonalMemoryPrincipal owner, long linkId) {
        return linkedOwners(owner, linkId);
    }

    private List<LinkedOwner> linkedOwners(PersonalMemoryPrincipal owner, Long lockedLinkId) {
        return linkedOwners(owner,lockedLinkId,null);
    }

    /** Preserve both authorization paths in the owner UI without returning a duplicate peer to retrieval. */
    record SharingPath(LinkedOwner peer, boolean alsoInDirectory) {}
    List<SharingPath> sharingPaths(PersonalMemoryPrincipal owner) {
        var additional = new java.util.HashSet<Long>();
        return linkedOwners(owner,null,additional).stream()
                .map(peer -> new SharingPath(peer,additional.contains(peer.linkId()))).toList();
    }

    private List<LinkedOwner> linkedOwners(PersonalMemoryPrincipal owner, Long lockedLinkId,
                                           java.util.Set<Long> additional) {
        if (owner == null || owner.ownerDomain() == null || !sharing(owner)) {
            return List.of();
        }
        Map<String, LinkedOwner> peers = new LinkedHashMap<>();
        if (owner.ownerDomain().startsWith("BUSINESS:")) {
            if (lockedLinkId == null || !isPersonnelLink(lockedLinkId)) {
                explicitBusinessLinks(owner, lockedLinkId)
                        .forEach(peer -> peers.putIfAbsent(peerKey(peer.owner()), peer));
            }
            if (lockedLinkId == null || isPersonnelLink(lockedLinkId)) {
                for (var peer : personnelLinksForBusinessOwner(owner, lockedLinkId)) {
                    var existing = peers.putIfAbsent(peerKey(peer.owner()), peer);
                    if (additional != null && existing != null && !isPersonnelLink(existing.linkId()))
                        additional.add(existing.linkId());
                }
            }
            return sharedPeers(peers);
        }
        if (PersonalMemoryPrincipal.PLATFORM_DOMAIN.equals(owner.ownerDomain())
                && owner.platformUserId() != null && owner.platformUserId() > 0
                && (lockedLinkId == null || isPersonnelLink(lockedLinkId))) {
            personnelLinksForPlatformOwner(owner, lockedLinkId)
                    .forEach(peer -> peers.putIfAbsent(peerKey(peer.owner()), peer));
            return sharedPeers(peers);
        }
        return List.of();
    }

    private List<LinkedOwner> sharedPeers(Map<String, LinkedOwner> peers) {
        if (peers.size() < 2)
            return peers.values().stream().filter(peer -> sharing(peer.owner())).toList();
        var allowed = settings.sharingOwners(peers.values().stream().map(LinkedOwner::owner).toList());
        return peers.values().stream().filter(peer -> allowed.contains(peer.owner())).toList();
    }

    private List<LinkedOwner> explicitBusinessLinks(PersonalMemoryPrincipal owner, Long lockedLinkId) {
        String app = owner.ownerDomain().substring("BUSINESS:".length());
        List<LinkedOwner> peers = new ArrayList<>();
        String query = """
                SELECT l.id, l.tenant_id AS link_tenant, l.state AS link_state,
                       l.left_business_user_id AS l_owner_snapshot, l.left_app_id AS l_app_snapshot,
                       l.left_external_user_id AS l_user_snapshot,
                       l.right_business_user_id AS r_owner_snapshot, l.right_app_id AS r_app_snapshot,
                       l.right_external_user_id AS r_user_snapshot,
                       a.id AS l_id, a.tenant_id AS l_tenant, a.business_user_id AS l_owner,
                       a.app_id AS l_app, a.external_user_id AS l_user, a.status AS l_status,
                       b.id AS r_id, b.tenant_id AS r_tenant, b.business_user_id AS r_owner,
                       b.app_id AS r_app, b.external_user_id AS r_user, b.status AS r_status,
                       ua.tenant_id AS l_owner_tenant, ua.status AS l_owner_status,
                       ub.tenant_id AS r_owner_tenant, ub.status AS r_owner_status
                FROM control_personal_memory_identity_link l
                JOIN control_external_user_binding a ON a.id = l.left_binding_id
                JOIN control_external_user_binding b ON b.id = l.right_binding_id
                JOIN control_business_user ua ON ua.id = a.business_user_id
                JOIN control_business_user ub ON ub.id = b.business_user_id
                WHERE l.tenant_id = ? AND l.state = 'ACTIVE' AND l.active_marker = 1
                  AND ((a.app_id = ? AND a.external_user_id = ?) OR (b.app_id = ? AND b.external_user_id = ?))
                """ + (lockedLinkId == null ? " ORDER BY l.id" : " AND l.id = ? FOR UPDATE");
        Object[] parameters = lockedLinkId == null
                ? new Object[]{owner.tenantId(), app, owner.runtimeUserId(), app, owner.runtimeUserId()}
                : new Object[]{owner.tenantId(), app, owner.runtimeUserId(), app, owner.runtimeUserId(), lockedLinkId};
        jdbc.query(query, rs -> {
            Account left = account(rs, "l");
            Account right = account(rs, "r");
            if (!"ACTIVE".equals(rs.getString("link_state")) || !owner.tenantId().equals(rs.getString("link_tenant"))
                    || !left.validFor(owner.tenantId()) || !right.validFor(owner.tenantId())
                    || left.app().equalsIgnoreCase(right.app())) return;
            Account peer = left.matches(owner) ? right : right.matches(owner) ? left : null;
            if (peer != null) {
                peers.add(new LinkedOwner(rs.getLong("id"), peer.id(),
                        PersonalMemoryPrincipal.business(owner.tenantId(), peer.user(), peer.app())));
            }
        }, parameters);
        return peers;
    }

    private List<LinkedOwner> personnelLinksForBusinessOwner(PersonalMemoryPrincipal owner, Long lockedLinkId) {
        String app = owner.ownerDomain().substring("BUSINESS:".length());
        List<PlatformPersonRow> people = jdbc.query("""
                SELECT u.id, u.username, u.status, u.source_provider,
                       e.tenant_id AS binding_tenant, e.app_id AS binding_app,
                       e.external_user_id AS binding_user, e.status AS binding_status,
                       b.tenant_id AS biz_tenant, b.status AS biz_status
                FROM control_external_user_binding e
                JOIN control_business_user b ON b.id = e.business_user_id
                JOIN control_personnel_identity i ON i.business_user_id = b.id
                JOIN control_platform_user u ON u.id = i.user_id
                WHERE e.tenant_id = ? AND e.app_id = ? AND e.external_user_id = ?
                """ + (lockedLinkId == null ? "" : " FOR UPDATE"), (rs, row) -> new PlatformPersonRow(
                rs.getLong("id"), rs.getString("username"), rs.getString("status"),
                rs.getString("source_provider"), rs.getString("binding_tenant"),
                rs.getString("binding_app"), rs.getString("binding_user"),
                rs.getString("binding_status"), rs.getString("biz_tenant"), rs.getString("biz_status")),
                owner.tenantId(), app, owner.runtimeUserId());
        List<PlatformPersonRow> matched = people.stream()
                .filter(p -> p.validSourceFor(owner, app))
                .toList();
        if (matched.size() != 1) {
            return List.of();
        }
        PlatformPersonRow person = matched.get(0);
        List<LinkedOwner> peers = new ArrayList<>(personnelBusinessBindings(owner.tenantId(), person.userId(), app, lockedLinkId));
        long platformLinkId = PERSONNEL_PLATFORM_LINK_BASE + person.userId();
        if (lockedLinkId == null || lockedLinkId == platformLinkId) {
            String platformRuntimeUserId = resolvePlatformRuntimeUser(owner.tenantId(), person.userId(), lockedLinkId != null);
            if (StringUtils.hasText(platformRuntimeUserId)) {
                peers.add(new LinkedOwner(platformLinkId, 0L,
                        new PersonalMemoryPrincipal(owner.tenantId(), platformRuntimeUserId,
                                person.userId(), person.username(), null)));
            }
        }
        return peers;
    }

    private List<LinkedOwner> personnelLinksForPlatformOwner(PersonalMemoryPrincipal owner, Long lockedLinkId) {
        List<Boolean> activePlatform = jdbc.query("""
                SELECT status, source_provider FROM control_platform_user WHERE id = ?
                """, (rs, row) -> "ACTIVE".equals(rs.getString("status"))
                && !"ARCHIVED_SDK".equalsIgnoreCase(String.valueOf(rs.getString("source_provider"))),
                owner.platformUserId());
        if (activePlatform.size() != 1 || !Boolean.TRUE.equals(activePlatform.get(0))) {
            return List.of();
        }
        return personnelBusinessBindings(owner.tenantId(), owner.platformUserId(), null, lockedLinkId);
    }

    private List<LinkedOwner> personnelBusinessBindings(String tenantId, long platformUserId,
                                                        String excludedApp, Long lockedLinkId) {
        List<LinkedOwner> result = new ArrayList<>();
        jdbc.query("""
                SELECT e.id, e.tenant_id, e.app_id, e.external_user_id, e.status,
                       b.tenant_id AS biz_tenant, b.status AS biz_status
                FROM control_personnel_identity i
                JOIN control_business_user b ON b.id = i.business_user_id
                JOIN control_external_user_binding e ON e.business_user_id = b.id
                WHERE i.user_id = ? AND e.tenant_id = ?
                ORDER BY e.id
                """ + (lockedLinkId == null ? "" : " FOR UPDATE"), rs -> {
            long bindingId = rs.getLong("id");
            long syntheticLinkId = PERSONNEL_BINDING_LINK_BASE + bindingId;
            if (lockedLinkId != null && lockedLinkId != syntheticLinkId) {
                return;
            }
            String bindingTenant = rs.getString("tenant_id");
            String bizTenant = rs.getString("biz_tenant");
            String appId = rs.getString("app_id");
            String externalUser = rs.getString("external_user_id");
            if (!tenantId.equals(bindingTenant) || !tenantId.equals(bizTenant)
                    || !"ACTIVE".equals(rs.getString("status"))
                    || !"ACTIVE".equals(rs.getString("biz_status"))
                    || !StringUtils.hasText(appId) || !StringUtils.hasText(externalUser)) {
                return;
            }
            if (excludedApp != null && excludedApp.equalsIgnoreCase(appId.trim())) {
                return;
            }
            result.add(new LinkedOwner(syntheticLinkId, bindingId,
                    PersonalMemoryPrincipal.business(tenantId, externalUser, appId)));
        }, platformUserId, tenantId);
        return result;
    }

    private String resolvePlatformRuntimeUser(String tenantId, long platformUserId, boolean locked) {
        List<String> mapped = jdbc.query("""
                SELECT runtime_user_id FROM control_runtime_user_mapping
                WHERE tenant_id = ? AND platform_user_id = ? AND status = 'ACTIVE' AND active_marker = 1
                """ + (locked ? " FOR UPDATE" : ""), (rs, row) -> rs.getString(1), tenantId, platformUserId);
        if (mapped.size() == 1 && StringUtils.hasText(mapped.get(0))) {
            return mapped.get(0).trim();
        }
        if (!mapped.isEmpty()) {
            return null;
        }
        return defaultTenant.equals(tenantId) ? String.valueOf(platformUserId) : null;
    }

    private static String peerKey(PersonalMemoryPrincipal principal) {
        return principal.tenantId() + "\n" + principal.ownerDomain() + "\n" + principal.runtimeUserId();
    }

    private static Account account(ResultSet rs, String side) throws SQLException {
        return new Account(rs.getLong(side + "_id"), rs.getString(side + "_tenant"),
                rs.getLong(side + "_owner"), rs.getString(side + "_app"), rs.getString(side + "_user"),
                rs.getString(side + "_status"), rs.getString(side + "_owner_tenant"),
                rs.getString(side + "_owner_status"), rs.getLong(side + "_owner_snapshot"),
                rs.getString(side + "_app_snapshot"), rs.getString(side + "_user_snapshot"));
    }

    private record Account(long id, String tenant, long ownerId, String app, String user, String status,
                           String ownerTenant, String ownerStatus, long ownerSnapshot,
                           String appSnapshot, String userSnapshot) {
        boolean validFor(String expectedTenant) {
            return expectedTenant.equals(tenant) && expectedTenant.equals(ownerTenant)
                    && "ACTIVE".equalsIgnoreCase(status) && "ACTIVE".equalsIgnoreCase(ownerStatus)
                    && ownerId == ownerSnapshot && app != null && app.equals(appSnapshot)
                    && user != null && user.equals(userSnapshot);
        }

        boolean matches(PersonalMemoryPrincipal principal) {
            return principal.ownerDomain().equals("BUSINESS:" + app.toLowerCase(Locale.ROOT))
                    && principal.runtimeUserId().equals(user);
        }
    }

    private record PlatformPersonRow(long userId, String username, String userStatus, String sourceProvider,
                                     String bindingTenant, String bindingApp, String bindingUser,
                                     String bindingStatus, String bizTenant, String bizStatus) {
        boolean validSourceFor(PersonalMemoryPrincipal owner, String expectedApp) {
            return userId > 0
                    && "ACTIVE".equals(userStatus)
                    && !"ARCHIVED_SDK".equalsIgnoreCase(String.valueOf(sourceProvider))
                    && owner.tenantId().equals(bindingTenant)
                    && owner.tenantId().equals(bizTenant)
                    && "ACTIVE".equals(bindingStatus)
                    && "ACTIVE".equals(bizStatus)
                    && bindingApp != null && expectedApp.equalsIgnoreCase(bindingApp)
                    && owner.runtimeUserId().equals(bindingUser);
        }
    }

    public record LinkedOwner(long linkId, long bindingId, PersonalMemoryPrincipal owner) { }
}
