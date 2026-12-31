package com.enterprise.ai.runtime.execution.business;

import com.enterprise.ai.agent.graph.BusinessReadBinding;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.CallResult;
import com.enterprise.ai.runtime.client.control.RuntimePersonalBusinessClient;
import com.enterprise.ai.runtime.client.control.RuntimePersonalBusinessClient.CallRequest;
import com.enterprise.ai.runtime.client.control.RuntimePersonalBusinessClient.PinRequest;
import com.enterprise.ai.runtime.client.control.RuntimePersonalBusinessClient.PinResult;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** No project token is accepted here. The Control owner resolves the recipient, pin and employee each time. */
@Service
@RequiredArgsConstructor
public class RuntimeBusinessReadService {
    private final RuntimePersonalBusinessClient control;

    public PinResult verify(String workflow, GraphSpec.Node node) {
        var binding = BusinessReadBinding.read(node);
        if (!StringUtils.hasText(workflow)) throw denied();
        var scope = new AgentCapabilityScope(binding.projectCode(), "CUSTOM", "READ",
                Map.of(), Set.of(binding.key()), Set.of());
        PinResult result;
        try {
            result = control.pin(new PinRequest("WORKFLOW", workflow, binding.projectId(), binding.projectCode(), scope));
        } catch (RuntimeException error) {
            throw denied();
        }
        if (result == null || result.scope() == null || !binding.projectCode().equals(result.scope().projectCode())
                || !Map.of(binding.key(), List.of(binding.version())).equals(result.scope().pins())
                || result.operations() == null || result.operations().size() != 1) throw denied();
        var op = result.operations().get(0);
        if (op == null || !binding.key().equals(op.key()) || !binding.version().equals(op.version())
                || !StringUtils.hasText(op.name())) throw denied();
        return result;
    }

    public void publish(String workflow, GraphSpec.Node node) {
        var operation = verify(workflow, node).operations().get(0);
        node.getRef().setAssetType(BusinessReadBinding.TYPE);
        node.getRef().setContractHash(operation.version());
    }

    public CallResult invoke(WorkflowExecutionIdentity identity, GraphSpec.Node node, Map<String,Object> arguments) {
        if (identity == null || !identity.isPersonal() || !identity.independentWorkflow()
                || !identity.userTrusted() || !"default".equals(identity.tenantId())) throw denied();
        var binding = BusinessReadBinding.published(node);
        var host = identity.hostAccess();
        if (host != null && (!host.live() || !host.systems().contains(binding.projectCode()))) throw denied();
        var resolved = verify(identity.workflowId(), node);
        var op = resolved.operations().get(0);
        boolean direct = "WORKFLOW".equals(identity.personalRootKind())
                && identity.workflowId().equals(identity.personalRootId());
        var call = new CallRequest("WORKFLOW", identity.workflowId(), identity.personalVersionId().toString(),
                Long.parseLong(identity.userId().substring("platform-user:".length())),
                binding.projectId(), binding.projectCode(), resolved.scope().execution(), op.name(), arguments, null,
                direct ? null : identity.personalRootKind(), direct ? null : identity.personalRootId(),
                direct ? null : identity.personalRootVersionId().toString(),
                identity.personalParentId() == null ? null : "WORKFLOW", identity.personalParentId(),
                identity.personalParentVersionId() == null ? null : identity.personalParentVersionId().toString(), host);
        var result = control.call(call);
        if (result == null || result.approvalPending() || result.success() && (!"READ".equals(result.riskLevel())
                || !binding.key().equals(result.sourceKind() + ":" + result.sourceRef()))) throw denied();
        return result;
    }

    private static IllegalArgumentException denied() {
        return new IllegalArgumentException("业务系统授权或操作版本已变化，请重新核对目标和只读操作");
    }
}
