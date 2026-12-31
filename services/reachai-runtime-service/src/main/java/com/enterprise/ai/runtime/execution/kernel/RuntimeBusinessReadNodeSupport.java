package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.BusinessReadBinding;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.common.response.BusinessResponseEnvelope;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;

import static com.enterprise.ai.runtime.execution.kernel.RuntimeNodeResults.cancelled;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeNodeResults.failure;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeNodeResults.nodeMetadata;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeNodeResults.success;

/** An upstream failure must not expose raw responses to later nodes. */
final class RuntimeBusinessReadNodeSupport {
    private RuntimeBusinessReadNodeSupport() {}

    static RuntimeGraphSpecExecutionResult execute(GraphSpec.Node node, RuntimeNodeExecutionContext execution,
                                                   RuntimeEvalExecutionContext evaluation, RuntimeActionNodeHandlers actions) {
        var nodeType = "TOOL";
        var context = execution.variables();
        var businessReads = actions.businessReads;
        if (evaluation.blocksRawExternalCalls() || evaluation.requiresReadOnlyCapability() || businessReads == null) {
            return failure("WORKFLOW_BUSINESS_READ_DENIED", "仅允许从个人入口运行已发布的只读操作", node.getId(), nodeType);
        }
        try {
            var identity = RuntimeTrustedExecutionContexts.identity(context);
            var selected = BusinessReadBinding.published(node);
            var reply = businessReads.invoke(identity, node, actions.buildToolInput(node, context));
            if (execution.cancellation().isCancelled()) return cancelled(node.getId(), nodeType);
            if (!reply.success() || reply.output() == null || BusinessResponseEnvelope.failure(reply.output()).isPresent()) {
                return failure("WORKFLOW_BUSINESS_READ_FAILED", selected.projectCode() + " 未返回可核实的业务结果", node.getId(), nodeType);
            }
            var metadata = nodeMetadata(node, nodeType);
            metadata.put("sourceProjectCode", selected.projectCode());
            metadata.put("sourceKey", selected.key());
            metadata.put("sourceVersion", selected.version());
            metadata.put("sideEffect", "READ");
            metadata.put("structuredOutput", reply.output());
            return success(node, nodeType, String.valueOf(reply.output()), metadata);
        } catch (IllegalArgumentException denied) {
            return failure("WORKFLOW_BUSINESS_READ_DENIED", "目标账号、授权或操作版本无法核实", node.getId(), nodeType);
        } catch (RuntimeException unavailable) {
            return failure("WORKFLOW_BUSINESS_READ_UNAVAILABLE", "目标系统不可用，未取得可信结果", node.getId(), nodeType);
        }
    }
}
