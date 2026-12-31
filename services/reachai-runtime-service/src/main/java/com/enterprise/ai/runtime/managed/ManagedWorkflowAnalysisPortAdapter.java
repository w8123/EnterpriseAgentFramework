package com.enterprise.ai.runtime.managed;

import com.enterprise.ai.runtime.execution.RuntimeManagedAnalysisPort;
import org.springframework.stereotype.Component;

/** Bridges workflow {@code CODE(MANAGED)} read-only analysis submission to {@link ManagedExecutionService}. */
@Component
public class ManagedWorkflowAnalysisPortAdapter implements RuntimeManagedAnalysisPort {

    private final ManagedExecutionService executionService;

    public ManagedWorkflowAnalysisPortAdapter(ManagedExecutionService executionService) {
        this.executionService = executionService;
    }

    @Override
    public Submission submitReadOnlyAnalysis(String tenantId,
                                             String userId,
                                             String projectCode,
                                             String sourceRef,
                                             String executorProvider,
                                             String objective) {
        var task = new ManagedExecutionViews.CreateRequest(
                projectCode,
                "WORKFLOW_NODE",
                sourceRef,
                executorProvider,
                "ANALYZE_READONLY",
                null,
                "PROJECT_DEFAULT",
                objective,
                0,
                600,
                null);
        try {
            var job = executionService.create(tenantId, userId, task).execution();
            return new Submission(job.executionId(), job.status());
        } catch (ManagedExecutionException error) {
            throw new ManagedSubmissionException(error.code(), error.getMessage());
        }
    }
}
