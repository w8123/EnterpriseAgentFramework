package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.runtime.eval.RuntimeProjectEvalSettingLookup;
import com.enterprise.ai.runtime.internal.RuntimeLearnedFlowService.AutoDraftCandidate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/** Create review drafts only for opted-in projects and repeated read-only single calls. */
@Slf4j
@Component
public class RuntimeLearnedFlowAutoDrafter {

    static final int MIN_RUNS = 3;
    static final int MAX_PER_AGENT = 3;

    private final RuntimeLearnedFlowService flows;
    private final RuntimeProjectEvalSettingLookup settings;
    private final boolean enabled;
    private final javax.sql.DataSource dataSource;

    public RuntimeLearnedFlowAutoDrafter(RuntimeLearnedFlowService flows, RuntimeProjectEvalSettingLookup settings,
                                        @Value("${reachai.learned-flow.auto-draft:true}") boolean enabled,
                                        javax.sql.DataSource dataSource) {
        this.flows = flows;
        this.settings = settings;
        this.enabled = enabled;
        this.dataSource = dataSource;
    }

    @Scheduled(cron = "${reachai.learned-flow.auto-draft-cron:0 37 * * * *}")
    public void run() {
        if (!enabled) return;
        boolean ran = com.enterprise.ai.common.lock.MySqlAdvisoryLock.runIfAcquired(
                dataSource, "reachai_learned_flow_auto_drafter", () -> {
                    for (String project : settings.autoDraftProjects()) {
                        try {
                            draftFor(project);
                        } catch (RuntimeException failure) {
                            log.warn("learned flow draft scan failed for {} ({})", project, failure.getClass().getSimpleName());
                        }
                    }
                });
        if (!ran) {
            log.debug("learned flow auto-draft skipped: another replica holds the lock");
        }
    }

    int draftFor(String projectCode) {
        Map<String, Integer> perAgent = new HashMap<>();
        int created = 0;
        for (AutoDraftCandidate pending : flows.automaticCandidates(projectCode)) {
            if (!projectCode.equals(pending.projectCode()) || pending.runCount() < MIN_RUNS) continue;
            if (perAgent.getOrDefault(pending.agentId(), 0) >= MAX_PER_AGENT) continue;
            try {
                if (!flows.draftAutomatically(pending)) continue;
                created++;
                perAgent.merge(pending.agentId(), 1, Integer::sum);
                log.info("created read-only review draft for agent {} ({})", pending.agentId(), projectCode);
            } catch (RuntimeException failure) {
                log.warn("review draft creation failed for agent {} ({})", pending.agentId(), failure.getClass().getSimpleName());
            }
        }
        return created;
    }
}
