package com.enterprise.ai.control.platform;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.client.knowledge.KnowledgeWorkflowFileClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.enterprise.ai.control.mcp.application.employee.AiToolConnectionService;
import com.enterprise.ai.control.mcp.application.employee.AiToolConnectionService.EmployeeOwner;
import com.enterprise.ai.control.mcp.application.employee.AiToolConnectionService.SystemOption;
import com.enterprise.ai.control.runtime.WorkflowExternalApiAccessService;
import com.enterprise.ai.control.runtime.WorkflowExternalApiAccessService.EnabledWorkflowAccess;
import com.enterprise.ai.control.runtime.WorkflowExternalApiRateLimiter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import feign.Request;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class EmployeePortalWorkflowControllerTest {

    @Mock
    private EmployeePortalSessionService sessions;
    @Mock
    private AiToolConnectionService connectionService;
    @Mock
    private WorkflowExternalApiAccessService accessService;
    @Mock
    private InternalServiceAuthSigner signer;
    @Mock
    private RuntimeProxyClient runtime;
    @Mock
    private PlatformAuthAuditService audit;
    @Mock
    private KnowledgeWorkflowFileClient workflowFileClient;

    private ObjectMapper json;
    private MockMvc mvc;
    private EmployeeOwner owner;

    @BeforeEach
    void setUp() {
        json = new ObjectMapper();
        EmployeePortalWorkflowController controller = new EmployeePortalWorkflowController(
                sessions,
                connectionService,
                accessService,
                signer,
                runtime,
                WorkflowExternalApiRateLimiter.unlimited(),
                audit,
                json);
        controller.setWorkflowFileClient(workflowFileClient);
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
        owner = new EmployeeOwner("t1", 100L, "app-1", "erp", "u1", "张三", List.of("USER"));
    }

    @Test
    void rejectsUnauthenticatedList() throws Exception {
        when(sessions.resolve(null)).thenReturn(Optional.empty());
        mvc.perform(get("/api/employee-portal/workflows"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401));
    }

    @Test
    void listsOnlyEnabledPublishedWorkflowsInAuthorizedSystems() throws Exception {
        when(sessions.resolve("tok-1")).thenReturn(Optional.of(owner));
        when(connectionService.options(owner)).thenReturn(List.of(
                new SystemOption("erp", "企业 ERP", 4, true)));
        EnabledWorkflowAccess wf1 = new EnabledWorkflowAccess("wf_contract", 1L, "erp");
        EnabledWorkflowAccess wfUnpublished = new EnabledWorkflowAccess("wf_draft", 1L, "erp");
        when(accessService.listEnabledByProjectCodes(List.of("erp"))).thenReturn(List.of(wf1, wfUnpublished));
        when(signer.sign(anyString(), anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(Map.of("X-Internal-Auth", "signed"));
        when(runtime.getExternalWorkflowParameters(eq("wf_contract"), anyMap())).thenReturn(ResponseEntity.ok(Map.of(
                "workflowId", "wf_contract",
                "workflowName", "合同风控助手",
                "description", "自动审阅合同条款",
                "versionId", 12,
                "version", "v1.2",
                "fields", List.of(Map.of("name", "question", "type", "string", "required", true)))));
        Request fakeReq = Request.create(Request.HttpMethod.GET, "/internal/runtime/external-workflows/wf_draft/parameters",
                Map.of(), null, StandardCharsets.UTF_8, null);
        when(runtime.getExternalWorkflowParameters(eq("wf_draft"), anyMap()))
                .thenThrow(new FeignException.Conflict("not published", fakeReq, null, Map.of()));

        mvc.perform(get("/api/employee-portal/workflows")
                        .header("Authorization", "Bearer tok-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].workflowId").value("wf_contract"))
                .andExpect(jsonPath("$.data[0].name").value("合同风控助手"))
                .andExpect(jsonPath("$.data[0].systemName").value("企业 ERP"))
                .andExpect(jsonPath("$.data[0].version").value("v1.2"));
    }

    @Test
    void blocksCrossProjectRunWith403() throws Exception {
        when(sessions.resolve("tok-1")).thenReturn(Optional.of(owner));
        when(connectionService.options(owner)).thenReturn(List.of(
                new SystemOption("erp", "企业 ERP", 4, true)));
        when(accessService.findEnabledWorkflow("wf_hr"))
                .thenReturn(Optional.of(new EnabledWorkflowAccess("wf_hr", 2L, "hr-secret")));

        mvc.perform(post("/api/employee-portal/workflows/wf_hr/run")
                        .header("Authorization", "Bearer tok-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inputs\":{\"q\":\"salary\"}}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    void runsAuthorizedWorkflowAndRecordsAudit() throws Exception {
        when(sessions.resolve("tok-1")).thenReturn(Optional.of(owner));
        when(connectionService.options(owner)).thenReturn(List.of(
                new SystemOption("erp", "企业 ERP", 4, true)));
        when(accessService.findEnabledWorkflow("wf_contract"))
                .thenReturn(Optional.of(new EnabledWorkflowAccess("wf_contract", 1L, "erp")));
        when(signer.sign(anyString(), anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(Map.of("X-Internal-Auth", "signed"));
        when(runtime.runExternalWorkflow(eq("wf_contract"), anyMap(), any(byte[].class)))
                .thenReturn(ResponseEntity.ok(Map.of(
                        "executionId", "exec_1",
                        "traceId", "trace_1",
                        "status", "COMPLETED",
                        "success", true,
                        "answer", "无高风险条款")));

        mvc.perform(post("/api/employee-portal/workflows/wf_contract/run")
                        .header("Authorization", "Bearer tok-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inputs\":{\"question\":\"审阅条款\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.success").value(true))
                .andExpect(jsonPath("$.data.answer").value("无高风险条款"));

        verify(audit).record(eq(null), eq("EMPLOYEE_PORTAL_WORKFLOW_RUN"), eq("RUN"), eq("wf_contract"), anyMap());
    }

    @Test
    void isolatesConversationIdPerEmployeeAndRewritesLogicalIdInResponse() throws Exception {
        EmployeeOwner employeeB = new EmployeeOwner("t1", 101L, "app-1", "erp", "u2", "李四", List.of("USER"));
        when(sessions.resolve("tok-a")).thenReturn(Optional.of(owner));
        when(sessions.resolve("tok-b")).thenReturn(Optional.of(employeeB));
        when(connectionService.options(owner)).thenReturn(List.of(new SystemOption("erp", "企业 ERP", 4, true)));
        when(connectionService.options(employeeB)).thenReturn(List.of(new SystemOption("erp", "企业 ERP", 4, true)));
        when(accessService.findEnabledWorkflow("wf_contract"))
                .thenReturn(Optional.of(new EnabledWorkflowAccess("wf_contract", 1L, "erp")));
        when(signer.sign(anyString(), anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(Map.of("X-Internal-Auth", "signed"));
        when(runtime.runExternalWorkflow(eq("wf_contract"), anyMap(), any(byte[].class)))
                .thenAnswer(call -> {
                    JsonNode sent = json.readTree(call.<byte[]>getArgument(2));
                    return ResponseEntity.ok(Map.of(
                            "executionId", "exec_conv",
                            "status", "COMPLETED",
                            "success", true,
                            "answer", "ok",
                            "conversationId", sent.get("conversationId").asText()));
                });

        mvc.perform(post("/api/employee-portal/workflows/wf_contract/run")
                        .header("Authorization", "Bearer tok-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"你好\",\"conversationId\":\"shared-conv-1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.conversationId").value("shared-conv-1"));

        mvc.perform(post("/api/employee-portal/workflows/wf_contract/run")
                        .header("Authorization", "Bearer tok-b")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"读取历史\",\"conversationId\":\"shared-conv-1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.conversationId").value("shared-conv-1"));

        ArgumentCaptor<byte[]> bodyCaptor = ArgumentCaptor.forClass(byte[].class);
        verify(runtime, times(2)).runExternalWorkflow(eq("wf_contract"), anyMap(), bodyCaptor.capture());
        String convA = json.readTree(bodyCaptor.getAllValues().get(0)).get("conversationId").asText();
        String convB = json.readTree(bodyCaptor.getAllValues().get(1)).get("conversationId").asText();

        assertTrue(convA.startsWith("emp_") && convA.length() == 52);
        assertTrue(convB.startsWith("emp_") && convB.length() == 52);
        assertNotEquals("shared-conv-1", convA);
        assertNotEquals(convA, convB, "Employee B must never resolve to Employee A's conversationId");
        assertEquals(EmployeePortalWorkflowController.deriveRuntimeConversationId(owner, "shared-conv-1"), convA);
        assertEquals(EmployeePortalWorkflowController.deriveRuntimeConversationId(employeeB, "shared-conv-1"), convB);
    }

    @Test
    void uploadsFileForAuthorizedWorkflow() throws Exception {
        when(sessions.resolve("tok-1")).thenReturn(Optional.of(owner));
        when(connectionService.options(owner)).thenReturn(List.of(
                new SystemOption("erp", "企业 ERP", 4, true)));
        when(accessService.findEnabledWorkflow("wf_contract"))
                .thenReturn(Optional.of(new EnabledWorkflowAccess("wf_contract", 1L, "erp")));
        when(workflowFileClient.upload(any())).thenReturn(ApiResult.ok(Map.of(
                "fileId", "f1",
                "fileRef", "reachai-file://f1",
                "fileName", "contract.pdf",
                "sizeBytes", 12)));

        MockMultipartFile file = new MockMultipartFile(
                "file", "contract.pdf", "application/pdf", "hello-contract".getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart("/api/employee-portal/workflows/wf_contract/files/upload")
                        .file(file)
                        .header("Authorization", "Bearer tok-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fileRef").value("reachai-file://f1"));
    }
}
