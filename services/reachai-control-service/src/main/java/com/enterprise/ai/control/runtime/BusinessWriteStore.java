package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.PlatformAiApprovalCipher;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.WritePolicy;
import com.enterprise.ai.control.runtime.BusinessWriteService.Entry;
import com.enterprise.ai.control.runtime.BusinessWriteExecutor.Receipt;
import com.enterprise.ai.control.runtime.BusinessWriteExecutor.Step;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;

@Repository
@RequiredArgsConstructor
public class BusinessWriteStore {
    private final JdbcTemplate db;
    private final PlatformAiApprovalCipher cipher;
    private final ObjectMapper json;

    enum State { DRAFT, REVIEW, READY, SENDING, UNKNOWN, BLOCKED, EXPIRED, COMPLETED, CANCELLED, DENIED }
    enum Status { PENDING, AUTHORIZED, APPROVED, SENDING, SUCCEEDED, UNKNOWN, FAILED, DENIED }
    record Item(Step step, String label, String proof, Status status, Long reviewer, String executionId, Receipt receipt,
                WritePolicy policy,
                @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                String condition) {
        Item { Objects.requireNonNull(policy, "write policy"); }
        Item with(Status next, Long approver, String attempt, Receipt result) {
            return new Item(step, label, proof, next, approver, attempt, result, policy, condition);
        }
    }
    record Event(long time, long actor, String action, Integer index, String attempt,
                 String evidence, Receipt receipt) {}
    record Data(String agent, String version, long expiresAt, List<Item> steps, List<Event> events, Entry entry) {}
    record Plan(String id, long owner, String requestId, String digest, State state, long revision,
                long updated, Data data) {
        boolean terminal() {
            return state == State.COMPLETED || state == State.DENIED || state == State.CANCELLED;
        }
    }

    private static String context(String id, long user, String request, String digest, State state,
                                  long revision, long updated) {
        return "business-write/" + id + "/" + user + "/" + request + "/" + digest + "/" + state + "/" + revision + "/" + updated;
    }

