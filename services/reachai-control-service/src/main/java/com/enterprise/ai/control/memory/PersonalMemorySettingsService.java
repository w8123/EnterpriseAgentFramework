package com.enterprise.ai.control.memory;

import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Owner-local restrictions. They may narrow, but never grant, access to a caller. */
@Service
@RequiredArgsConstructor
public class PersonalMemorySettingsService {
    private final JdbcTemplate jdbc;
    private final PersonalMemoryWriteGuard guard;

    public record Settings(boolean readEnabled, boolean writeEnabled, boolean sharingEnabled) {
        public static final Settings INHERIT = new Settings(true, true, true);
    }

    public Settings get(PersonalMemoryPrincipal owner) {
        return jdbc.query("SELECT read_enabled,write_enabled,sharing_enabled FROM control_memory_settings "
                        + "WHERE tenant_id=? AND owner_domain=? AND owner_id=?",
                (rs, row) -> new Settings(rs.getBoolean(1), rs.getBoolean(2), rs.getBoolean(3)),
                owner.tenantId(), owner.ownerDomain(), owner.runtimeUserId())
                .stream().findFirst().orElse(Settings.INHERIT);
    }

    /** Re-read all peer opt-outs together on each authorization pass. No cross-request cache. */
    Set<PersonalMemoryPrincipal> sharingOwners(List<PersonalMemoryPrincipal> peers) {
        record Owner(String tenant, String domain, String user) {
            Owner(PersonalMemoryPrincipal p) { this(p.tenantId(), p.ownerDomain(), p.runtimeUserId()); }
        }
        var enabled = new HashSet<PersonalMemoryPrincipal>();
        for (int start = 0; start < peers.size(); start += 32) {
            var batch = peers.subList(start, Math.min(peers.size(), start + 32));
            var args = new ArrayList<String>(batch.size() * 3);
            for (var peer : batch) {
                args.add(peer.tenantId());
                args.add(peer.ownerDomain());
                args.add(peer.runtimeUserId());
            }
            String match = "(tenant_id=? AND owner_domain=? AND owner_id=?)";
            var disabled = Set.copyOf(jdbc.query("SELECT tenant_id,owner_domain,owner_id FROM control_memory_settings "
                            + "WHERE sharing_enabled=0 AND (" + String.join(" OR ", Collections.nCopies(batch.size(), match)) + ")",
                    (rs, n) -> new Owner(rs.getString(1), rs.getString(2), rs.getString(3)), args.toArray()));
            var requested = batch.stream().map(Owner::new).collect(java.util.stream.Collectors.toSet());
            // An unexpected collation match is ambiguous. Never interpret it as an absent restriction.
            if (!requested.containsAll(disabled)) throw new IllegalStateException("ambiguous memory sharing owner");
            for (var peer : batch) if (!disabled.contains(new Owner(peer))) enabled.add(peer);
        }
        return enabled;
    }

    @Transactional
    public Settings disableWriting(PersonalMemoryPrincipal owner) {
        guard.lock(owner);
        Settings previous = get(owner);
        return save(owner, new Settings(previous.readEnabled(), false, previous.sharingEnabled()));
    }

    @Transactional
    public Settings save(PersonalMemoryPrincipal owner, Settings settings) {
        Objects.requireNonNull(settings);
        guard.lock(owner);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        int updated = jdbc.update("UPDATE control_memory_settings SET read_enabled=?,write_enabled=?,sharing_enabled=?,updated_at=? "
                        + "WHERE tenant_id=? AND owner_domain=? AND owner_id=?",
                settings.readEnabled(), settings.writeEnabled(), settings.sharingEnabled(), now,
                owner.tenantId(), owner.ownerDomain(), owner.runtimeUserId());
        if (updated == 0 && jdbc.queryForObject("SELECT COUNT(*) FROM control_memory_settings "
                        + "WHERE tenant_id=? AND owner_domain=? AND owner_id=?", Integer.class,
                owner.tenantId(), owner.ownerDomain(), owner.runtimeUserId()) == 0) {
            jdbc.update("INSERT INTO control_memory_settings (tenant_id,owner_domain,owner_id,read_enabled,"
                            + "write_enabled,sharing_enabled,updated_at) VALUES (?,?,?,?,?,?,?)",
                    owner.tenantId(), owner.ownerDomain(), owner.runtimeUserId(), settings.readEnabled(),
                    settings.writeEnabled(), settings.sharingEnabled(), now);
        }
        if (!settings.writeEnabled() || !settings.readEnabled() || !settings.sharingEnabled()) {
            jdbc.update("DELETE FROM control_memory_proposal WHERE tenant_id=? AND owner_domain=? AND owner_id=? AND state='PENDING'",
                    owner.tenantId(), owner.ownerDomain(), owner.runtimeUserId());
        }
        return get(owner);
    }
}
