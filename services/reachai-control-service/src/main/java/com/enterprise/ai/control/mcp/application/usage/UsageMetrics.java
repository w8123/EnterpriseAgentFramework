package com.enterprise.ai.control.mcp.application.usage;

import com.enterprise.ai.control.mcp.application.usage.AiUsageReader.CallRow;
import com.enterprise.ai.control.mcp.application.usage.AiUsageReader.ApprovalRow;
import com.enterprise.ai.control.mcp.application.usage.AiUsageService.ApprovalCounts;
import com.enterprise.ai.control.mcp.application.usage.AiUsageService.Outcomes;
import com.enterprise.ai.control.mcp.application.usage.EmbedUsageSource.EmbedUserRow;

/** Counts distinct kinds of events. An approval and its initiating call are never added as business volume. */
class UsageMetrics {
    long runs, sessions, chatFailures, completed, timedOut, cancelled, suspended;
    long calls, callFailures, assistantCalls, assistantFailures;
    private long succeeded, failed, rejected, pending, expired;

    void add(CallRow row) {
        if (row.assistant()) {
            assistantCalls += row.calls();
            assistantFailures += row.failed();
        } else {
            calls += row.calls();
            callFailures += row.failed();
        }
    }

    void add(EmbedUserRow row) {
        runs += row.runs();
        sessions += row.sessions();
        chatFailures += row.failed();
        completed += row.completed();
        timedOut += row.timedOut();
        cancelled += row.cancelled();
        suspended += row.suspended();
    }

    void add(ApprovalRow row) {
        switch (row.state()) {
            case "SUCCEEDED" -> succeeded += row.count();
            case "FAILED" -> failed += row.count();
            case "REJECTED" -> rejected += row.count();
            case "EXPIRED" -> expired += row.count();
            case "PENDING", "EXECUTING" -> pending += row.count();
            default -> throw new IllegalArgumentException("Unsupported approval state");
        }
    }

    ApprovalCounts approvals() {
        return new ApprovalCounts(succeeded + failed + rejected + pending + expired,
                succeeded, failed, rejected, pending, expired);
    }

    Outcomes outcomes() {
        return new Outcomes(completed, chatFailures - timedOut, timedOut, cancelled, suspended,
                Math.max(0, runs - completed - chatFailures - cancelled - suspended));
    }
}