    private byte[] encode(Object object) {
        try {
            return json.writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).writeValueAsBytes(object);
        } catch (java.io.IOException error) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "无法编码操作参数");
        }
    }

    String digest(long user, Object command) {
        byte[] raw = encode(command);
        if (raw.length > 65536) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "操作参数超过限制");
        return cipher.fingerprint("business-write/request/" + user, raw);
    }

    private PlatformAiApprovalCipher.Encrypted seal(Plan p) {
        return cipher.encrypt(encode(p.data()), context(p.id(), p.owner(), p.requestId(), p.digest(), p.state(), p.revision(), p.updated()));
    }

    private Plan read(ResultSet row, int ignored) throws SQLException {
        String id = row.getString("id");
        long user = row.getLong("user_id");
        String request = row.getString("request_id");
        String digest = row.getString("request_digest");
        State state = State.valueOf(row.getString("state"));
        long revision = row.getLong("revision");
        long updated = row.getLong("updated_ms");
        var raw = cipher.decrypt(new PlatformAiApprovalCipher.Encrypted(row.getString("key_id"), row.getString("nonce"),
                row.getString("ciphertext")), context(id, user, request, digest, state, revision, updated));
        try {
            return new Plan(id, user, request, digest, state, revision, updated, json.readValue(raw, Data.class));
        } catch (java.io.IOException error) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "无法核验写入记录");
        }
    }

    Optional<Plan> request(long user, String key) {
        return db.query("select * from control_business_write_plan where user_id=? and request_id=?",
                this::read, user, key).stream().findFirst();
    }

    Plan get(String id) {
        return db.query("select * from control_business_write_plan where id=?", this::read, id)
                .stream().findFirst().orElseThrow(BusinessWriteStore::denied);
    }

    List<Plan> list(long user, String project, int offset) {
        String filter = project == null ? "p.user_id=?" : """
                p.user_id<>? and p.state in ('REVIEW','UNKNOWN','SENDING') and exists
                (select 1 from control_business_write_target t where t.plan_id=p.id and t.project_code=?)
                """;
        Object[] args = project == null ? new Object[]{user, offset} : new Object[]{user, project, offset};
        return db.query("select p.* from control_business_write_plan p where " + filter
                + " order by p.updated_ms desc,p.id desc limit 20 offset ?", this::read, args);
    }

    List<Plan> ownerQueue(long user) {
        return db.query("select * from control_business_write_plan where user_id=?", this::read, user);
    }

    List<Plan> reviewQueue(long user, List<String> projects) {
        if (projects != null && projects.isEmpty()) return List.of();
        var args = new ArrayList<Object>();
        args.add(user);
        String predicate = "";
        if (projects != null) {
            predicate = " and exists (select 1 from control_business_write_target t where t.plan_id=p.id"
                    + " and t.project_code in (" + String.join(",", Collections.nCopies(projects.size(), "?")) + "))";
            args.addAll(projects);
        }
        return db.query("select p.* from control_business_write_plan p where p.user_id<>?"
                + " and p.state in ('REVIEW','UNKNOWN','SENDING')" + predicate, this::read, args.toArray());
    }

    // Scan IDs only. The actual deadline and receipts must be checked in the authenticated payload.
    List<String> expiryBatch(String after, int size) {
        return db.queryForList("""
                select id from control_business_write_plan
                where id > ? and state in ('DRAFT','REVIEW','READY','BLOCKED')
                order by id limit ?
                """, String.class, after, size);
    }

    private String pendingKey(long owner, Step step) {
        return cipher.fingerprint("business-write/pending/" + owner,
                encode(List.of(step.projectId(), step.projectCode(), step.sourceKind(), step.sourceRef(), step.arguments())));
    }

    List<String> conflicts(Plan plan) {
        var keys = plan.data().steps().stream().map(item -> pendingKey(plan.owner(), item.step())).distinct().toList();
        return db.queryForList("select distinct plan_id from control_business_write_target where pending_key in ("
                + String.join(",", Collections.nCopies(keys.size(), "?")) + ")", String.class, keys.toArray());
    }

    // Commit each intent before calling an external target. Never hold database locks over the network.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void insert(Plan p) {
        var sealed = seal(p);
        db.update("""
                insert into control_business_write_plan
                    (id,user_id,request_id,request_digest,state,revision,updated_ms,key_id,nonce,ciphertext)
                values (?,?,?,?,?,?,?,?,?,?)
                """, p.id(), p.owner(), p.requestId(), p.digest(), p.state().name(), p.revision(), p.updated(),
                sealed.keyId(), sealed.nonce(), sealed.ciphertext());
        int i = 0;
        for (Item item : p.data().steps()) {
            Step s = item.step();
            // A different request key or a second Agent must not duplicate an unresolved operation.
            String key = pendingKey(p.owner(), s);
            db.update("insert into control_business_write_target(plan_id,step_no,project_code,pending_key) values(?,?,?,?)",
                    p.id(), i++, s.projectCode(), key);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Plan update(Plan p) {
        return persist(p);
    }

    private Plan persist(Plan p) {
        var sealed = seal(p);
        int changed = db.update("""
                update control_business_write_plan set state=?,revision=?,updated_ms=?,key_id=?,nonce=?,ciphertext=?
                where id=? and revision=?
                """, p.state().name(), p.revision(), p.updated(), sealed.keyId(), sealed.nonce(), sealed.ciphertext(),
                p.id(), p.revision()-1);
        if (changed != 1) throw changed();
        if (p.terminal() || p.state() == State.EXPIRED) {
            db.update("update control_business_write_target set pending_key=null where plan_id=?", p.id());
        }
        return p;
    }

    /** Re-acquire deduplication keys and the revision together, or leave the plan expired. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Plan reopen(Plan draft) {
        if (draft.state() != State.DRAFT) throw changed();
        persist(draft);
        int index = 0;
        for (var item : draft.data().steps()) {
            if (item.status() != Status.SUCCEEDED && db.update("""
                    update control_business_write_target set pending_key=?
                    where plan_id=? and step_no=? and project_code=? and pending_key is null
                    """, pendingKey(draft.owner(), item.step()), draft.id(), index, item.step().projectCode()) != 1) {
                throw changed();
            }
            index++;
        }
        return draft;
    }

    static ResponseStatusException changed() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "操作已有变化，请刷新后核对状态和回执");
    }

    static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "当前不可查看或处理这笔操作");
    }
}
