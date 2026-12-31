package com.enterprise.ai.runtime.supervisor;


import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowToolSnapshot;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalPort.PolicyApprovalGrant;
import com.enterprise.ai.runtime.runops.RuntimeGuardDecisionWriter;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SupervisorToolPolicyServiceTest {

    private final SupervisorApprovalInteractionService approvalService = mock(SupervisorApprovalInteractionService.class);
    private final RuntimeGuardDecisionWriter guardDecisions = mock(RuntimeGuardDecisionWriter.class);
    private final SupervisorToolPolicyService service =
            new SupervisorToolPolicyService(guardDecisions, approvalService, new ObjectMapper());
    private SupervisorExecutionTraceService.TraceHandle trace;
    private final WorkflowExecutionIdentity actor =
            WorkflowExecutionIdentity.fromAgent("tenant-a", 7L, "demoqa", "u-1");
    private RuntimeAgentView agent;
    private RuntimeAgentConfigSnapshot config;

    @BeforeEach
    void setUp() {
        trace = new SupervisorExecutionTraceService.TraceHandle("trace-1", "span-1", 1L, LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("demoqa", "tenant-a", "demoqa", "AGENTSCOPE"));
        agent = new RuntimeAgentView(
                "agent-1", 7L, "demoqa", "team-assistant", "班组助手", null,
                "PROJECT", "[\"team:user\"]", true,
                7L, 7L, 1, "ACTIVE", "AGENTSCOPE", 1, null, null, null, null, null, null, null);
        config = RuntimeAgentConfigSnapshot.builder().id(7L).agentId("agent-1")
                .toolCatalogMode("ALLOW_LIST").policyProfile("STANDARD").configJson("""
                {"policy":{"allowedTenantIds":["tenant-a"],"permissionRoles":{"team:read":["team:user"]}}}
                """).build();
    }

    @Test
    void internalToolsRequireAProjectAgentAndMatchingVerifiedEmployeeEvenWhenInputClaimsAccess() {
        var body = Map.<String, Object>of("tenantId", "tenant-a", "projectCode", "demoqa", "roles", List.of("team:user"));
        var actor = WorkflowExecutionIdentity.fromEmbedSession("tenant-a", 7L, "demoqa", "u-1", List.of("team:user"));
        var scoped = config.toBuilder().toolCatalogMode("PROJECT_CAPABILITIES").build();
        assertTrue(service.evaluateProjectCapabilityAccess(agent, scoped, body, actor, trace).allowed());
        var independent = new RuntimeAgentView(
                "agent-2", null, null, "private", "独立助手", null, "PRIVATE", null, true,
                7L, 7L, 1, "ACTIVE", "AGENTSCOPE", 1, null, null, null, null, null, null, null);
        assertFalse(service.evaluateProjectCapabilityAccess(independent, scoped, body, actor, trace).allowed());
        assertFalse(service.evaluateProjectCapabilityAccess(agent, scoped, body, null, trace).allowed());
        var other = WorkflowExecutionIdentity.fromEmbedSession("tenant-a", 8L, "demoqa", "u-1", List.of("team:user"));
        assertFalse(service.evaluateProjectCapabilityAccess(agent, scoped, body, other, trace).allowed());
        var noRole = WorkflowExecutionIdentity.fromEmbedSession("tenant-a", 7L, "demoqa", "u-1");
        assertFalse(service.evaluateProjectCapabilityAccess(agent, scoped, body, noRole, trace).allowed());
        verifyNoInteractions(approvalService);
    }

    @Test
    void readDiscoveryUsesTheVerifiedCallerWithoutCreatingAnApprovalOrAudit() {
        var read = tool("READ", "team:read", true);
        var body = input("查询");
        var actor = WorkflowExecutionIdentity.fromEmbedSession("tenant-a", 7L, "demoqa", "u-1", List.of("team:user"));
        assertTrue(service.canDiscoverWorkflow(agent, config, read, body, actor));
        assertTrue(service.canDiscoverWorkflow(agent, config, read, body,
                WorkflowExecutionIdentity.fromAgent("tenant-a", 7L, "demoqa", "u-1")));
        for (var invalid : List.of(
                WorkflowExecutionIdentity.untrustedDebug(),
                WorkflowExecutionIdentity.fromEmbedSession("tenant-a", 7L, "demoqa", "u-1"),
                WorkflowExecutionIdentity.fromEmbedSession("tenant-a", 7L, "demoqa", "u-1", List.of("guest")),
                WorkflowExecutionIdentity.fromEmbedSession("tenant-a", 8L, "demoqa", "u-1", List.of("team:user")),
                WorkflowExecutionIdentity.fromEmbedSession("tenant-a", 7L, "other", "u-1", List.of("team:user")),
                WorkflowExecutionIdentity.fromEmbedSession("tenant-b", 7L, "demoqa", "u-1", List.of("team:user")))) {
            assertFalse(service.canDiscoverWorkflow(agent, config, read, body, invalid));
        }
        assertFalse(service.canDiscoverWorkflow(agent, config, read.toBuilder().enabled(false).build(), body, actor));
        assertFalse(service.canDiscoverWorkflow(agent, config, read.toBuilder().permissionKey(null).build(), body, actor));
        assertFalse(service.canDiscoverWorkflow(agent, config, tool("WRITE", "team:read", true), body, actor));
        assertFalse(service.canDiscoverWorkflow(agent, config, tool("READ", "team:read", false), body, actor));
        verifyNoInteractions(approvalService, guardDecisions);
    }

    @Test
    void readDiscoveryHidesToolsOutsideThePermissionRoleOrTenantAllowlist() {
        var read = tool("READ", "team:read", true);
        var operatorOnly = config.toBuilder().configJson("""
                {"policy":{"permissionRoles":{"team:read":["team:operator"]}}}
                """).build();
        var actor = WorkflowExecutionIdentity.fromEmbedSession("tenant-a", 7L, "demoqa", "u-1", List.of("team:user"));
        var deniedTenant = WorkflowExecutionIdentity.fromEmbedSession("tenant-b", 7L, "demoqa", "u-1", List.of("team:user"));
        assertFalse(service.canDiscoverWorkflow(agent, operatorOnly, read, input("查询"), actor));
        assertFalse(service.canDiscoverWorkflow(agent, config, read, Map.of(), deniedTenant));
        assertFalse(service.canDiscoverWorkflow(agent, config.toBuilder().configJson("{").build(), read, input("查询"), actor));
        verifyNoInteractions(approvalService, guardDecisions);
    }

    @Test
    void remoteAgentRequiresAnExplicitSupportedRisk() {
        for (String risk : new String[]{null, "", "READ_ONLY", "PAGE_ACTION", "OTHER"}) {
            var binding = new SupervisorRuntimeAdapter.RemoteAgentBinding(1L, 2L, 3L, 4L,
                    "remote", "orders", "Orders", "[]", "[]", risk, "team:read", true);
            var result = service.evaluateA2a(trace, agent, config, binding, input("query"), Map.of(), null,
                    WorkflowExecutionIdentity.fromAgent("tenant-a", 7L, "demoqa", "u-1"), RuntimeEvalExecutionContext.none());
            assertFalse(result.allowed());
            assertTrue(result.reason().contains("risk level"));
        }
        verifyNoInteractions(approvalService);
    }

    @Test
    void unsupportedWorkflowRiskCannotBeDiscoveredOrApprovedAsARead() {
        for (String risk : new String[]{null, "", "READ_ONLY", "UNKNOWN"}) {
            var invalid = tool(risk, "team:read", true);
            assertTrue(service.requiresWorkflowConfirmation(config, invalid));
            var decision = service.evaluate(trace, agent, config, invalid, input("query"), Map.of(), null, actor, RuntimeEvalExecutionContext.none());
            assertFalse(decision.allowed());
            assertFalse(decision.confirmationRequired());
        }
        verifyNoInteractions(approvalService);
    }

    @Test
    void allowsReadToolWhenProjectTenantRoleAndPermissionMatch() {
        RuntimeAgentWorkflowToolSnapshot tool = tool("READ", "team:read", true);

        SupervisorToolPolicyService.PolicyDecision decision = service.evaluate(
                trace, agent, config, tool, input("查询第一条有效班组信息"), Map.of(), null, actor, RuntimeEvalExecutionContext.none());

        assertTrue(decision.allowed());
        assertEquals("ALLOW", decision.decision());
        verifyNoInteractions(approvalService);
    }

    @Test
    void pageActionRequiresExplicitPageIntent() {
        RuntimeAgentWorkflowToolSnapshot tool = tool("PAGE_ACTION", "team:read", false);

        SupervisorToolPolicyService.PolicyDecision denied = service.evaluate(
                trace, agent, config, tool, input("查询第一条有效班组信息"), Map.of(), null, actor, RuntimeEvalExecutionContext.none());
        SupervisorToolPolicyService.PolicyDecision allowed = service.evaluate(
                trace, agent, config, tool, input("打开班组档案页面并查询第一条信息"), Map.of(), null, actor, RuntimeEvalExecutionContext.none());
        SupervisorToolPolicyService.PolicyDecision operateCurrentPage = service.evaluate(
                trace, agent, config, tool, input("请只操作当前班组档案页面，查询负责人为管理员的班组"), Map.of(), null, actor, RuntimeEvalExecutionContext.none());
        SupervisorToolPolicyService.PolicyDecision readCurrentPageState = service.evaluate(
                trace, agent, config, tool,
                input("请读取并告诉我当前页面状态，包括页面标识、筛选值和当前可见行数"), Map.of(), null, actor, RuntimeEvalExecutionContext.none());
        SupervisorToolPolicyService.PolicyDecision readCurrentPageStateInEnglish = service.evaluate(
                trace, agent, config, tool, input("Read the current page state and visible rows"), Map.of(), null, actor, RuntimeEvalExecutionContext.none());
        Map<String, Object> naturalPageQueryInput = new LinkedHashMap<>(input("请帮我查一下已关闭订单有多少条，只读查询，不要修改数据"));
        naturalPageQueryInput.put("pageKey", "mall.oms.order");
        SupervisorToolPolicyService.PolicyDecision naturalPageQuery = service.evaluate(
                trace, agent, config, tool, naturalPageQueryInput, Map.of(), null, actor, RuntimeEvalExecutionContext.none());
        Map<String, Object> mixedReadWriteInput = new LinkedHashMap<>(input("查询后删除订单"));
        mixedReadWriteInput.put("pageKey", "mall.oms.order");
        SupervisorToolPolicyService.PolicyDecision mixedReadWrite = service.evaluate(
                trace, agent, config, tool, mixedReadWriteInput, Map.of(), null, actor, RuntimeEvalExecutionContext.none());
        Map<String, Object> embeddedDisableInput = new LinkedHashMap<>(
                input("请停用班组 test，但在真正执行前必须先让我确认；现在不要直接修改数据"));
        embeddedDisableInput.put("pageKey", "demoqa.team.archive");
        SupervisorToolPolicyService.PolicyDecision embeddedDisable = service.evaluate(
                trace, agent, config, tool, embeddedDisableInput, Map.of(), null, actor, RuntimeEvalExecutionContext.none());
        Map<String, Object> negatedThenWriteInput = new LinkedHashMap<>(input("查询订单，不要删除 A，但删除 B"));
        negatedThenWriteInput.put("pageKey", "mall.oms.order");
        SupervisorToolPolicyService.PolicyDecision negatedThenWrite = service.evaluate(
                trace, agent, config, tool, negatedThenWriteInput, Map.of(), null, actor, RuntimeEvalExecutionContext.none());
        Map<String, Object> englishWriteInput = new LinkedHashMap<>(input("查询 orders and then delete one"));
        englishWriteInput.put("pageKey", "mall.oms.order");
        SupervisorToolPolicyService.PolicyDecision englishWrite = service.evaluate(
                trace, agent, config, tool, englishWriteInput, Map.of(), null, actor, RuntimeEvalExecutionContext.none());
        Map<String, Object> negatedOnlyInput = new LinkedHashMap<>(input("不要停用班组 test"));
        negatedOnlyInput.put("pageKey", "demoqa.team.archive");
        SupervisorToolPolicyService.PolicyDecision negatedOnly = service.evaluate(
                trace, agent, config, tool, negatedOnlyInput, Map.of(), null, actor, RuntimeEvalExecutionContext.none());

        assertFalse(denied.allowed());
        assertEquals("DENY", denied.decision());
        assertTrue(allowed.allowed());
        assertTrue(operateCurrentPage.allowed());
        assertTrue(readCurrentPageState.allowed());
        assertTrue(readCurrentPageStateInEnglish.allowed());
        assertTrue(naturalPageQuery.allowed());
        assertTrue(mixedReadWrite.allowed());
        assertTrue(embeddedDisable.allowed());
        assertTrue(negatedThenWrite.allowed());
        assertTrue(englishWrite.allowed());
        assertFalse(negatedOnly.allowed());
    }

    @Test
    void pageAdviceDoesNotAuthorizeWorkflow() {
        RuntimeAgentWorkflowToolSnapshot tool = tool("PAGE_ACTION", "team:read", false);
        for (String message : List.of(
                "请解释怎么修改客户资料",
                "页面上填写表单是什么意思",
                "告诉我如何打开订单页面",
                "Explain how to open the customer page",
                "打开页面，不许删除页面数据",
                "open the page, do not delete the page")) {
            var request = new LinkedHashMap<>(input(message));
            request.put("pageKey", "example.current");
            assertFalse(service.evaluate(trace, agent, config, tool, request, Map.of(), null, actor, RuntimeEvalExecutionContext.none()).allowed(), message);
        }
        for (String message : List.of(
                "请打开客户资料页面",
                "请在页面上填写订单编号",
                "请解释如何查询，然后打开客户资料页面")) {
            var request = new LinkedHashMap<>(input(message));
            request.put("pageKey", "example.current");
            assertTrue(service.evaluate(trace, agent, config, tool, request, Map.of(), null, actor, RuntimeEvalExecutionContext.none()).allowed(), message);
        }
    }

    @Test
    void recognizesPositiveControlOperationsWithoutTreatingNegatedCommandsAsConsent() {
        RuntimeAgentWorkflowToolSnapshot tool = tool("PAGE_ACTION", "team:read", false);
        for (String message : List.of(
                "请将首页搜索框填写手机，仅填写，不要搜索",
                "把搜索框填入手机",
                "请清空当前搜索框",
                "不要搜索，但是在搜索框输入手机",
                "Please fill the search box with phone")) {
            var request = new LinkedHashMap<>(input(message));
            request.put("pageKey", "mall-home");
            assertTrue(service.evaluate(trace, agent, config, tool, request, Map.of(), null, actor, RuntimeEvalExecutionContext.none()).allowed(), message);
        }
        for (String message : List.of(
                "不要在页面上输入手机",
                "我不想你在页面上输入手机",
                "我不在页面上输入手机",
                "我不会在页面上输入手机",
                "不用在页面上填写手机",
                "不把手机填入搜索框",
                "不要清空搜索框，请查询我的订单",
                "查询订单，不要操作页面",
                "查询订单，别动页面",
                "查看订单，不要改搜索框",
                "查询订单，不要删除页面上的内容",
                "请查询订单，但是不要点击按钮",
                "如果我说打开页面，请不要操作",
                "说明里写着\u201c打开页面\u201d，请不要操作",
                "我没有要求你在页面上填写手机",
                "请勿填写搜索框",
                "别清空搜索框",
                "不输入搜索框",
                "禁止打开页面",
                "Do not fill the search box on the page",
                "Without clearing the search box, open the page",
                "please inspect data, do not click the button",
                "show data, do not touch the page",
                "页面上现在有手机")) {
            var request = new LinkedHashMap<>(input(message));
            request.put("pageKey", "mall-home");
            assertFalse(service.evaluate(trace, agent, config, tool, request, Map.of(), null, actor, RuntimeEvalExecutionContext.none()).allowed(), message);
        }
        assertFalse(service.evaluate(trace, agent, config, tool,
                input("请将首页搜索框填写手机，仅填写，不要搜索"), Map.of(), null, actor, RuntimeEvalExecutionContext.none()).allowed());
        var unauthorized = new LinkedHashMap<>(input("请将首页搜索框填写手机"));
        unauthorized.put("pageKey", "mall-home");
        unauthorized.put("tenantId", "other-tenant");
        assertFalse(service.evaluate(trace, agent, config, tool, unauthorized, Map.of(), null, actor, RuntimeEvalExecutionContext.none()).allowed());
    }

    @Test
    void deniesPersonalProfileChangesAsLegacyPageActionEvenInBoundPage() {
        RuntimeAgentWorkflowToolSnapshot tool = tool("PAGE_ACTION", "team:read", false);
        for (String message : List.of(
                "帮我改一下个人信息\n昵称 演示用户\n个性签名 快乐生活\n地址 示例街道",
                "请帮我更改我的个人资料",
                "如果我要更改个人信息，需要怎么做？",
                "请解释怎么修改个人资料")) {
            var request = new LinkedHashMap<>(input(message));
            request.put("pageKey", "mall-home");
            assertFalse(service.evaluate(trace, agent, config, tool, request, Map.of(), null, actor, RuntimeEvalExecutionContext.none()).allowed(), message);
        }
        assertFalse(service.evaluate(trace, agent, config, tool,
                input("帮我改一下个人信息"), Map.of(), null, actor, RuntimeEvalExecutionContext.none()).allowed());
    }

    @Test
    void trustedDraftRequiresConfirmationAndRejectsChangedPin() {
        var tool = tool("PAGE_ACTION", "team:read", false);
        var identity = WorkflowExecutionIdentity.fromEmbedSession("tenant-a", 7L, "demoqa", "user-a");
        Map<String, Object> args = Map.of("nickname", "小黑");
        Map<String, Object> pin = Map.of("declaration", Map.of("approvalId", 7, "revision", 1));
        when(approvalService.createTrustedPageDraft(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new SupervisorApprovalInteractionService.ApprovalRequest("spv-draft", Map.of("type", "CONFIRM")));
        var waiting = service.evaluateTrustedPageDraft(trace, agent, config, tool,
                input("帮我改一下个人信息，昵称小黑"), args, null, identity, RuntimeEvalExecutionContext.none(), pin);
        assertFalse(waiting.allowed());
        assertTrue(waiting.confirmationRequired());
        var grant = new PolicyApprovalGrant("spv-draft", "team:read", tool.getToolName(), args, "user-a", pin);
        assertTrue(service.evaluateTrustedPageDraft(trace, agent, config, tool,
                input("帮我改一下个人信息，昵称小黑"), args, grant, identity, RuntimeEvalExecutionContext.none(), pin).allowed());
        Map<String, Object> changed = Map.of("declaration", Map.of("approvalId", 7, "revision", 2));
        assertFalse(service.evaluateTrustedPageDraft(trace, agent, config, tool,
                input("帮我改一下个人信息，昵称小黑"), args, grant, identity, RuntimeEvalExecutionContext.none(), changed).allowed());
        assertFalse(service.evaluateTrustedPageDraft(trace, agent, config, tool,
                input("帮我改一下个人信息，昵称小黑"), args, grant, identity, RuntimeEvalExecutionContext.none(), null).allowed());
        var mislabeled = tool("READ", "team:read", true);
        assertFalse(service.evaluateTrustedPageDraft(trace, agent, config, mislabeled,
                input("帮我改一下个人信息，昵称小黑"), args, null, identity, RuntimeEvalExecutionContext.none(), pin).allowed());
        var missingPermission = tool("PAGE_ACTION", null, false);
        var missingDecision = service.evaluateTrustedPageDraft(trace, agent, config, missingPermission,
                input("帮我改一下个人信息，昵称小黑"), args, null, identity, RuntimeEvalExecutionContext.none(), pin);
        assertFalse(missingDecision.allowed()); assertFalse(missingDecision.confirmationRequired());
    }

    @Test
    void writeToolPausesForExactOneTimeApproval() {
        RuntimeAgentWorkflowToolSnapshot tool = tool("WRITE", "team:write", false);
        config = config.toBuilder().configJson("""
                {"policy":{"allowedTenantIds":["tenant-a"],"permissionRoles":{"team:write":["team:user"]}}}
                """).build();
        Map<String, Object> args = Map.of("teamId", "T-1", "name", "一班");
        when(approvalService.create(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new SupervisorApprovalInteractionService.ApprovalRequest(
                        "spv_1", Map.of("component", "confirm")));
        WorkflowExecutionIdentity trustedIdentity =
                actor;

        SupervisorToolPolicyService.PolicyDecision pending = service.evaluate(
                trace, agent, config, tool, input("把 T-1 班组名称改为一班"), args, null, trustedIdentity, RuntimeEvalExecutionContext.none());
        PolicyApprovalGrant exactGrant = new PolicyApprovalGrant(
                "spv_1", "team:write", "query_team", args, "u-1", Map.of());
        SupervisorToolPolicyService.PolicyDecision approved = service.evaluate(
                trace, agent, config, tool, input("把 T-1 班组名称改为一班"), args, exactGrant, actor, RuntimeEvalExecutionContext.none());
        verify(approvalService).create(
                any(), any(), any(), any(), any(), any(), any(), same(trustedIdentity));
        SupervisorToolPolicyService.PolicyDecision changedArgs = service.evaluate(
                trace, agent, config, tool, input("把 T-1 班组名称改为二班"),
                Map.of("teamId", "T-1", "name", "二班"), exactGrant, actor, RuntimeEvalExecutionContext.none());

        assertTrue(pending.confirmationRequired());
        assertEquals("spv_1", pending.interactionId());
        assertNotNull(pending.uiRequest());
        verify(approvalService, org.mockito.Mockito.times(2)).create(
                any(), any(), any(), any(), any(), any(), any(), same(trustedIdentity));
        assertTrue(approved.allowed());
        assertTrue(changedArgs.confirmationRequired());
    }

    @Test
    void irreversibleToolIsDeniedByDefault() {
        RuntimeAgentWorkflowToolSnapshot tool = tool("IRREVERSIBLE", "team:delete", false);

        SupervisorToolPolicyService.PolicyDecision decision = service.evaluate(
                trace, agent, config, tool, input("删除班组 T-1"), Map.of("teamId", "T-1"), null, actor, RuntimeEvalExecutionContext.none());

        assertFalse(decision.allowed());
        assertFalse(decision.confirmationRequired());
        assertEquals("DENY", decision.decision());
    }

    @Test
    void evalBlocksWriteBeforeCreatingApprovalButStillAllowsRead() {
        RuntimeAgentWorkflowToolSnapshot write = tool("WRITE", "team:write", false);
        RuntimeAgentWorkflowToolSnapshot read = tool("READ", "team:read", true);
        config = config.toBuilder().configJson("""
                {"policy":{"allowedTenantIds":["tenant-a"],"permissionRoles":{
                  "team:write":["team:user"],"team:read":["team:user"]}}}
                """).build();
        RuntimeEvalExecutionContext evaluation =
                RuntimeEvalExecutionContext.readOnly("exp-1", "item-1", null);

        SupervisorToolPolicyService.PolicyDecision blocked = service.evaluate(
                trace, agent, config, write, input("修改班组"), Map.of(), null, null, evaluation);
        SupervisorToolPolicyService.PolicyDecision allowed = service.evaluate(
                trace, agent, config, read, input("查询班组"), Map.of(), null, null, evaluation);

        assertFalse(blocked.allowed());
        assertFalse(blocked.confirmationRequired());
        assertEquals("EVAL_SIDE_EFFECT_BLOCKED", blocked.decision());
        assertTrue(allowed.allowed());
        verifyNoInteractions(approvalService);
    }

    @Test
    void rejectsMismatchedProjectTenantRoleAndMissingPermission() {
        RuntimeAgentWorkflowToolSnapshot tool = tool("READ", "team:read", true);
        assertEquals("DENY", service.evaluate(trace, agent, config, tool,
                Map.of("message", "查询", "projectCode", "other", "tenantId", "tenant-a",
                        "roles", List.of("team:user")), Map.of(), null, actor, RuntimeEvalExecutionContext.none()).decision());
        assertEquals("DENY", service.evaluate(trace, agent, config, tool,
                Map.of("message", "查询", "projectCode", "demoqa", "tenantId", "tenant-b",
                        "roles", List.of("team:user")), Map.of(), null, actor, RuntimeEvalExecutionContext.none()).decision());
        assertEquals("DENY", service.evaluate(trace, agent, config, tool,
                Map.of("message", "查询", "projectCode", "demoqa", "tenantId", "tenant-a",
                        "roles", List.of("guest")), Map.of(), null, actor, RuntimeEvalExecutionContext.none()).decision());
        tool = tool.toBuilder().permissionKey(null).build();
        assertEquals("DENY", service.evaluate(trace, agent, config, tool,
                input("查询"), Map.of(), null, actor, RuntimeEvalExecutionContext.none()).decision());
    }

    @Test
    void rejectsInvalidPolicyJsonInsteadOfSkippingTenantAndPermissionChecks() {
        config = config.toBuilder().configJson("{invalid-json").build();

        SupervisorToolPolicyService.PolicyDecision decision = service.evaluate(
                trace, agent, config, tool("READ", "team:read", true), input("query"), Map.of(), null, actor, RuntimeEvalExecutionContext.none());

        assertFalse(decision.allowed());
        assertEquals("DENY", decision.decision());
        assertEquals("Supervisor policy configuration is invalid", decision.reason());
    }

    private RuntimeAgentWorkflowToolSnapshot tool(String risk, String permissionKey, boolean readOnly) {
        RuntimeAgentWorkflowToolSnapshot tool = RuntimeAgentWorkflowToolSnapshot.builder()
                .toolName("query_team")
                .workflowId("wf-team")
                .riskLevel(risk)
                .permissionKey(permissionKey)
                .readOnly(readOnly)
                .enabled(true)
                .build();
        return tool;
    }

    private Map<String, Object> input(String message) {
        return Map.of(
                "message", message,
                "projectCode", "demoqa",
                "tenantId", "tenant-a",
                "roles", List.of("team:user"),
                "sessionId", "session-1",
                "userId", "u-1");
    }
}
