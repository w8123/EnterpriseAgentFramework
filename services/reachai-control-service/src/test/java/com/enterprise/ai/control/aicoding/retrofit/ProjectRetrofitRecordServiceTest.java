package com.enterprise.ai.control.aicoding.retrofit;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.enterprise.ai.control.aicoding.retrofit.ProjectRetrofitRecordService.GovernancePatchCommand;
import com.enterprise.ai.control.aicoding.retrofit.ProjectRetrofitRecordService.ListQuery;
import com.enterprise.ai.control.aicoding.retrofit.ProjectRetrofitRecordService.UpsertCommand;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.identity.PlatformAiConnectionService;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionView;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.identity.PlatformUserEntity;
import com.enterprise.ai.control.mcp.application.port.McpPublicationRepository;
import com.enterprise.ai.control.mcp.domain.publication.McpPublication;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationRevision;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationStatus;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ProjectRetrofitRecordServiceTest {

    private final List<ProjectRetrofitRecordEntity> store = new ArrayList<>();
    private final AtomicLong idSeq = new AtomicLong(1);
    private ProjectRetrofitRecordMapper mapper;
    private CapabilityProjectOnboardingClient capabilityClient;
    private McpPublicationRepository mcpRepository;
    private PlatformAiConnectionService connectionService;
    private ProjectRetrofitRecordService service;

    @BeforeEach
    void setUp() {
        store.clear();
        mapper = mock(ProjectRetrofitRecordMapper.class);
        capabilityClient = mock(CapabilityProjectOnboardingClient.class);
        mcpRepository = mock(McpPublicationRepository.class);
        connectionService = mock(PlatformAiConnectionService.class);

        when(capabilityClient.getProjectByCode("newbee-mall")).thenReturn(Map.of(
                "projectId", 42L,
                "projectCode", "newbee-mall",
                "name", "新蜂商城演示",
                "sdkLanguage", "java"));
        when(capabilityClient.getReadinessFacts(42L)).thenReturn(Map.of(
                "online", true,
                "sdkLanguage", "java",
                "lastHeartbeatAt", "2026-12-08T17:20:00"));

        when(mapper.insert(any(ProjectRetrofitRecordEntity.class))).thenAnswer(inv -> {
            ProjectRetrofitRecordEntity row = inv.getArgument(0);
            row.setId(idSeq.getAndIncrement());
            store.add(copy(row));
            return 1;
        });
        when(mapper.updateById(any(ProjectRetrofitRecordEntity.class))).thenAnswer(inv -> {
            ProjectRetrofitRecordEntity updated = inv.getArgument(0);
            for (int i = 0; i < store.size(); i++) {
                if (Objects.equals(store.get(i).getId(), updated.getId())) {
                    store.set(i, copy(updated));
                    return 1;
                }
            }
            return 0;
        });
        when(mapper.selectList(any())).thenAnswer(inv -> store.stream().map(this::copy).toList());
        when(mapper.selectOne(any())).thenAnswer(inv -> {
            Wrapper<?> wrapper = inv.getArgument(0);
            String sql = wrapper == null || wrapper.getSqlSegment() == null ? "" : wrapper.getSqlSegment();
            Map<String, Object> params = wrapper instanceof com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?> aw
                    ? aw.getParamNameValuePairs() : Map.of();
            CollectionValues values = new CollectionValues(params.values());
            if (sql.contains("client_key_hash")) {
                return store.stream()
                        .filter(row -> values.contains(row.getClientKeyHash()))
                        .map(this::copy)
                        .findFirst()
                        .orElse(null);
            }
            return store.stream()
                    .filter(row -> values.contains(row.getRecordCode()) && values.contains(row.getProjectId()))
                    .map(this::copy)
                    .findFirst()
                    .orElse(null);
        });

        service = new ProjectRetrofitRecordService(mapper, capabilityClient, new ObjectMapper());
        service.setMcpPublicationRepository(mcpRepository);
        service.setConnectionService(connectionService);
    }

    @Test
    void keepsOwnerRiskProjectionSeparateFromReportedValues() {
        for (String owner : List.of("READ_ONLY", "NONE")) {
            assertEquals("READ", ProjectRetrofitRecordService.ownerSideEffect(owner));
            assertNull(ProjectRetrofitRecordContract.normalizeSideEffectValue(owner));
        }
        assertEquals("WRITE", ProjectRetrofitRecordService.ownerSideEffect("IDEMPOTENT_WRITE"));
        assertNull(ProjectRetrofitRecordContract.normalizeSideEffectValue("IDEMPOTENT_WRITE"));
        assertEquals("IRREVERSIBLE", ProjectRetrofitRecordService.ownerSideEffect("IRREVERSIBLE"));
        assertNull(ProjectRetrofitRecordService.ownerSideEffect("UNKNOWN"));
        assertFalse(ProjectRetrofitRecordContract.RELATED_ASSET_KINDS.contains("PAGE"));
    }

    @Test
    void extractsWorkBuddyProvenanceSupportsIdempotencyAndMultiTurnRevision() {
        ConnectionIdentity actor = identity(10L, "alice", 88L, "OTHER");
        when(connectionService.list(actor.session())).thenReturn(List.of(
                new ConnectionView(88L, "我的 WorkBuddy 研发连接", "OTHER", "rpi_12345678",
                        "ACTIVE", LocalDateTime.now(), LocalDateTime.now().plusDays(30), null, null, false)));
        when(capabilityClient.getBusinessMethodStates(eq(42L), anyList())).thenReturn(Map.of(
                "items", List.of(Map.of("name", "erpReceivablePage", "state", "PENDING_REVIEW",
                        "title", "查询应收款", "sideEffect", "READ"))));

        UpsertCommand createCmd = new UpsertCommand(
                "newbee-mall", null, null, "req-20261208-01", "WorkBuddy",
                "开放应收款查询能力", "让财务同事在助手里查客户应收款",
                "PLANNED", "SDK_DECLARATION",
                "优先在 Service 层补充只读能力声明，保留原有租户数据权限。",
                List.of(Map.of("name", "erpReceivablePage", "title", "查询应收款", "sideEffect", "READ",
                        "businessIdentityRequired", true, "symbol", "ErpReceivableServiceImpl#page")),
                List.of(Map.of("target", "ErpReceivableServiceImpl#deleteBatch", "title", "批量删除应收单",
                        "reason", "物理删除不可恢复，不向 AI 开放")),
                List.of(), List.of(), "feat/ai-receivable", null, List.of(), false);

        Map<String, Object> first = service.upsertFromMcp(actor, createCmd);
        String recordCode = String.valueOf(first.get("recordCode"));
        assertTrue(recordCode.startsWith("rf_"));
        assertEquals(1, first.get("revision"));
        assertEquals(Boolean.TRUE, first.get("created"));
        assertEquals(Boolean.FALSE, first.get("idempotentReplay"));

        @SuppressWarnings("unchecked")
        Map<String, Object> recordView = (Map<String, Object>) first.get("record");
        assertEquals("WORKBUDDY", recordView.get("toolKind"));
        assertEquals("我的 WorkBuddy 研发连接", recordView.get("toolLabel"));
        assertEquals("PLAN_ONLY", recordView.get("deliveryStatus"));

        // Idempotent replay with same clientRecordKey does not create a duplicate row
        Map<String, Object> replay = service.upsertFromMcp(actor, createCmd);
        assertEquals(recordCode, replay.get("recordCode"));
        assertEquals(Boolean.TRUE, replay.get("idempotentReplay"));
        assertEquals(1, store.size());

        // Upgrade same record from PLANNED to IMPLEMENTED in next turn
        UpsertCommand implementCmd = new UpsertCommand(
                "newbee-mall", recordCode, 1, null, "WorkBuddy",
                "开放应收款查询与退货单创建", "让财务和销售在助手里查应收款并建退货单",
                "IMPLEMENTED", "SDK_DECLARATION",
                "已完成 Service 层 @ReachCapability 声明与单测。",
                List.of(
                        Map.of("name", "erpReceivablePage", "title", "查询应收款", "sideEffect", "READ"),
                        Map.of("name", "erpSaleReturnCreate", "title", "新建销售退货单", "sideEffect", "WRITE")),
                List.of(), List.of(),
                List.of("src/main/java/ErpReceivableServiceImpl.java", "src/main/java/ErpSaleReturnServiceImpl.java"),
                "feat/ai-receivable", "a1b2c3d",
                List.of(Map.of("name", "ERP 单测", "status", "PASS", "command", "mvn test")),
                false);

        when(capabilityClient.getBusinessMethodStates(eq(42L), anyList())).thenReturn(Map.of(
                "items", List.of(
                        Map.of("name", "erpReceivablePage", "state", "ACCEPTED", "sideEffect", "READ"),
                        Map.of("name", "erpSaleReturnCreate", "state", "PENDING_REVIEW", "sideEffect", "WRITE"))));

        Map<String, Object> updated = service.upsertFromMcp(actor, implementCmd);
        assertEquals(2, updated.get("revision"));
        @SuppressWarnings("unchecked")
        Map<String, Object> updatedRecord = (Map<String, Object>) updated.get("record");
        assertEquals("PENDING_REVIEW", updatedRecord.get("deliveryStatus"));

        // Another user cannot overwrite Alice's record
        ConnectionIdentity bob = identity(11L, "bob", 89L, "CODEX");
        ResponseStatusException forbidden = assertThrows(ResponseStatusException.class,
                () -> service.upsertFromMcp(bob, implementCmd));
        assertEquals(403, forbidden.getStatusCode().value());
    }

    @Test
    void detectsSideEffectRiskDowngradeAndTracksLiveMcpPublication() {
        ConnectionIdentity actor = identity(10L, "alice", 88L, "CODEX");

        // Case 1: AI reported WRITE, but developer forgot sideEffect=WRITE in code so SDK synced READ
        when(capabilityClient.getBusinessMethodStates(eq(42L), anyList())).thenReturn(Map.of(
                "items", List.of(Map.of(
                        "name", "erpSaleReturnCreate",
                        "state", "ACCEPTED",
                        "title", "新建销售退货单",
                        "sideEffect", "READ",
                        "qualifiedName", "newbee-mall:erpSaleReturnCreate"))));
        when(capabilityClient.listProjectTools(42L)).thenReturn(List.of(Map.of(
                "name", "newbee_erpSaleReturnCreate",
                "qualifiedName", "newbee-mall:erpSaleReturnCreate",
                "assetType", "BUSINESS_METHOD",
                "projectCode", "newbee-mall",
                "sideEffect", "READ")));

        UpsertCommand cmd = new UpsertCommand(
                "newbee-mall", null, null, null, "Codex",
                "开放销售退货单创建", "支持员工新建退货单",
                "IMPLEMENTED", "SDK_DECLARATION",
                "退货单创建会写入单据表，必须走写操作审批。",
                List.of(Map.of("name", "erpSaleReturnCreate", "title", "新建销售退货单", "sideEffect", "WRITE")),
                List.of(), List.of(), List.of("ErpSaleReturnServiceImpl.java"), null, null, List.of(), false);

        Map<String, Object> created = service.upsertFromMcp(actor, cmd);
        String recordCode = String.valueOf(created.get("recordCode"));
        @SuppressWarnings("unchecked")
        Map<String, Object> view = (Map<String, Object>) created.get("record");
        assertEquals(Boolean.TRUE, view.get("hasRiskDowngrade"));
        // Even though state is ACCEPTED, a side-effect downgrade forces PENDING_REVIEW warning!
        assertEquals("PENDING_REVIEW", view.get("deliveryStatus"));

        // Case 2: Code fixed to WRITE and published into an Employee MCP service -> becomes LIVE
        when(capabilityClient.getBusinessMethodStates(eq(42L), anyList())).thenReturn(Map.of(
                "items", List.of(Map.of(
                        "name", "erpSaleReturnCreate",
                        "state", "ACCEPTED",
                        "title", "新建销售退货单",
                        "sideEffect", "WRITE",
                        "qualifiedName", "newbee-mall:erpSaleReturnCreate"))));
        when(capabilityClient.listProjectTools(42L)).thenReturn(List.of(Map.of(
                "name", "newbee_erpSaleReturnCreate", "projectCode", "newbee-mall", "assetType", "BUSINESS_METHOD",
                "qualifiedName", "newbee-mall:erpSaleReturnCreate", "contractHash", "a".repeat(64),
                "status", "ACTIVE", "sideEffect", "IDEMPOTENT_WRITE")));
        McpPublication pub = new McpPublication(7L, "新蜂商城员工助手服务", "员工日常服务",
                McpPublicationStatus.PUBLISHED, 3L, LocalDateTime.now(), LocalDateTime.now());
        McpPublicationRevision rev = new McpPublicationRevision(3L, 7L, 1,
                List.of(new McpToolProjection("newbee_erpSaleReturnCreate", "新建销售退货单",
                        "{\"type\":\"object\"}", McpPublicationItemKind.CAPABILITY,
                        "newbee-mall:erpSaleReturnCreate", null, "WRITE", "a".repeat(64), "WRITE", 1)),
                "{}", LocalDateTime.now());
        when(mcpRepository.findPage(isNull(), eq("PUBLISHED"), anyInt(), eq(0)))
                .thenReturn(new McpPublicationRepository.Page(List.of(pub), 1));
        for (String source : List.of("other:erpSaleReturnCreate", "newbee_erpSaleReturnCreate", "newbee-mall:erpSaleReturnCreate")) {
            var mismatched = new McpToolProjection("newbee_erpSaleReturnCreate", "新建销售退货单", "{}",
                    McpPublicationItemKind.CAPABILITY, source, null, "WRITE",
                    source.startsWith("newbee-mall:") ? "b".repeat(64) : "a".repeat(64), "WRITE", 1);
            when(mcpRepository.currentRevisions(List.of(7L))).thenReturn(List.of(
                    new McpPublicationRevision(3L, 7L, 1, List.of(mismatched), "{}", LocalDateTime.now())));
            assertNotEquals("LIVE", service.detailForConsole(actor.session(), "newbee-mall", recordCode).get("deliveryStatus"));
        }
        when(mcpRepository.currentRevisions(List.of(7L))).thenReturn(List.of(rev));

        Map<String, Object> detail = service.detailForConsole(actor.session(), "newbee-mall", recordCode);
        assertEquals(Boolean.FALSE, detail.get("hasRiskDowngrade"));
        assertEquals("LIVE", detail.get("deliveryStatus"));

        // Governance note and archiving work cleanly
        Map<String, Object> patched = service.updateGovernance(actor.session(), "newbee-mall", recordCode,
                new GovernancePatchCommand("架构评审通过，已配置退货单主管审批。", false, true, null));
        assertEquals("架构评审通过，已配置退货单主管审批。", patched.get("reviewerNote"));
        assertEquals(Boolean.TRUE, patched.get("archived"));

        Map<String, Object> defaultList = service.listForConsole(actor.session(), "newbee-mall",
                new ListQuery(false, null, null, null, null, 50));
        assertEquals(0, ((List<?>) defaultList.get("items")).size());
    }

    @Test
    void catalogUsesOnlyCurrentToolNamesTitlesAndAssetTypes() {
        var actor = identity(10L, "alice", 88L, "CODEX");
        var ref = "http-api:newbee-mall:dev:" + "a".repeat(64);
        var tool = new java.util.LinkedHashMap<String, Object>(Map.of(
                "projectCode", "newbee-mall", "qualifiedName", ref, "toolId", 91L,
                "keySlug", "orderQuery", "displayName", "过期标题", "capabilityType", "HTTP_TOOL",
                "status", "ACTIVE", "sideEffect", "READ_ONLY"));
        when(capabilityClient.listProjectTools(42L)).thenReturn(List.of(tool));
        var command = new UpsertCommand("newbee-mall", null, null, null, "Codex",
                "查询订单", "订单查询", "IMPLEMENTED", "OPENAPI_IMPORT", "按订单号查询",
                List.of(Map.of("name", "orderQuery", "title", "查询订单", "sideEffect", "READ")),
                List.of(), List.of(), List.of("openapi.json"), null, null, List.of(), false);
        String code = service.upsertFromMcp(actor, command).get("recordCode").toString();
        java.util.function.Supplier<com.fasterxml.jackson.databind.JsonNode> row = () -> new ObjectMapper().valueToTree(
                service.detailForConsole(actor.session(), "newbee-mall", code)).at("/capabilities/0");
        assertEquals("NOT_SYNCED", row.get().path("platformState").asText());
        tool.put("assetType", "HTTP_API");
        assertEquals("NOT_SYNCED", row.get().path("platformState").asText());
        tool.put("name", "orderQuery");
        var accepted = row.get();
        assertEquals("ACCEPTED", accepted.path("platformState").asText());
        assertEquals("orderQuery", accepted.path("catalogToolName").asText());
        assertTrue(accepted.path("actualTitle").isNull());
        tool.put("title", "正式标题");
        assertEquals("正式标题", row.get().path("actualTitle").asText());
    }

    @Test
    void rejectsEmbeddedCredentialsInReportedFields() {
        ConnectionIdentity actor = identity(10L, "alice", 88L, "CODEX");
        UpsertCommand leaky = new UpsertCommand(
                "newbee-mall", null, null, null, "Codex",
                "开放订单查询", "查询订单",
                "IMPLEMENTED", "SDK_DECLARATION",
                "调试时使用了令牌 rpi_0123456789abcdef0123456789abcdef 调用接口",
                List.of(Map.of("name", "orderQuery", "title", "查询订单", "sideEffect", "READ")),
                List.of(), List.of(), List.of(), null, null, List.of(), false);

        IllegalArgumentException rejected = assertThrows(IllegalArgumentException.class,
                () -> service.upsertFromMcp(actor, leaky));
        assertTrue(rejected.getMessage().contains("脱敏"));
        assertTrue(store.isEmpty());
    }

    @Test
    void reconcilesFrontendPagesAndPageActionsAgainstLivePageCatalog() {
        ProjectRetrofitPageTruthPort pageTruthPort = mock(ProjectRetrofitPageTruthPort.class);
        service.setPageTruthPort(pageTruthPort);
        ConnectionIdentity actor = identity(10L, "alice", 88L, "CURSOR");

        when(pageTruthPort.listActivePages("newbee-mall")).thenReturn(List.of(
                new ProjectRetrofitPageTruthPort.PageTruth(
                        101L,
                        "nb2-admin-order",
                        "运营订单",
                        "/order",
                        "SDK",
                        List.of(new ProjectRetrofitPageTruthPort.ActionTruth(
                                "filterOrders", "筛选订单", "ACTIVE", "PENDING", null)))));

        UpsertCommand pageRetrofit = new UpsertCommand(
                "newbee-mall", null, null, null, "Cursor",
                "接入运营订单页筛选动作", "支持在运营订单页让助手按状态筛选列表",
                "IMPLEMENTED", "SDK_DECLARATION",
                "在订单列表页注册 PageBridge filterOrders 动作。",
                List.of(),
                List.of(),
                List.of(
                        Map.of("kind", "EMBED_PAGE", "key", "nb2-admin-order", "title", "运营订单页"),
                        Map.of("kind", "PAGE_ACTION", "key", "nb2-admin-order:filterOrders", "title", "筛选订单")),
                List.of("src/views/Order.vue"), null, null, List.of(), false);

        Map<String, Object> created = service.upsertFromMcp(actor, pageRetrofit);
        String recordCode = String.valueOf(created.get("recordCode"));
        @SuppressWarnings("unchecked")
        Map<String, Object> pendingView = (Map<String, Object>) created.get("record");
        assertEquals("PENDING_REVIEW", pendingView.get("deliveryStatus"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> assets = (List<Map<String, Object>>) pendingView.get("relatedAssets");
        assertEquals(2, assets.size());
        assertEquals("EMBED_PAGE", assets.get(0).get("kind"));
        assertEquals("PENDING_REVIEW", assets.get(0).get("platformState"));
        assertEquals("PENDING_REVIEW", assets.get(1).get("platformState"));
        assertEquals("nb2-admin-order", assets.get(1).get("matchedPageKey"));
        assertEquals("filterOrders", assets.get(1).get("matchedActionKey"));

        when(pageTruthPort.listActivePages("newbee-mall")).thenReturn(List.of(
                new ProjectRetrofitPageTruthPort.PageTruth(
                        101L,
                        "nb2-admin-order",
                        "运营订单",
                        "/order",
                        "SDK",
                        List.of(new ProjectRetrofitPageTruthPort.ActionTruth(
                                "filterOrders", "筛选订单", "ACTIVE", "APPROVED", "SUCCESS")))));

        Map<String, Object> verifiedDetail = service.detailForConsole(actor.session(), "newbee-mall", recordCode);
        assertEquals("LIVE", verifiedDetail.get("deliveryStatus"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> verifiedAssets = (List<Map<String, Object>>) verifiedDetail.get("relatedAssets");
        assertEquals("VERIFIED", verifiedAssets.get(0).get("platformState"));
        assertEquals("VERIFIED", verifiedAssets.get(1).get("platformState"));
    }

    private ConnectionIdentity identity(long userId, String username, long connectionId, String toolKind) {
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(userId);
        user.setUsername(username);
        PlatformPermissionGrant read = new PlatformPermissionGrant("platform:read", "PROJECT", "newbee-mall");
        PlatformPermissionGrant write = new PlatformPermissionGrant("platform:write", "PROJECT", "newbee-mall");
        PlatformAuthenticatedSession session = new PlatformAuthenticatedSession(
                PlatformPrincipal.fromUser(user),
                "sess_" + userId,
                LocalDateTime.now().plusHours(4),
                List.of("DEVELOPER"),
                List.of("platform:read", "platform:write"),
                List.of(read, write));
        return new ConnectionIdentity(connectionId, toolKind, session);
    }

    private ProjectRetrofitRecordEntity copy(ProjectRetrofitRecordEntity src) {
        ProjectRetrofitRecordEntity dst = new ProjectRetrofitRecordEntity();
        dst.setId(src.getId());
        dst.setRecordCode(src.getRecordCode());
        dst.setProjectId(src.getProjectId());
        dst.setProjectCode(src.getProjectCode());
        dst.setTitle(src.getTitle());
        dst.setObjective(src.getObjective());
        dst.setStage(src.getStage());
        dst.setMode(src.getMode());
        dst.setPlanSummary(src.getPlanSummary());
        dst.setDetailJson(src.getDetailJson());
        dst.setToolKind(src.getToolKind());
        dst.setToolLabel(src.getToolLabel());
        dst.setConnectionId(src.getConnectionId());
        dst.setClientRecordKey(src.getClientRecordKey());
        dst.setClientKeyHash(src.getClientKeyHash());
        dst.setRevision(src.getRevision());
        dst.setReviewerNote(src.getReviewerNote());
        dst.setReviewerUpdatedBy(src.getReviewerUpdatedBy());
        dst.setReviewerUpdatedAt(src.getReviewerUpdatedAt());
        dst.setArchived(src.getArchived());
        dst.setArchivedBy(src.getArchivedBy());
        dst.setArchivedAt(src.getArchivedAt());
        dst.setCreatedBy(src.getCreatedBy());
        dst.setUpdatedBy(src.getUpdatedBy());
        dst.setCreatedAt(src.getCreatedAt());
        dst.setUpdatedAt(src.getUpdatedAt());
        return dst;
    }

    private record CollectionValues(java.util.Collection<Object> values) {
        boolean contains(Object candidate) {
            return candidate != null && values.contains(candidate);
        }
    }
}
