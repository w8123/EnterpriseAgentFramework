package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.runtime.eval.RuntimeProjectEvalSettingLookup;
import com.enterprise.ai.runtime.internal.RuntimeLearnedFlowService.AutoDraftCandidate;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeLearnedFlowAutoDrafterTest {

    private final RuntimeLearnedFlowService flows = mock(RuntimeLearnedFlowService.class);
    private final RuntimeLearnedFlowAutoDrafter drafter =
            new RuntimeLearnedFlowAutoDrafter(flows, mock(RuntimeProjectEvalSettingLookup.class), true, mock(javax.sql.DataSource.class));

    @Test
    void draftsOnlyRepeatedUnboundCandidatesAndLimitsCreationsPerAgent() {
        List<AutoDraftCandidate> pending = new ArrayList<>();
        for (int index = 0; index < 5; index++) {
            pending.add(pendingView("agent-1", "cap-" + index, 5));
        }
        pending.add(pendingView("agent-2", "rare", 2));
        pending.add(new AutoDraftCandidate("other", "agent-2", 4L, "other", "v1", 50));
        when(flows.draftAutomatically(any())).thenReturn(true);
        when(flows.automaticCandidates("erp")).thenReturn(pending);

        assertEquals(RuntimeLearnedFlowAutoDrafter.MAX_PER_AGENT, drafter.draftFor("erp"));

        verify(flows, times(RuntimeLearnedFlowAutoDrafter.MAX_PER_AGENT)).draftAutomatically(any());
        verify(flows, never()).draftAutomatically(pending.get(5));
        verify(flows, never()).draftAutomatically(pending.get(6));
    }

    private static AutoDraftCandidate pendingView(String agentId, String sourceRef, int runs) {
        return new AutoDraftCandidate("erp", agentId, 4L, sourceRef, "v1", runs);
    }
}
