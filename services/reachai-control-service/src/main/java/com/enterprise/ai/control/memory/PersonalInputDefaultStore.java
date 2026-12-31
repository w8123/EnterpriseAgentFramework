package com.enterprise.ai.control.memory;

import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.List;

/** Private parameter values never enter free-text search, sharing, outbox or a projection. */
@Repository
@RequiredArgsConstructor
public class PersonalInputDefaultStore {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private static final String OWN = " tenant_id=? and owner_domain=? and owner_id=? ";
    private static final String SELECT = "select * from control_personal_input_default where " + OWN;
    private static final String DELETE = "delete from control_personal_input_default where " + OWN;

    public record Item(long id, String projectCode, String environment, String sourceKind, String sourceRef,
                       String fieldKey, String label, Object value, String bindingHash, long revision,
                       boolean enabled, Instant expiresAt) {
        public boolean expired() { return expiresAt != null && !expiresAt.isAfter(Instant.now()); }
    }

    public record Option(String projectCode, String environment, String sourceKind, String sourceRef,
                         String fieldKey, String label, String bindingHash, List<Object> values) {
        String target() {
            return com.enterprise.ai.common.capability.InputDefaultPolicy.fingerprint(
                    projectCode,environment,sourceKind,sourceRef,fieldKey);
        }
    }

    public int countActive(PersonalMemoryPrincipal owner) {
        return db.queryForObject("select count(*) from control_personal_input_default where " + OWN
                        + "and (expires_at is null or expires_at>?)", Integer.class, owner.tenantId(),
                owner.ownerDomain(),owner.runtimeUserId(),utc(Instant.now()));
    }

    public List<Item> list(PersonalMemoryPrincipal owner) {
        return db.query(SELECT + "order by id",this::item,owner.tenantId(),owner.ownerDomain(),owner.runtimeUserId());
    }

    public int deleteAll(PersonalMemoryPrincipal owner) {
        return db.update(DELETE, owner.tenantId(),owner.ownerDomain(),owner.runtimeUserId());
    }

    public boolean hasScopedOwnerData(String tenant, String user) {
        return db.queryForObject("""
                select count(*) from control_personal_input_default
                where tenant_id=? and owner_id=? and owner_domain<>'PLATFORM'
                """,Integer.class,tenant,user) > 0;
    }

    public int expireDue(int limit) {
        LocalDateTime now = utc(Instant.now());
        List<Long> ids = db.queryForList("""
                select id from control_personal_input_default
                where expires_at<=? and (enabled=0 or value_json<>'null') order by expires_at,id limit
                """ + Math.min(Math.max(limit,1),500), Long.class,now);
        int count = 0;
        for (Long id : ids) {
            // Never let the cleanup schedule turn a scope requiring confirmation into an unrestricted read.
            // Discard the private value. The owner can replace or delete the expired field binding.
            count += db.update("""
                    update control_personal_input_default set value_json='null', updated_at=?
                    where id=? and enabled=1 and expires_at<=? and value_json<>'null'
                    """,now,id,now);
            count += db.update("delete from control_personal_input_default where id=? and enabled=0 and expires_at<=?",id,now);
        }
        return count;
    }

    Item get(PersonalMemoryPrincipal owner, Option option) {
        return db.query(SELECT + "and target_key=?",this::item,owner.tenantId(),owner.ownerDomain(),
                owner.runtimeUserId(),option.target()).stream().findFirst().orElse(null);
    }

    void delete(PersonalMemoryPrincipal owner, long id, long revision) {
        if (db.update(DELETE + "and id=? and revision=?",owner.tenantId(),owner.ownerDomain(),owner.runtimeUserId(),
                id,revision) != 1) throw changed();
    }

    Item save(PersonalMemoryPrincipal owner, Option opt, Item current, Object value, boolean enabled, Instant until) {
        String encoded;
        try { encoded = json.writeValueAsString(value); }
        catch (Exception malformed) { throw changed(); }
        var now = utc(Instant.now());
        try {
            if (current == null) {
                db.update("""
                    insert into control_personal_input_default
                    (tenant_id,owner_domain,owner_id,project_code,environment,source_kind,source_ref,
                     target_key,field_key,label,value_json,binding_hash,revision,enabled,expires_at,updated_at)
                    values (?,?,?,?,?,?,?,?,?,?,?,?,1,?,?,?)
                    """,owner.tenantId(),owner.ownerDomain(),owner.runtimeUserId(),opt.projectCode(),opt.environment(),
                        opt.sourceKind(),opt.sourceRef(),opt.target(),opt.fieldKey(),opt.label(),encoded,opt.bindingHash(),
                        enabled ? 1 : 0,utc(until),now);
            } else if (db.update("""
                    update control_personal_input_default set label=?, value_json=?, binding_hash=?, revision=revision+1,
                    enabled=?,expires_at=?,updated_at=? where tenant_id=? and owner_domain=? and owner_id=?
                    and target_key=? and id=? and revision=?
                    """,opt.label(),encoded,opt.bindingHash(),enabled ? 1 : 0,utc(until),now,owner.tenantId(),
                    owner.ownerDomain(),owner.runtimeUserId(),opt.target(),current.id(),current.revision()) != 1)
                throw changed();
        } catch (DuplicateKeyException race) { throw changed(); }
        var saved = get(owner,opt);
        if (saved == null || saved.revision() != (current == null ? 1 : current.revision()+1)
                || !java.util.Objects.equals(saved.value(),value) || !saved.bindingHash().equals(opt.bindingHash())) throw changed();
        return saved;
    }

    private Item item(ResultSet rs, int row) throws SQLException {
        var timestamp = rs.getTimestamp("expires_at");
        Instant until = timestamp == null ? null : timestamp.toLocalDateTime().toInstant(ZoneOffset.UTC);
        Object value;
        try { value = until != null && !until.isAfter(Instant.now())
                ? null : json.readValue(rs.getString("value_json"),Object.class); }
        catch (Exception invalid) { throw new SQLException("无法读取已保存的参数设置"); }
        return new Item(rs.getLong("id"),rs.getString("project_code"),rs.getString("environment"),
                rs.getString("source_kind"),rs.getString("source_ref"),rs.getString("field_key"),
                rs.getString("label"),value,rs.getString("binding_hash"),rs.getLong("revision"),
                rs.getBoolean("enabled"),until);
    }

    private static LocalDateTime utc(Instant value) {
        return value == null ? null : LocalDateTime.ofInstant(value.truncatedTo(ChronoUnit.SECONDS),ZoneOffset.UTC);
    }

    static ResponseStatusException changed() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "设置或使用范围已变化，请刷新后重新核对");
    }
}
