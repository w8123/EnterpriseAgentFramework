package com.enterprise.ai.runtime.supervisor;

import java.util.List;

/** Supervisor can read approved advice and count its use, but cannot propose or approve it. */
public interface SopExperienceStore {
    record Hint(String id, String nodeId, String action, String advice, int count, int days) {}

    List<Hint> active(String project, String agent, String workflow, long version, String tool);

    void count(Hint hint, boolean matched);
}
