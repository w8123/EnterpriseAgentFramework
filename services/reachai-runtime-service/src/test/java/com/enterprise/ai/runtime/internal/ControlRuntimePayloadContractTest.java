package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.control.managed.ControlManagedExecutionRuntimeClient;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract;
import com.enterprise.ai.control.platform.PlatformPageBridgeCommandService;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.managed.ManagedExecutionViews;
import com.enterprise.ai.runtime.workflow.RuntimePageWorkbenchExecutionReadinessService;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.introspect.BeanPropertyDefinition;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Keep service-owned Java types separate while checking what Jackson sends and accepts. */
class ControlRuntimePayloadContractTest {
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    @Test
    void pageWorkbenchReadsRuntimeProjections() {
        check(RuntimePageWorkbenchPublishedQueryService.PageActionReferenceView.class,
                PageWorkbenchContract.PageActionReferenceView.class);
        check(RuntimePageWorkbenchPublishedQueryService.PublishedWorkflowView.class,
                PageWorkbenchContract.PublishedWorkflowView.class);
        check(RuntimePageWorkbenchExecutionReadinessService.ExecutionReadinessView.class,
                PageWorkbenchContract.WorkflowExecutionReadinessView.class);
    }

    @Test
    void managedExecutionCommandsAndReplies() {
        check(ControlManagedExecutionRuntimeClient.CreateRequest.class, ManagedExecutionViews.CreateRequest.class);
        check(ControlManagedExecutionRuntimeClient.CancelRequest.class, ManagedExecutionViews.CancelRequest.class);
        check(ControlManagedExecutionRuntimeClient.ApprovalDecisionRequest.class,
                ManagedExecutionViews.ApprovalDecisionRequest.class);
        check(ManagedExecutionViews.CreatedView.class, ControlManagedExecutionRuntimeClient.CreatedView.class);
        check(ManagedExecutionViews.ExecutionView.class, ControlManagedExecutionRuntimeClient.ExecutionView.class);
        check(ManagedExecutionViews.ArtifactView.class, ControlManagedExecutionRuntimeClient.ArtifactView.class);
        check(ManagedExecutionViews.ApprovalDecisionView.class,
                ControlManagedExecutionRuntimeClient.ApprovalDecisionView.class);
        check(ManagedExecutionViews.ApprovalView.class, ControlManagedExecutionRuntimeClient.ApprovalView.class);
    }

    @Test
    void pageBridgeKeepsIdentityApprovalAndPhaseData() throws Exception {
        check(RuntimeControlCatalogClient.PageBridgeExecutionRequest.class,
                PlatformPageBridgeCommandService.PageBridgeExecutionRequest.class);
        check(RuntimeControlCatalogClient.PageBridgeContextResolutionRequest.class,
                PlatformPageBridgeCommandService.PageBridgeContextResolutionRequest.class);
        check(PlatformPageBridgeCommandService.PageBridgeContextResolution.class,
                RuntimeControlCatalogClient.PageBridgeContextResolution.class);

        // Runtime reads each phase as a map. Exercise the actual JSON boundary here.
        var phase = new PlatformPageBridgeCommandService.PageBridgePhase(
                "NAVIGATE", "req", "DONE", "home", "/home", "instance", null, Map.of("count", 1));
        var response = new PlatformPageBridgeCommandService.PageBridgeExecutionResponse(
                true, "OK", "DONE", Map.of("key", "value"), List.of(phase));
        var received = json.readValue(json.writeValueAsBytes(response),
                RuntimeControlCatalogClient.PageBridgeExecutionResponse.class);
        assertEquals(json.valueToTree(response), json.valueToTree(received));
    }

    private void check(Class<?> sender, Class<?> receiver) {
        var outbound = json.getSerializationConfig().introspect(json.constructType(sender)).findProperties();
        var inbound = json.getDeserializationConfig().introspect(json.constructType(receiver)).findProperties();
        var sent = fields(outbound.stream().filter(BeanPropertyDefinition::couldSerialize).toList());
        var accepted = fields(inbound.stream().filter(BeanPropertyDefinition::couldDeserialize).toList());
        String pair = sender.getName() + " -> " + receiver.getName();
        assertEquals(sent.keySet(), accepted.keySet(), pair);
        sent.forEach((name, source) -> {
            JavaType target = accepted.get(name);
            // Each service owns its nested records, including CreatedView.execution.
            if (source.isRecordType() && target.isRecordType()) {
                check(source.getRawClass(), target.getRawClass());
            } else {
                assertEquals(source, target, pair + "." + name);
            }
        });
    }

    private static Map<String, JavaType> fields(List<BeanPropertyDefinition> properties) {
        return properties.stream().collect(Collectors.toMap(
                BeanPropertyDefinition::getName, BeanPropertyDefinition::getPrimaryType));
    }
}
