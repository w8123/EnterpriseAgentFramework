package com.enterprise.ai.control.work;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Observations only. Never store prompts, titles, payloads or execution credentials. */
@Repository
public class PersonalWorkJournal {
    private final JdbcTemplate db;
    public PersonalWorkJournal(JdbcTemplate db) { this.db = db; }

    public record Event(String status, long time) {}
    record Version(String key, String revision, String status, long updated) {}

    private static final String INSERT = """
            INSERT INTO control_personal_work_event
              (owner_id, work_key, revision_key, status_label, event_ms)
            VALUES (?, ?, ?, ?, ?)
            """;

    Map<String,Boolean> receipts(long owner, List<Version> versions) {
        var seen = new HashMap<String,Boolean>();
        for (int start = 0; start < versions.size(); start += 300) {
            var batch = versions.subList(start, Math.min(versions.size(), start + 300));
            var args = new ArrayList<Object>();
            args.add(owner);
            for (var v : batch) args.add(v.revision());
            db.query("SELECT revision_key,read_ms FROM control_personal_work_event WHERE owner_id=? AND revision_key IN ("
                            + String.join(",", Collections.nCopies(batch.size(), "?")) + ")",
                    rs -> { seen.put(rs.getString(1), rs.getObject(2) != null); }, args.toArray());
        }
        return seen;
    }

    @org.springframework.transaction.annotation.Transactional
    public void markRead(long owner, List<Version> versions) {
        long now = System.currentTimeMillis();
        for (int start = 0; start < versions.size(); start += 300) {
            var batch = versions.subList(start, Math.min(versions.size(), start + 300));
            var seen = receipts(owner, batch);
            var fresh = batch.stream().filter(v -> !seen.containsKey(v.revision()))
                    .map(v -> new Object[]{owner,v.key(),v.revision(),v.status(),v.updated()}).toList();
            if (!fresh.isEmpty()) {
                try {
                    db.batchUpdate(INSERT, fresh);
                } catch (DuplicateKeyException concurrentRefresh) {
                    for (var row : fresh) {
                        try { db.update(INSERT, row); }
                        catch (DuplicateKeyException alreadyObserved) { /* another tab observed it */ }
                    }
                }
            }
            // Keep the first read timestamp when concurrent tabs acknowledge the same revision.
            markBatch(owner, now, batch.stream().map(Version::revision).toList());
        }
    }

    private void markBatch(long owner, long now, List<String> revisions) {
        var args = new ArrayList<Object>();
        args.add(now);
        args.add(owner);
        args.addAll(revisions);
        db.update("UPDATE control_personal_work_event SET read_ms=? WHERE owner_id=? AND read_ms IS NULL AND revision_key IN ("
                + String.join(",", Collections.nCopies(revisions.size(), "?")) + ")", args.toArray());
    }

    List<Event> history(long owner, Version current) {
        var history = new ArrayList<Event>();
        db.query("""
                SELECT status_label,event_ms,revision_key FROM control_personal_work_event
                 WHERE owner_id=? AND work_key=? ORDER BY event_ms,revision_key
                """, rs -> {
            if (!current.revision().equals(rs.getString(3))) history.add(new Event(rs.getString(1),rs.getLong(2)));
        }, owner, current.key());
        history.add(new Event(current.status(), current.updated()));
        history.sort(java.util.Comparator.comparingLong(Event::time));
        return List.copyOf(history);
    }
}
