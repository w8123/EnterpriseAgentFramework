package com.enterprise.ai.control.mcp.application.port;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import org.springframework.http.ResponseEntity;

import java.util.Map;

/**
 * Port for extended Workflow, Agent, Page Copilot, Activity Insight, Business User,
 * Flow Evolution, and EvalOps v2 Evaluator Suite governance operations over {@code /mcp/platform}.
 *
 * <p>Nested delegate interfaces allow each owning Control module ({@code aiassist}, {@code activity},
 * {@code runtime}, {@code mcp/identity}) to run requests through {@code PlatformDelegatedRequestScope}
 * and its real console controller without introducing reciprocal or forbidden cross-module edges.</p>
 */
public interface McpPlatformExtendedWorkflowOpsPort {

    enum Operation {
        PAGE_COPILOT_INSPECT,
        PAGE_COPILOT_PROVISION,
        ACTIVITY_INSIGHTS_INSPECT,
        ACTIVITY_INSIGHTS_GENERATE,
        BUSINESS_USER_INSPECT,
        BUSINESS_USER_UPDATE,
        WORKFLOW_SDK_PARAM_INSPECT,
        WORKFLOW_SDK_PARAM_UPDATE,
        WORKFLOW_EXTERNAL_API_KEYS_INSPECT,
        WORKFLOW_EXTERNAL_API_KEY_REVOKE,
        FLOW_EVOLUTION_OVERVIEW,
        FLOW_EVOLUTION_EXPERIENCE_LIST,
        FLOW_EVOLUTION_SOP_PREVIEW,
        FLOW_EVOLUTION_SOP_EFFECTS,
        EVAL_EVALUATOR_SUITE_CREATE
    }

    ResponseEntity<?> call(PlatformAuthenticatedSession actor,
                           Operation operation,
                           String primaryId,
                           String secondaryId,
                           Map<String, Object> arguments);

    /** Implemented in {@code com.enterprise.ai.control.aiassist} to respect module dependency direction. */
    interface PageCopilotDelegate {
        ResponseEntity<?> inspectProject(PlatformAuthenticatedSession actor,
                                         long projectId,
                                         Map<String, Object> arguments);

        ResponseEntity<?> provision(PlatformAuthenticatedSession actor,
                                    long projectId,
                                    Map<String, Object> arguments);
    }

    /** Implemented in {@code com.enterprise.ai.control.activity} to respect module dependency direction. */
    interface ActivityInsightDelegate {
        ResponseEntity<?> inspectInsights(PlatformAuthenticatedSession actor,
                                          String projectCode,
                                          Map<String, Object> arguments);

        ResponseEntity<?> generateInsights(PlatformAuthenticatedSession actor,
                                           String projectCode,
                                           Map<String, Object> arguments);
    }

    /** Implemented in {@code com.enterprise.ai.control.runtime} to respect module dependency direction. */
    interface RuntimeWorkflowOpsDelegate {
        ResponseEntity<?> callRuntime(PlatformAuthenticatedSession actor,
                                      Operation operation,
                                      String primaryId,
                                      String secondaryId,
                                      Map<String, Object> arguments);
    }
}
