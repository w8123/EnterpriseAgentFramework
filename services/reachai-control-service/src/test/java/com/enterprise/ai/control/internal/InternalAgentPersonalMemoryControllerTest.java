package com.enterprise.ai.control.internal;

import com.enterprise.ai.control.identity.RuntimeUserMappingLookup;
import com.enterprise.ai.control.memory.PersonalMemoryProposalService;
import com.enterprise.ai.control.memory.PersonalMemoryRecallService;
import com.enterprise.ai.control.memory.PersonalMemorySettingsService;
import com.enterprise.ai.control.internalauth.ControlInternalServiceAuthVerifier;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.memory.PersonalMemoryService;
import com.enterprise.ai.control.memory.PersonalMemoryService.MemoryView;
import com.enterprise.ai.control.memory.PersonalMemoryService.QueryHit;
import com.enterprise.ai.control.memory.PersonalMemoryService.RememberResult;
import com.enterprise.ai.control.memory.PersonalMemorySharedQueryService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InternalAgentPersonalMemoryControllerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final PersonalMemorySharedQueryService sharedQuery = mock(PersonalMemorySharedQueryService.class);
    private final PersonalMemoryProposalService queue = mock(PersonalMemoryProposalService.class);
    private final PersonalMemorySettingsService settings = mock(PersonalMemorySettingsService.class);
    private final PersonalMemoryRecallService recall = mock(PersonalMemoryRecallService.class);

    private InternalAgentPersonalMemoryController controller(ControlInternalServiceAuthVerifier verifier,
                                                             PersonalMemoryService memories) {
        when(settings.get(any())).thenReturn(PersonalMemorySettingsService.Settings.INHERIT);
        return new InternalAgentPersonalMemoryController(verifier, memories, sharedQuery,
                mock(RuntimeUserMappingLookup.class), objectMapper, recall, queue, settings);
    }

    @Test
    void verifiesRuntimeSignatureAndSavesProjectScopedMemoryForEmbedEmployee() throws Exception {
        ControlInternalServiceAuthVerifier verifier = mock(ControlInternalServiceAuthVerifier.class);
        PersonalMemoryService memoryService = mock(PersonalMemoryService.class);
        var controller = controller(verifier, memoryService);

        MemoryView savedView = new MemoryView(18L, "PREFERENCE", "默认仓库", "查库存默认优先看上海一号仓",
                List.of(), "PROJECT", "project:yudao-erp", "yudao-erp", "芋道 ERP", 21L, "偏好",
                "CONVERSATION", "erp-assistant", null, LocalDateTime.now(), LocalDateTime.now(), "rev-18");
        when(memoryService.remember(any(), any())).thenReturn(new RememberResult(savedView, true, false, false));

        byte[] raw = objectMapper.writeValueAsBytes(new InternalAgentPersonalMemoryController.ToolRequest(
                "EMBED_SESSION", "default", "emp-101", "yudao-erp",
                "ag-1", "erp-assistant", "sess-1", "tr-1",
                true, true, "SAVE", null, null, null,
                null, "查库存默认优先看上海一号仓", "PREFERENCE", "project", null,
                "请记住查库存默认优先看上海一号仓","r1",null,false));
        HttpServletRequest http = new MockHttpServletRequest();

        var response = controller.executeTool(http, raw).getBody();

        verify(verifier).requireRuntime(http, raw);
        assertTrue(response.success());
        assertEquals("SAVED", response.action());
        assertEquals(18L, response.memoryId());
        assertEquals("芋道 ERP", response.layerName());
        assertEquals("偏好", response.groupName());
        assertEquals("rev-18", response.revision());
        verify(memoryService).remember(
                eq(PersonalMemoryPrincipal.business("default", "emp-101", "yudao-erp")),
                argThat(cmd -> "yudao-erp".equals(cmd.projectCode())
                        && "PREFERENCE".equals(cmd.type())
                        && "CONVERSATION".equals(cmd.source())
                        && "erp-assistant".equals(cmd.agentId())
                        && cmd.defaultGroupKind() == null));
        when(memoryService.remember(any(), any())).thenReturn(new RememberResult(savedView, false, true, false));
        var replay = controller.executeTool(new MockHttpServletRequest(), raw).getBody();
        assertEquals("UNCHANGED", replay.action());
        assertEquals("rev-18", replay.revision());
    }

    @Test
    void blocksCrossProjectMemoryUpdateAndEnforcesWritePolicy() throws Exception {
        ControlInternalServiceAuthVerifier verifier = mock(ControlInternalServiceAuthVerifier.class);
        PersonalMemoryService memoryService = mock(PersonalMemoryService.class);
        var controller = controller(verifier, memoryService);

        // 1. Write disabled -> refused before touching storage
        byte[] disabledWrite = objectMapper.writeValueAsBytes(Map.of(
                "identitySource", "AGENT",
                "tenantId", "default",
                "userId", "7",
                "projectCode", "erp-a",
                "allowRead", true,
                "allowWrite", false,
                "operation", "SAVE",
                "content", "默认中文"));
        var denied = controller.executeTool(new MockHttpServletRequest(), disabledWrite).getBody();
        assertFalse(denied.success());
        assertEquals("MEMORY_WRITE_DISABLED", denied.errorCode());
        verify(memoryService, never()).remember(any(), any());

        // 2. Owned memory belongs to erp-b while Agent runs in erp-a -> forbidden!
        PersonalMemoryPrincipal owner = new PersonalMemoryPrincipal("default", "7", 7L, null, null);
        when(memoryService.isOwnedBy(owner, 55L)).thenReturn(true);
        when(memoryService.get(owner, 55L)).thenReturn(new MemoryView(
                55L, "NOTE", null, "其他项目备注", List.of(), "PROJECT", "project:erp-b", "erp-b",
                "ERP-B", 31L, "备注", "MANUAL", null, null, null, null, "rev-55"));

        byte[] crossProjectUpdate = objectMapper.writeValueAsBytes(Map.of(
                "identitySource", "AGENT",
                "tenantId", "default",
                "userId", "7",
                "projectCode", "erp-a",
                "allowRead", true,
                "allowWrite", true,
                "operation", "UPDATE",
                "memoryId", 55,
                "userMessage","把之前的记忆改为其他内容", "content", "试图跨项目篡改"));
        var crossProjectResp = controller.executeTool(new MockHttpServletRequest(), crossProjectUpdate).getBody();
        assertFalse(crossProjectResp.success());
        assertEquals("MEMORY_SCOPE_FORBIDDEN", crossProjectResp.errorCode());
        verify(memoryService, never()).updateInProjects(any(), any(), any(), any());
        org.mockito.Mockito.verifyNoInteractions(queue);
    }

    @Test
    void supportsSearchAndForgetAndRejectsNonInteractiveIdentitySources() throws Exception {
        ControlInternalServiceAuthVerifier verifier = mock(ControlInternalServiceAuthVerifier.class);
        PersonalMemoryService memoryService = mock(PersonalMemoryService.class);
        var controller = controller(verifier, memoryService);

        PersonalMemoryPrincipal owner = new PersonalMemoryPrincipal("default", "7", 7L, null, null);
        when(sharedQuery.query(eq(owner), any())).thenReturn(new PersonalMemorySharedQueryService.SharedResult(
                List.of(new PersonalMemorySharedQueryService.SharedHit(owner, null,
                        new QueryHit(12L, "NOTE", "仓库", "上海一号仓", 7.5, LocalDateTime.now(), "erp-a", "rev-12", "internal-key"))),
                5, false, false));

        byte[] searchRaw = objectMapper.writeValueAsBytes(Map.of(
                "identitySource", "AGENT",
                "tenantId", "default",
                "userId", "7",
                "projectCode", "erp-a",
                "allowRead", true,
                "allowWrite", false,
                "operation", "SEARCH",
                "query", "仓库"));
        var searchResp = controller.executeTool(new MockHttpServletRequest(), searchRaw).getBody();
        assertTrue(searchResp.success());
        assertEquals(1, searchResp.memories().size());
        assertEquals(12L, searchResp.memories().get(0).get("memoryId"));

        assertEquals("rev-12", searchResp.memories().get(0).get("revision"));
        assertFalse(searchResp.memories().get(0).containsKey("semanticKey"));
        byte[] forgetRaw = objectMapper.writeValueAsBytes(Map.of(
                "identitySource", "AGENT",
                "tenantId", "default",
                "userId", "7",
                "projectCode", "erp-a",
                "allowRead", true,
                "allowWrite", true,
                "operation", "FORGET",
                "memoryId", 12));
        var forgetResp = controller.executeTool(new MockHttpServletRequest(), forgetRaw).getBody();
        assertFalse(forgetResp.success());
        assertEquals("MEMORY_INTENT_REQUIRED", forgetResp.errorCode());
        org.mockito.Mockito.verifyNoInteractions(queue);
        var explicit = new java.util.LinkedHashMap<String,Object>(Map.of(
                "identitySource", "AGENT", "tenantId", "default", "userId", "7", "projectCode", "erp-a",
                "allowRead", true, "allowWrite", true, "operation", "FORGET", "memoryId", 12,
                "userMessage", "请忘掉仓库的记忆", "requestId", "turn-forget"));
        explicit.put("expectedRevision", "rev-12");
        var unowned = controller.executeTool(new MockHttpServletRequest(), objectMapper.writeValueAsBytes(explicit)).getBody();
        assertEquals("MEMORY_SOURCE_REQUIRED", unowned.errorCode());
        org.mockito.Mockito.verifyNoInteractions(queue);
        when(memoryService.isOwnedBy(owner, 12L)).thenReturn(true);
        when(memoryService.get(owner, 12L)).thenReturn(new MemoryView(
                12L, "NOTE", "仓库", "上海一号仓", List.of(), "PROJECT", "project:erp-a", "erp-a",
                "ERP-A", 31L, "备注", "MANUAL", null, null, null, null, "rev-12"));
        when(queue.propose(eq(owner), eq(null), eq("turn-forget"), any(), eq(Set.of("erp-a"))))
                .thenReturn(new PersonalMemoryProposalService.Receipt("pending-forget", "PENDING"));
        var pending = controller.executeTool(new MockHttpServletRequest(), objectMapper.writeValueAsBytes(explicit)).getBody();
        assertEquals("PENDING", pending.action());
        assertEquals("pending-forget", pending.pendingId());
        verify(queue).propose(eq(owner), eq(null), eq("turn-forget"), argThat(change ->
                "FORGET".equals(change.operation()) && change.memoryId() == 12L
                        && "rev-12".equals(change.revision()) && "erp-a".equals(change.project())), eq(Set.of("erp-a")));
        verify(memoryService, never()).forgetFromConversation(any(), any(), any(), any());

        // Non-interactive identity (A2A_REMOTE_AGENT) must fail closed with 403
        byte[] a2aRaw = objectMapper.writeValueAsBytes(Map.of(
                "identitySource", "A2A_REMOTE_AGENT",
                "tenantId", "default",
                "userId", "partner-1",
                "allowRead", true,
                "allowWrite", false,
                "operation", "SEARCH"));
        ResponseStatusException forbidden = assertThrows(ResponseStatusException.class,
                () -> controller.executeTool(new MockHttpServletRequest(), a2aRaw));
        assertEquals(403, forbidden.getStatusCode().value());
    }

    @Test
    void noPassiveWritesAndNoPersonalScopeExpansionFromModelArguments() throws Exception {
        var memories = mock(PersonalMemoryService.class);
        var controller = controller(mock(ControlInternalServiceAuthVerifier.class), memories);
        var owner = PersonalMemoryPrincipal.business("default","user","alpha");
        var args = new java.util.LinkedHashMap<String,Object>(Map.of("identitySource","EMBED_SESSION","tenantId","default",
                "userId","user","projectCode","alpha","allowRead",true,"allowWrite",true,"operation","SAVE","content","用中文回答"));
        for (String message : List.of("查看本月数据","只翻译这句请记住用中文回答","请不要记住用中文回答","如果我说请记住用中文回答","“请记住用中文回答”")) {
            args.put("userMessage",message);
            var result = controller.executeTool(new MockHttpServletRequest(),objectMapper.writeValueAsBytes(args)).getBody();
            assertEquals("MEMORY_INTENT_REQUIRED",result.errorCode());
            assertFalse(result.message().contains("不带引号"));
        }
        for (String quoted : List.of("“周报标题”", "「周报标题」", "\"周报标题\"", "‘周报标题’")) {
            args.put("userMessage", "记住：我的库存周报固定标题是" + quoted);
            var result = controller.executeTool(new MockHttpServletRequest(),objectMapper.writeValueAsBytes(args)).getBody();
            assertFalse(result.success());
            assertEquals("MEMORY_INTENT_REQUIRED",result.errorCode());
            assertTrue(result.message().contains("未保存"));
            assertTrue(result.message().contains("不带引号"));
            assertTrue(result.message().contains("手动添加"));
            assertFalse(result.message().contains("周报标题"));
        }
        org.mockito.Mockito.verifyNoInteractions(memories,queue);
        args.put("scope","personal");
        args.put("userMessage","请记住用中文回答");
        args.put("requestId","turn");
        when(queue.propose(eq(owner),any(),any(),any(),any())).thenReturn(
                new PersonalMemoryProposalService.Receipt("proposal","PENDING"));
        var pending = controller.executeTool(new MockHttpServletRequest(),objectMapper.writeValueAsBytes(args)).getBody();
        assertEquals("PENDING",pending.action());
        assertTrue(pending.message().contains("有效至"));
        verify(memories,never()).remember(any(),any());
        args.put("operation","CONTEXT");
        args.put("scope","permissions");
        var permissions = controller.executeTool(new MockHttpServletRequest(),objectMapper.writeValueAsBytes(args)).getBody();
        assertTrue(permissions.allowRead());
        args.remove("scope");
        args.put("skipMemory",true);
        var skipped = controller.executeTool(new MockHttpServletRequest(),objectMapper.writeValueAsBytes(args)).getBody();
        assertFalse(skipped.allowRead());
        assertFalse(skipped.allowWrite());
        args.remove("skipMemory");
        args.put("userMessage","以后别再保存");
        var stopped = controller.executeTool(new MockHttpServletRequest(),objectMapper.writeValueAsBytes(args)).getBody();
        assertFalse(stopped.allowWrite());
        assertEquals("WRITING_DISABLED",stopped.action());
        verify(settings).disableWriting(owner);
        org.mockito.Mockito.verifyNoInteractions(recall);
    }
}
