package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.PlatformAiApprovalService;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.mcp.application.port.McpPlatformExtendedModelSkillPort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformModelWritePort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformModelCatalogPort;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class McpPlatformExtendedModelSkillServiceTest {

    private static final String UUID_1 = "00000000-0000-0000-0000-000000000001";
    private static final String UUID_2 = "00000000-0000-0000-0000-000000000002";
    private static final String UUID_3 = "00000000-0000-0000-0000-000000000003";
    private static final String UUID_4 = "00000000-0000-0000-0000-000000000004";
    private static final String UUID_5 = "00000000-0000-0000-0000-000000000005";
    private static final String UUID_6 = "00000000-0000-0000-0000-000000000006";

    private final McpPlatformExtendedModelSkillPort port = mock(McpPlatformExtendedModelSkillPort.class);
    private final McpPlatformModelCatalogPort catalog = mock(McpPlatformModelCatalogPort.class);
    private final McpPlatformModelWritePort models = mock(McpPlatformModelWritePort.class);
    private final PlatformAiApprovalService approvals = mock(PlatformAiApprovalService.class);
    private final McpPlatformExtendedModelSkillService service =
            new McpPlatformExtendedModelSkillService(port,
                    new McpPlatformModelChangeService(catalog, models, approvals, new ObjectMapper()),
                    models, approvals, new ObjectMapper());

    private final ConnectionIdentity projectActor = identity(
            List.of(PlatformPermissions.KNOWLEDGE_READ,
                    PlatformPermissions.SKILL_READ,
                    PlatformPermissions.SKILL_IMPORT,
                    PlatformPermissions.SKILL_REVIEW,
                    PlatformPermissions.SKILL_PUBLISH,
                    PlatformPermissions.MODEL_READ,
                    PlatformPermissions.MODEL_MANAGE),
            List.of(new PlatformPermissionGrant(PlatformPermissions.KNOWLEDGE_READ, "PROJECT", "orders"),
                    new PlatformPermissionGrant(PlatformPermissions.SKILL_READ, "PROJECT", "orders"),
                    new PlatformPermissionGrant(PlatformPermissions.SKILL_IMPORT, "PROJECT", "orders"),
                    new PlatformPermissionGrant(PlatformPermissions.SKILL_REVIEW, "PROJECT", "orders"),
                    new PlatformPermissionGrant(PlatformPermissions.SKILL_PUBLISH, "PROJECT", "orders"),
                    new PlatformPermissionGrant(PlatformPermissions.MODEL_READ, "PROJECT", "orders"),
                    new PlatformPermissionGrant(PlatformPermissions.MODEL_MANAGE, "PROJECT", "orders")));

    private final ConnectionIdentity globalActor = identity(
            List.of(PlatformPermissions.SKILL_READ,
                    PlatformPermissions.SKILL_IMPORT,
                    PlatformPermissions.MODEL_READ,
                    PlatformPermissions.MODEL_MANAGE),
            List.of(new PlatformPermissionGrant(PlatformPermissions.SKILL_IMPORT, "GLOBAL", "*"),
                    new PlatformPermissionGrant(PlatformPermissions.MODEL_READ, "GLOBAL", "*"),
                    new PlatformPermissionGrant(PlatformPermissions.MODEL_MANAGE, "GLOBAL", "*")));

    @Test
    void readOnlyToolsDispatchExternalProvidersAndSkillAgentBindings() {
        assertEquals(15, McpPlatformExtendedModelSkillTools.TOOLS.size());
        assertTrue(McpPlatformExtendedModelSkillTools.supports("reachai_knowledge_external_providers"));
        assertTrue(McpPlatformExtendedModelSkillTools.supports("reachai_skill_agent_bindings"));
        assertFalse(McpPlatformExtendedModelSkillTools.supports("reachai_unknown_tool"));

        doReturn(ResponseEntity.ok(List.of(Map.of("provider", "DIFY", "displayName", "Dify 外部知识库"))))
                .when(port).listExternalKnowledgeProviders(projectActor.session());
        ResponseEntity<?> providers = McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_knowledge_external_providers", Map.of());
        assertEquals(200, providers.getStatusCode().value());

        doReturn(ResponseEntity.ok(List.of(Map.of("agentId", "ag-orders", "projectCode", "orders", "enabled", true))))
                .when(port).listSkillAgentBindings(projectActor.session(), 10L);
        ResponseEntity<?> bindings = McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_skill_agent_bindings", Map.of("skillId", 10));
        assertEquals(200, bindings.getStatusCode().value());

        assertEquals(400, service.skillAgentBindings(projectActor, 0L).getStatusCode().value());
        assertThrows(McpDomainException.class, () ->
                McpPlatformExtendedModelSkillTools.dispatch(service, projectActor, "reachai_unknown_tool", Map.of()));
    }

    @Test
    void skillMetadataUpdateFreezesSnapshotRejectsDriftAndExecutesOnce() {
        doReturn(ResponseEntity.ok(skillDetail(10L, "订单助手技能", "旧简介", false, true)))
                .when(port).getSkillDetail(projectActor.session(), 10L);
        assertEquals(403, McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_skill_request_metadata_update",
                Map.of("skillId", 10, "displayName", "新名称", "invocationId", UUID_1)).getStatusCode().value());

        doReturn(ResponseEntity.ok(skillDetail(10L, "订单助手技能", "旧简介", true, true)))
                .when(port).getSkillDetail(projectActor.session(), 10L);
        McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_skill_request_metadata_update",
                Map.of("skillId", 10, "displayName", "订单履约技能", "description", "更新后的简介", "invocationId", UUID_1));

        Map<String, Object> frozen = captureApproval(projectActor,
                PlatformAiApprovalService.SKILL_VERSION_GOVERNANCE, "SKILL:10:METADATA");
        stubClaim(projectActor, "apr-meta",
                PlatformAiApprovalService.SKILL_VERSION_GOVERNANCE, "SKILL:10:METADATA", frozen);

        // Concurrent metadata drift -> 409 conflict without invoking updateSkillMetadata
        doReturn(ResponseEntity.ok(skillDetail(10L, "他人改过的名称", "旧简介", true, true)))
                .when(port).getSkillDetail(projectActor.session(), 10L);
        ResponseEntity<?> drifted = McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_skill_execute_approved_metadata_update",
                Map.of("approvalId", "apr-meta"));
        assertEquals(409, drifted.getStatusCode().value());
        verify(approvals).finish(projectActor, "apr-meta", "FAILED", "PLATFORM_APPROVAL_PRE_DISPATCH_FAILED");
        verify(port, never()).updateSkillMetadata(any(), anyLong(), any(), any());

        // Unchanged snapshot -> executes once and finishes SUCCEEDED
        doReturn(ResponseEntity.ok(skillDetail(10L, "订单助手技能", "旧简介", true, true)))
                .when(port).getSkillDetail(projectActor.session(), 10L);
        doReturn(ResponseEntity.ok(Map.of("id", 10L, "displayName", "订单履约技能", "description", "更新后的简介")))
                .when(port).updateSkillMetadata(projectActor.session(), 10L, "订单履约技能", "更新后的简介");
        ResponseEntity<?> ok = McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_skill_execute_approved_metadata_update",
                Map.of("approvalId", "apr-meta"));
        assertEquals(200, ok.getStatusCode().value());
        verify(approvals).finish(projectActor, "apr-meta", "SUCCEEDED", null);
    }

    @Test
    void skillAuthorEnforcesScopeFreezesContentDigestAndHandlesDriftAndUnknownBoundary() {
        // Reserved reachai publisher and unauthorized project scope are rejected before prepare
        assertEquals(403, service.requestSkillAuthor(projectActor, "reachai", "order-triage", "订单分流",
                "说明", "PRIVATE", null, "1.0.0", "# Triage\n", false, UUID_2).getStatusCode().value());
        assertEquals(403, service.requestSkillAuthor(projectActor, null, "order-triage", "订单分流",
                "说明", "PROJECT", "finance", "1.0.0", "# Triage\n", false, UUID_2).getStatusCode().value());
        assertEquals(403, service.requestSkillAuthor(projectActor, null, "order-triage", "订单分流",
                "说明", "PUBLIC", null, "1.0.0", "# Triage\n", false, UUID_2).getStatusCode().value());

        String longMarkdown = "# 订单异常分流标准流程\n\n" + "步骤说明与核验规则。".repeat(40);
        doReturn(ResponseEntity.ok(List.of())).when(port).listSkills(projectActor.session(), "order-triage");
        McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_skill_request_author",
                Map.of("name", "order-triage",
                        "displayName", "订单异常分流",
                        "description", "自动梳理订单履约卡点",
                        "visibility", "PROJECT",
                        "projectCode", "orders",
                        "version", "1.0.0",
                        "skillMd", longMarkdown,
                        "publishImmediately", true,
                        "invocationId", UUID_2));

        Map<String, Object> frozen = captureApproval(projectActor,
                PlatformAiApprovalService.SKILL_VERSION_GOVERNANCE, "SKILL:AUTHOR:orders:order-triage");
        @SuppressWarnings("unchecked")
        Map<String, Object> cmd = (Map<String, Object>) frozen.get("command");
        assertEquals(McpPlatformExtendedModelSkillService.sha256Hex(longMarkdown), cmd.get("skillMdSha256"));

        stubClaim(projectActor, "apr-author",
                PlatformAiApprovalService.SKILL_VERSION_GOVERNANCE, "SKILL:AUTHOR:orders:order-triage", frozen);

        // Concurrent creation of same skill during approval -> 409 conflict
        doReturn(ResponseEntity.ok(List.of(Map.of(
                "id", 99L, "publisher", "orders", "name", "order-triage",
                "visibility", "PROJECT", "projectCode", "orders",
                "latestVersion", "1.0.0", "versionCount", 1))))
                .when(port).listSkills(projectActor.session(), "order-triage");
        assertEquals(409, McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_skill_execute_approved_author",
                Map.of("approvalId", "apr-author")).getStatusCode().value());
        verify(port, never()).authorSkill(any(), any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean());

        // Restore clean baseline: 503 upstream becomes 202 UNKNOWN (never replayed)
        doReturn(ResponseEntity.ok(List.of())).when(port).listSkills(projectActor.session(), "order-triage");
        doReturn(ResponseEntity.status(503).build()).when(port).authorSkill(
                projectActor.session(), "orders", "order-triage", "订单异常分流", "自动梳理订单履约卡点",
                "PROJECT", "orders", "1.0.0", longMarkdown, true);
        ResponseEntity<?> unknown = McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_skill_execute_approved_author",
                Map.of("approvalId", "apr-author"));
        assertEquals(202, unknown.getStatusCode().value());
        verify(approvals).finish(projectActor, "apr-author", "UNKNOWN", "PLATFORM_APPROVAL_EXECUTION_UNKNOWN");

        // Confirmed 200 execution marks SUCCEEDED
        doReturn(ResponseEntity.ok(Map.of(
                "skill", Map.of("id", 55L, "name", "order-triage"),
                "version", Map.of("id", 101L, "version", "1.0.0", "status", "PUBLISHED"),
                "created", true)))
                .when(port).authorSkill(
                        projectActor.session(), "orders", "order-triage", "订单异常分流", "自动梳理订单履约卡点",
                        "PROJECT", "orders", "1.0.0", longMarkdown, true);
        assertEquals(200, McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_skill_execute_approved_author",
                Map.of("approvalId", "apr-author")).getStatusCode().value());
        verify(approvals).finish(projectActor, "apr-author", "SUCCEEDED", null);
    }

    @Test
    void skillVersionEditValidatesPathFreezesBaseVersionAndDetectsDrift() {
        assertEquals(400, service.requestSkillVersionEdit(projectActor, 10L, 21L, "../etc/passwd",
                "bad", null, null, false, UUID_3).getStatusCode().value());

        doReturn(ResponseEntity.ok(skillDetail(10L, "内置只读技能", "简介", true, false)))
                .when(port).getSkillDetail(projectActor.session(), 10L);
        assertEquals(403, service.requestSkillVersionEdit(projectActor, 10L, 21L, "SKILL.md",
                "# Updated\n", "1.0.1", "修订", false, UUID_3).getStatusCode().value());

        doReturn(ResponseEntity.ok(skillDetail(10L, "订单技能", "简介", true, true)))
                .when(port).getSkillDetail(projectActor.session(), 10L);
        doReturn(ResponseEntity.ok(Map.of("path", "SKILL.md", "sha256", "f".repeat(64))))
                .when(port).previewSkillFile(projectActor.session(), 10L, 21L, "SKILL.md");

        McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_skill_version_request_edit",
                Map.of("skillId", 10,
                        "versionId", 21,
                        "path", "skill.md",
                        "content", "# 订单技能 v1.0.1\n新增退货校验规则",
                        "version", "1.0.1",
                        "releaseNote", "补充退货规则",
                        "invocationId", UUID_3));

        Map<String, Object> frozen = captureApproval(projectActor,
                PlatformAiApprovalService.SKILL_VERSION_GOVERNANCE, "SKILL:10:EDIT:21");
        stubClaim(projectActor, "apr-edit",
                PlatformAiApprovalService.SKILL_VERSION_GOVERNANCE, "SKILL:10:EDIT:21", frozen);

        // File digest drift -> 409 conflict
        doReturn(ResponseEntity.ok(Map.of("path", "SKILL.md", "sha256", "e".repeat(64))))
                .when(port).previewSkillFile(projectActor.session(), 10L, 21L, "SKILL.md");
        assertEquals(409, McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_skill_version_execute_approved_edit",
                Map.of("approvalId", "apr-edit")).getStatusCode().value());
        verify(port, never()).editSkillVersionFile(any(), anyLong(), anyLong(), any(), any(), any(), any(), anyBoolean());

        // Restore matching base file digest -> executes once
        doReturn(ResponseEntity.ok(Map.of("path", "SKILL.md", "sha256", "f".repeat(64))))
                .when(port).previewSkillFile(projectActor.session(), 10L, 21L, "SKILL.md");
        doReturn(ResponseEntity.ok(Map.of(
                "skill", Map.of("id", 10L, "name", "orders-skill"),
                "version", Map.of("id", 22L, "version", "1.0.1", "status", "REVIEW_PENDING"),
                "created", false)))
                .when(port).editSkillVersionFile(projectActor.session(), 10L, 21L, "SKILL.md",
                        "# 订单技能 v1.0.1\n新增退货校验规则", "1.0.1", "补充退货规则", false);
        assertEquals(200, McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_skill_version_execute_approved_edit",
                Map.of("approvalId", "apr-edit")).getStatusCode().value());
        verify(approvals).finish(projectActor, "apr-edit", "SUCCEEDED", null);
    }

    @Test
    void modelPriceUpdateEnforcesProjectManageFreezesCurrentPriceAndRejectsDrift() {
        // Project actor cannot update price on a global model instance
        doReturn(ResponseEntity.ok(Map.of("data", modelInstance("m-global", null, "ACTIVE", null))))
                .when(catalog).get(projectActor.session(), "m-global");
        assertEquals(403, McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_model_price_request_update",
                Map.of("modelId", "m-global", "inputPricePerMillion", 2.5, "currency", "CNY", "invocationId", UUID_4))
                .getStatusCode().value());

        // Project actor can update price on orders model instance; negative price rejected with 400
        doReturn(ResponseEntity.ok(Map.of("data", modelInstance("m-orders", "orders", "ACTIVE", null))))
                .when(catalog).get(projectActor.session(), "m-orders");
        doReturn(ResponseEntity.ok(priceView("m-orders", "1.0000", "4.0000", "CNY", "2026-12-01T10:00:00")))
                .when(models).price("m-orders");
        assertEquals(400, service.requestModelPriceUpdate(projectActor, "m-orders",
                Map.of("inputPricePerMillion", -1), UUID_4).getStatusCode().value());

        McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_model_price_request_update",
                Map.of("modelId", "m-orders",
                        "inputPricePerMillion", 2.5,
                        "outputPricePerMillion", 8.0,
                        "currency", "USD",
                        "invocationId", UUID_4));

        Map<String, Object> frozen = captureApproval(projectActor,
                PlatformAiApprovalService.MODEL_INSTANCE_CHANGE, "MODEL_PRICE:m-orders");
        stubClaim(projectActor, "apr-price",
                PlatformAiApprovalService.MODEL_INSTANCE_CHANGE, "MODEL_PRICE:m-orders", frozen);

        // Concurrent price change -> 409 conflict
        doReturn(ResponseEntity.ok(priceView("m-orders", "3.0000", "4.0000", "CNY", "2026-12-01T10:05:00")))
                .when(models).price("m-orders");
        assertEquals(409, McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_model_price_execute_approved_update",
                Map.of("approvalId", "apr-price")).getStatusCode().value());
        verify(models, never()).updateModelPrice(any(), any());

        // Restore original price -> executes once and finishes SUCCEEDED
        doReturn(ResponseEntity.ok(priceView("m-orders", "1.0000", "4.0000", "CNY", "2026-12-01T10:00:00")))
                .when(models).price("m-orders");
        doReturn(ResponseEntity.ok(priceView("m-orders", "2.5000", "8.0000", "USD", "2026-12-01T10:10:00")))
                .when(models).updateModelPrice(eq("m-orders"), any());
        assertEquals(200, McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_model_price_execute_approved_update",
                Map.of("approvalId", "apr-price")).getStatusCode().value());
        verify(approvals).finish(projectActor, "apr-price", "SUCCEEDED", null);
    }

    @Test
    void connectionModelTestAndApprovedCreateValidateSourceScopeAndAccountRestrictions() {
        // Provider-account-backed or archived instances cannot spawn standalone connection models
        doReturn(ResponseEntity.ok(Map.of("data", modelInstance("m-acc", "orders", "ACTIVE", "acc-1"))))
                .when(catalog).get(projectActor.session(), "m-acc");
        assertEquals(400, service.requestModelConnectionCreate(
                projectActor, "m-acc", "嵌入模型", "EMBEDDING", "text-embedding-3-small", UUID_5)
                .getStatusCode().value());

        doReturn(ResponseEntity.ok(Map.of("data", modelInstance("m-arch", "orders", "ARCHIVED", null))))
                .when(catalog).get(projectActor.session(), "m-arch");
        assertEquals(400, McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_model_test_connection_model",
                Map.of("modelId", "m-arch", "modelType", "LLM", "modelName", "qwen-plus")).getStatusCode().value());

        // Trial probe on active standalone orders instance succeeds directly and masks any leaked secret
        doReturn(ResponseEntity.ok(Map.of("data", modelInstance("m-orders", "orders", "ACTIVE", null))))
                .when(catalog).get(projectActor.session(), "m-orders");
        doReturn(ResponseEntity.ok(Map.of("success", true, "latencyMs", 120, "apiKey", "sk-should-mask")))
                .when(models).testConnectionModel("m-orders", Map.of("modelType", "LLM", "modelName", "qwen-max"));
        ResponseEntity<?> probeOk = McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_model_test_connection_model",
                Map.of("modelId", "m-orders", "modelType", "LLM", "modelName", "qwen-max"));
        assertEquals(200, probeOk.getStatusCode().value());
        assertFalse(String.valueOf(probeOk.getBody()).contains("sk-should-mask"));

        // 503 upstream probe returns 202 UNKNOWN
        doReturn(ResponseEntity.status(503).build())
                .when(models).testConnectionModel("m-orders", Map.of("modelType", "LLM", "modelName", "qwen-turbo"));
        assertEquals(202, service.testConnectionModel(projectActor, "m-orders", "LLM", "qwen-turbo")
                .getStatusCode().value());

        // Approved connection-model creation
        McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_model_connection_request_create",
                Map.of("modelId", "m-orders",
                        "name", "订单向量模型",
                        "modelType", "EMBEDDING",
                        "modelName", "text-embedding-v3",
                        "invocationId", UUID_5));

        Map<String, Object> frozen = captureApproval(projectActor,
                PlatformAiApprovalService.MODEL_INSTANCE_CHANGE, "MODEL_CONNECTION:m-orders");
        stubClaim(projectActor, "apr-conn",
                PlatformAiApprovalService.MODEL_INSTANCE_CHANGE, "MODEL_CONNECTION:m-orders", frozen);

        // Source archived during review -> 409/400 pre-dispatch failure
        doReturn(ResponseEntity.ok(Map.of("data", modelInstance("m-orders", "orders", "ARCHIVED", null))))
                .when(catalog).get(projectActor.session(), "m-orders");
        assertEquals(400, McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_model_connection_execute_approved_create",
                Map.of("approvalId", "apr-conn")).getStatusCode().value());
        verify(models, never()).createConnectionModel(any(), any());

        // Restore source -> executes once and masks returned connection
        doReturn(ResponseEntity.ok(Map.of("data", modelInstance("m-orders", "orders", "ACTIVE", null))))
                .when(catalog).get(projectActor.session(), "m-orders");
        doReturn(ResponseEntity.ok(Map.of("id", "m-orders-emb", "name", "订单向量模型",
                "connection", Map.of("baseUrl", "https://dashscope.example/v1", "apiKey", "sk-secret-copy"))))
                .when(models).createConnectionModel("m-orders",
                        Map.of("name", "订单向量模型", "modelType", "EMBEDDING", "modelName", "text-embedding-v3"));
        ResponseEntity<?> created = McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_model_connection_execute_approved_create",
                Map.of("approvalId", "apr-conn"));
        assertEquals(200, created.getStatusCode().value());
        assertFalse(String.valueOf(created.getBody()).contains("sk-secret-copy"));
        verify(approvals).finish(projectActor, "apr-conn", "SUCCEEDED", null);
    }

    @Test
    void modelFromTemplateFreezesOnlySaltedSecretFingerprintAndVerifiesSecretOnExecute() {
        doReturn(ResponseEntity.ok(templateView("tpl-openai", true)))
                .when(models).template("tpl-openai");

        // Project actor cannot create a global model from template (projectCode omitted)
        assertEquals(403, McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_model_template_request_create",
                Map.of("templateId", "tpl-openai",
                        "fields", Map.of("name", "全局模型"),
                        "invocationId", UUID_6)).getStatusCode().value());

        // Masked placeholder "******" is rejected on fresh template creation
        assertEquals(400, McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_model_template_request_create",
                Map.of("templateId", "tpl-openai",
                        "fields", Map.of("name", "订单 GPT", "projectCode", "orders",
                                "connection", Map.of("apiKey", "******")),
                        "invocationId", UUID_6)).getStatusCode().value());

        // Valid request with live apiKey -> plaintext MUST NOT enter frozen approval payload!
        String rawSecret = "sk-live-template-secret-999";
        McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_model_template_request_create",
                Map.of("templateId", "tpl-openai",
                        "fields", Map.of(
                                "name", "订单 GPT-4o",
                                "projectCode", "orders",
                                "connection", Map.of("baseUrl", "https://api.openai.com/v1", "apiKey", rawSecret),
                                "status", "ACTIVE"),
                        "invocationId", UUID_6));

        Map<String, Object> frozen = captureApproval(projectActor,
                PlatformAiApprovalService.MODEL_INSTANCE_CHANGE, "MODEL_TEMPLATE:tpl-openai");
        assertFalse(frozen.toString().contains(rawSecret), "Plaintext apiKey must never be stored in approval payload");
        @SuppressWarnings("unchecked")
        Map<String, Object> after = (Map<String, Object>) frozen.get("after");
        @SuppressWarnings("unchecked")
        Map<String, Object> frozenConn = (Map<String, Object>) after.get("connection");
        @SuppressWarnings("unchecked")
        Map<String, Object> fingerprint = (Map<String, Object>) frozenConn.get("apiKey");
        assertNotNull(fingerprint.get("secretSalt"));
        assertTrue(String.valueOf(fingerprint.get("secretSha256")).matches("[0-9a-f]{64}"));

        stubClaim(projectActor, "apr-tpl",
                PlatformAiApprovalService.MODEL_INSTANCE_CHANGE, "MODEL_TEMPLATE:tpl-openai", frozen);

        // Wrong or missing secret on execute is rejected with 400 and never calls createModelFromTemplate
        assertEquals(400, McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_model_template_execute_approved_create",
                Map.of("approvalId", "apr-tpl", "secrets", Map.of("apiKey", "sk-wrong-secret")))
                .getStatusCode().value());
        assertEquals(400, McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_model_template_execute_approved_create",
                Map.of("approvalId", "apr-tpl"))
                .getStatusCode().value());
        verify(models, never()).createModelFromTemplate(any(), any());

        // Owner 4xx rejection finishes FAILED with PLATFORM_APPROVAL_MODEL_REJECTED
        doReturn(ResponseEntity.badRequest().build()).when(models).createModelFromTemplate(eq("tpl-openai"), any());
        assertEquals(400, McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_model_template_execute_approved_create",
                Map.of("approvalId", "apr-tpl", "secrets", Map.of("apiKey", rawSecret)))
                .getStatusCode().value());
        verify(approvals).finish(projectActor, "apr-tpl", "FAILED", "PLATFORM_APPROVAL_MODEL_REJECTED");

        // Matching secret -> passes real apiKey to downstream port, masks response, finishes SUCCEEDED
        doReturn(ResponseEntity.ok(Map.of(
                "id", "m-tpl-1",
                "name", "订单 GPT-4o",
                "projectCode", "orders",
                "connection", Map.of("baseUrl", "https://api.openai.com/v1", "apiKey", rawSecret))))
                .when(models).createModelFromTemplate(eq("tpl-openai"), any());

        ResponseEntity<?> done = McpPlatformExtendedModelSkillTools.dispatch(
                service, projectActor, "reachai_model_template_execute_approved_create",
                Map.of("approvalId", "apr-tpl", "secrets", Map.of("apiKey", rawSecret)));
        assertEquals(200, done.getStatusCode().value());
        assertFalse(String.valueOf(done.getBody()).contains(rawSecret), "Response must mask apiKey");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> sentBody = ArgumentCaptor.forClass(Map.class);
        verify(models, org.mockito.Mockito.times(2)).createModelFromTemplate(eq("tpl-openai"), sentBody.capture());
        assertEquals(Map.of("baseUrl", "https://api.openai.com/v1", "apiKey", rawSecret),
                sentBody.getValue().get("connection"));
        verify(approvals).finish(projectActor, "apr-tpl", "SUCCEEDED", null);

        // Global actor can create global template instance without connection secrets
        McpPlatformExtendedModelSkillTools.dispatch(
                service, globalActor, "reachai_model_template_request_create",
                Map.of("templateId", "tpl-openai",
                        "fields", Map.of("name", "平台默认 GPT"),
                        "invocationId", UUID_1));
        verify(approvals).prepare(eq(globalActor), eq(PlatformAiApprovalService.MODEL_INSTANCE_CHANGE),
                eq("MODEL_TEMPLATE:tpl-openai"), any());
    }

    // =========================================================================
    // Test Fixtures
    // =========================================================================

    private Map<String, Object> captureApproval(ConnectionIdentity actor, String action, String subject) {
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(approvals).prepare(eq(actor), eq(action), eq(subject), captor.capture());
        return captor.getValue();
    }

    private void stubClaim(ConnectionIdentity actor,
                           String approvalId,
                           String action,
                           String subject,
                           Map<String, Object> frozen) {
        when(approvals.claim(actor, approvalId, action))
                .thenReturn(new PlatformAiApprovalService.Claim(approvalId, action, subject, frozen));
    }

    private static ConnectionIdentity identity(List<String> permissions, List<PlatformPermissionGrant> grants) {
        return new ConnectionIdentity(
                27L,
                "CODEX",
                new PlatformAuthenticatedSession(
                        new PlatformPrincipal(42L, "dev_orders", "订单研发"),
                        "sess-1",
                        null,
                        List.of(),
                        permissions,
                        grants));
    }

    private static Map<String, Object> skillDetail(long id,
                                                   String displayName,
                                                   String description,
                                                   boolean canEdit,
                                                   boolean canAuthor) {
        Map<String, Object> skill = new LinkedHashMap<>();
        skill.put("id", id);
        skill.put("publisher", "orders");
        skill.put("name", "orders-skill");
        skill.put("displayName", displayName);
        skill.put("description", description);
        skill.put("visibility", "PROJECT");
        skill.put("projectCode", "orders");
        skill.put("status", "ACTIVE");
        skill.put("defaultVersionId", 21L);
        skill.put("latestVersionId", 21L);
        skill.put("versionCount", 1L);
        skill.put("updatedAt", "2026-12-01T09:00:00");

        Map<String, Object> version = new LinkedHashMap<>();
        version.put("id", 21L);
        version.put("version", "1.0.0");
        version.put("status", "PUBLISHED");
        version.put("sourceSha256", "a".repeat(64));
        version.put("contentTreeSha256", "b".repeat(64));
        version.put("hasScripts", false);

        Map<String, Object> actions = Map.of(
                "canReview", true,
                "canPublish", true,
                "canBind", true,
                "canEdit", canEdit,
                "canAuthor", canAuthor);
        return Map.of("skill", skill, "versions", List.of(version), "actions", actions);
    }

    private static Map<String, Object> modelInstance(String id,
                                                     String projectCode,
                                                     String status,
                                                     String providerAccountId) {
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("id", id);
        model.put("name", "订单主模型");
        model.put("provider", "aliyun-bailian");
        model.put("modelType", "LLM");
        model.put("modelName", "qwen-plus");
        model.put("protocol", "OPENAI_COMPATIBLE");
        model.put("projectCode", projectCode);
        model.put("providerAccountId", providerAccountId);
        model.put("connection", Map.of("baseUrl", "https://dashscope.example/v1", "apiKey", "******"));
        model.put("defaultOptions", Map.of());
        model.put("paramsSchema", List.of());
        model.put("status", status);
        model.put("remark", "主对话模型");
        model.put("updatedAt", "2026-12-01T08:00:00");
        return model;
    }

    private static Map<String, Object> priceView(String modelId,
                                                 String inputPrice,
                                                 String outputPrice,
                                                 String currency,
                                                 String updatedAt) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("modelInstanceId", modelId);
        view.put("name", "订单主模型");
        view.put("modelName", "qwen-plus");
        view.put("provider", "aliyun-bailian");
        view.put("modelType", "LLM");
        view.put("status", "ACTIVE");
        view.put("inputPricePerMillion", new BigDecimal(inputPrice));
        view.put("outputPricePerMillion", new BigDecimal(outputPrice));
        view.put("currency", currency);
        view.put("updatedAt", updatedAt);
        return view;
    }

    private static Map<String, Object> templateView(String id, boolean enabled) {
        Map<String, Object> tpl = new LinkedHashMap<>();
        tpl.put("id", id);
        tpl.put("name", "OpenAI GPT-4o");
        tpl.put("provider", "openai");
        tpl.put("modelType", "LLM");
        tpl.put("modelName", "gpt-4o");
        tpl.put("protocol", "OPENAI_COMPATIBLE");
        tpl.put("enabled", enabled);
        tpl.put("connectionDefaults", Map.of("baseUrl", "https://api.openai.com/v1"));
        return tpl;
    }
}
