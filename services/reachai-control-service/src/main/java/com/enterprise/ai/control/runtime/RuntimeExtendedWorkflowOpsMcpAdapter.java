package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformDelegatedRequestScope;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.application.port.McpPlatformExtendedWorkflowOpsPort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformExtendedWorkflowOpsPort.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Owning-module adapter for Runtime-backed Workflow SDK parameter hot-tuning,
 * Workflow external API key revocation, Agent learned-flow draft creation,
 * Flow Evolution overview, and EvalOps v2 evaluator suite creation.
 */
@Component
@RequiredArgsConstructor
final class RuntimeExtendedWorkflowOpsMcpAdapter
        implements McpPlatformExtendedWorkflowOpsPort.RuntimeWorkflowOpsDelegate {

    private final ControlRuntimePublicController runtimeController;
    private final WorkflowExternalApiManagementController externalApiController;
    private final PlatformDelegatedRequestScope scope;

    @Override
    public ResponseEntity<?> callRuntime(PlatformAuthenticatedSession actor,
                                         Operation operation,
                                         String primaryId,
                                         String secondaryId,
                                         Map<String, Object> arguments) {
        Map<String, Object> args = arguments == null ? Map.of() : arguments;
        return scope.run(actor, request -> switch (operation) {
            case WORKFLOW_SDK_PARAM_INSPECT -> {
                ControlRuntimeGovernanceSupport.requireExistingWorkflowWrite(runtimeController, primaryId, null);
                yield runtimeController.workflowWorkingCopy(primaryId);
            }
            case WORKFLOW_SDK_PARAM_UPDATE -> runtimeController.applySdkParamOverrides(primaryId, args);
            case WORKFLOW_EXTERNAL_API_KEYS_INSPECT -> {
                ResponseEntity<WorkflowExternalApiAccessService.AccessView> accessRes =
                        externalApiController.getAccess(primaryId);
                if (runtimeController.runtimeManagementAccess != null
                        && accessRes != null
                        && accessRes.getStatusCode().is2xxSuccessful()
                        && accessRes.getBody() != null) {
                    PlatformAuthenticatedSession session =
                            runtimeController.runtimeManagementAccess.require(PlatformPermissions.WORKFLOW_PUBLISH);
                    runtimeController.runtimeManagementAccess.requireProject(
                            session,
                            PlatformPermissions.WORKFLOW_PUBLISH,
                            accessRes.getBody().projectId(),
                            accessRes.getBody().projectCode());
                }
                yield externalApiController.listKeys(primaryId);
            }
            case WORKFLOW_EXTERNAL_API_KEY_REVOKE -> externalApiController.revokeKey(primaryId, secondaryId);
            case AGENT_LEARNED_FLOW_DRAFT_CREATE -> runtimeController.draftLearnedFlow(primaryId, args);
            case FLOW_EVOLUTION_OVERVIEW -> runtimeController.flowEvolutionOverview(
                    primaryId,
                    args.get("days") instanceof Number n ? n.intValue() : null,
                    args.get("refresh") instanceof Boolean b ? b : null);
            case EVAL_EVALUATOR_SUITE_CREATE -> runtimeController.createEvalOpsEvaluatorSuite(request, args);
            default -> throw new IllegalArgumentException("Unsupported runtime workflow ops operation: " + operation);
        });
    }
}
