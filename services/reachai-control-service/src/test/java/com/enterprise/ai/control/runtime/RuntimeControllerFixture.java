package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.a2a.application.remoteagent.A2aRemoteBindingSnapshotAssembler;
import com.enterprise.ai.control.agentskill.AgentSkillBindingSnapshotAssembler;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.ControlAiCodingAccessGuard;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformBearerAuthService;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.market.AgentPluginCatalog;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Isolated controller collaborators. Authorization tests replace the access mock with real project checks. */
public final class RuntimeControllerFixture {
    private final RuntimeProxyClient runtime;
    private ControlAiCodingAccessGuard guard = mock(ControlAiCodingAccessGuard.class);
    private RuntimeAgentStreamProxy stream = mock(RuntimeAgentStreamProxy.class);
    private RuntimeTrustedAgentExecutionGateway execution = mock(RuntimeTrustedAgentExecutionGateway.class);
    private PlatformBearerAuthService auth = mock(PlatformBearerAuthService.class);
    private PersonalMemoryIdentityResolver identities = mock(PersonalMemoryIdentityResolver.class);
    private AgentSkillBindingSnapshotAssembler skills = mock(AgentSkillBindingSnapshotAssembler.class);
    private A2aRemoteBindingSnapshotAssembler remote = mock(A2aRemoteBindingSnapshotAssembler.class);

    public RuntimeControllerFixture(RuntimeProxyClient runtime) {
        this.runtime = runtime;
        when(execution.executionTarget(anyString())).thenAnswer(call ->
                ResponseEntity.ok(Map.of("id", call.<String>getArgument(0), "projectCode", "orders")));
        when(identities.resolveAttestedPlatformPrincipal(any(), isNull(), eq("default"))).thenAnswer(call -> {
            PlatformPrincipal user = call.getArgument(0);
            return new PersonalMemoryIdentityResolver.PersonalMemoryPrincipal(
                    "default", "mapped-" + user.getId(), user.getId(), user.getUsername(), null);
        });
        when(skills.assemble(any(), any(), any())).thenAnswer(call -> call.getArgument(1));
        when(skills.assembleForApplication(any(), any(), any(), any(), any())).thenAnswer(call -> call.getArgument(1));
        when(remote.assemble(any(), any(), any())).thenAnswer(call -> call.getArgument(1));
    }

    public RuntimeControllerFixture guard(ControlAiCodingAccessGuard value) { guard = value; return this; }
    RuntimeControllerFixture stream(RuntimeAgentStreamProxy value) { stream = value; return this; }
    RuntimeControllerFixture execution(RuntimeTrustedAgentExecutionGateway value) { execution = value; return this; }
    RuntimeControllerFixture auth(PlatformBearerAuthService value) { auth = value; return this; }
    RuntimeControllerFixture identities(PersonalMemoryIdentityResolver value) { identities = value; return this; }
    RuntimeControllerFixture skills(AgentSkillBindingSnapshotAssembler value) { skills = value; return this; }
    RuntimeControllerFixture remote(A2aRemoteBindingSnapshotAssembler value) { remote = value; return this; }

    public ControlRuntimePublicController build() {
        var bindings = new RuntimeAgentBindingGuard(runtime, skills, remote, mock(AgentPluginCatalog.class));
        var sandbox = mock(WorkflowSandboxBindingGuard.class);
        when(sandbox.guardConsoleWorkflowPayload(any(), any(), any(), any())).thenAnswer(call -> call.getArgument(1));
        when(sandbox.guardAiCodingWorkflowPayload(any(), any())).thenAnswer(call -> call.getArgument(0));
        var controller = new ControlRuntimePublicController(runtime, guard, stream, execution, auth, identities, bindings, sandbox);
        var access = mock(RuntimeManagementAccess.class);
        var actor = new PlatformAuthenticatedSession(new PlatformPrincipal(7L, "tester", "Test User"), "fixture",
                null, List.of("PROJECT_OWNER"), List.of(), List.of());
        when(access.require(any())).thenReturn(actor);
        when(access.requireProject(any(), any(), any())).thenReturn(actor);
        when(access.currentRequest()).thenReturn(new MockHttpServletRequest());
        when(access.visible(any(), any())).thenAnswer(call -> call.getArgument(1));
        when(access.decorate(any(), any(), any(), anyBoolean())).thenAnswer(call -> call.getArgument(2));
        when(access.workingCopy(any(), any(), any(), any())).thenAnswer(call -> call.getArgument(3));
        controller.setRuntimeManagementAccess(access);
        controller.setAgentDraftGateway(mock(RuntimeAgentDraftGateway.class));
        controller.setWorkflowReleaseGateway(mock(RuntimeWorkflowReleaseGateway.class));
        controller.setDebugSessionGateway(mock(RuntimeDebugSessionGateway.class));
        controller.setRunOpsReplayGateway(mock(RuntimeTrustedRunOpsReplayGateway.class));
        controller.setPageAssistantAttachmentGateway(mock(RuntimePageAssistantAttachmentGateway.class));
        controller.setPageAssistantSmokeGateway(mock(ControlPageAssistantSmokeGateway.class));
        controller.setWorkflowExternalApiAccessService(mock(WorkflowExternalApiAccessService.class));
        return controller;
    }
}
