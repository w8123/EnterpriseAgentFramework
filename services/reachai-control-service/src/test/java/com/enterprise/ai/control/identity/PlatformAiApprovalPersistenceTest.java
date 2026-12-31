package com.enterprise.ai.control.identity;

import com.enterprise.ai.control.work.PlatformApprovalWorkSource;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.enterprise.ai.control.mcp.application.platform.McpPlatformProtocolFixture;
import com.enterprise.ai.control.mcp.application.platform.McpPlatformProtocolService;
import com.enterprise.ai.control.mcp.application.port.McpPlatformCapabilityInvocationPort;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real H2/MyBatis predicates and one-use state transitions; no external database is used. */
class PlatformAiApprovalPersistenceTest {
    @Test
    void knowledgeSettingsRequireTheOwnersReviewAndTheOriginalConnectionCanSaveOnlyOnce() {
        var identity = identity(19L, 42L);
        var port = mock(com.enterprise.ai.control.mcp.application.port.McpPlatformKnowledgeSettingsPort.class);
        var settings = new com.enterprise.ai.control.mcp.application.platform.McpPlatformKnowledgeSettingsApprovalService(port, service, new ObjectMapper());
        String revision = "a".repeat(64), invocation = "00000000-0000-0000-0000-000000000012";
        var changes = Map.<String, Object>of("splitType", "PARAGRAPH", "topK", 9);
        doReturn(ResponseEntity.ok(com.enterprise.ai.control.mcp.application.platform.KnowledgeSettingsApprovalFixture.preview("kb", revision, changes)))
                .when(port).preview(eq(identity.session()), eq("kb"), eq(revision), any());
        doReturn(ResponseEntity.ok(com.enterprise.ai.control.mcp.application.platform.KnowledgeSettingsApprovalFixture.saved("kb", "b".repeat(64), changes)))
                .when(port).save(eq(identity.session()), eq("kb"), eq(revision), any());
        var requested = settings.request(identity, "kb", revision, changes, invocation);
        var prepared = (PlatformAiApprovalService.ApprovalView) requested.getBody();
        assertNotNull(prepared);
        assertEquals(prepared.id(), ((PlatformAiApprovalService.ApprovalView) settings.request(identity, "kb", revision, changes, invocation).getBody()).id());
        assertThrows(ResponseStatusException.class, () -> settings.execute(identity, prepared.id()));
        verify(port, never()).save(any(), any(), any(), any());
        var review = service.review(actor(42L), prepared.id());
        assertTrue(String.valueOf(review.arguments()).contains("FIXED"));
        assertTrue(String.valueOf(review.arguments()).contains("PARAGRAPH"));
        assertFalse(jdbc.queryForObject("SELECT payload_ciphertext FROM control_platform_ai_approval WHERE id=?", String.class, prepared.id()).contains("private-fixture-description"));
        service.decide(actor(42L), prepared.id(), review.requestDigest(), true);
        assertThrows(ResponseStatusException.class, () -> settings.execute(identity(20L, 42L), prepared.id()));
        assertEquals(200, settings.execute(identity, prepared.id()).getStatusCode().value());
        assertThrows(ResponseStatusException.class, () -> settings.execute(identity, prepared.id()));
        verify(port, times(1)).save(eq(identity.session()), eq("kb"), eq(revision), eq(changes));
        assertEquals("SUCCEEDED", service.status(identity, prepared.id()).status());
        assertNull(service.review(actor(42L), prepared.id()).arguments());
        assertNull(jdbc.queryForObject("SELECT payload_ciphertext FROM control_platform_ai_approval WHERE id=?", String.class, prepared.id()));
    }

    JdbcTemplate jdbc;
    private SqlSessionFactory factory;
    private SqlSession session;
    PlatformAiApprovalService service;
    private final PlatformAiApprovalCipher cipher = new PlatformAiApprovalCipher(
            "test-key", Base64.getEncoder().encodeToString(new byte[32]));
    final PlatformAuthAuditService audit = mock(PlatformAuthAuditService.class);

    @BeforeEach
    void setUp() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:platform_approval_" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(source);
        jdbc.execute("""
                CREATE TABLE control_platform_ai_connection (
                  id BIGINT PRIMARY KEY, user_id BIGINT NOT NULL, label VARCHAR(128), tool_kind VARCHAR(32),
                  token_hash CHAR(64), token_hint VARCHAR(12), roles_json CLOB, grants_json CLOB,
                  status VARCHAR(16), expires_at TIMESTAMP, revoked_at TIMESTAMP, last_used_at TIMESTAMP, created_at TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE control_platform_ai_approval (
                  id VARCHAR(64) PRIMARY KEY, connection_id BIGINT NOT NULL, owner_user_id BIGINT NOT NULL,
                  action VARCHAR(64) NOT NULL, subject VARCHAR(200) NOT NULL, request_key VARCHAR(64) NOT NULL,
                  request_digest CHAR(64) NOT NULL,
                  payload_key_id VARCHAR(96), payload_nonce VARCHAR(32), payload_ciphertext CLOB,
                  status VARCHAR(24) NOT NULL, result_code VARCHAR(96), expires_at TIMESTAMP NOT NULL,
                  decided_at TIMESTAMP, started_at TIMESTAMP, completed_at TIMESTAMP, created_at TIMESTAMP NOT NULL,
                  UNIQUE(connection_id, action, request_key))
                """);
        jdbc.update("INSERT INTO control_platform_ai_connection(id,user_id,status,expires_at) VALUES (?,?,?,?)",
                19L, 42L, "ACTIVE", LocalDateTime.now().plusDays(1));
        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.addMapper(PlatformAiApprovalMapper.class);
        config.addMapper(PlatformAiConnectionMapper.class);
        var builder = new MybatisSqlSessionFactoryBean();
        builder.setDataSource(source); builder.setConfiguration(config);
        factory = builder.getObject();
        session = factory.openSession(true);
        service = service(session);
    }

    @AfterEach void close() { if (session != null) session.close(); }

    PlatformAiApprovalService.ApprovalView addition(long itemId, String sync, String action) {
        var frozen = Map.<String, Object>of("projectCode", "orders", "contractVersion", 1,
                "diffItemId", itemId, "action", action, "invocationId", UUID.randomUUID().toString(),
                "change", Map.of("projectCode", "orders", "id", itemId, "changeType", "ADDED",
                        "qualifiedName", "orders:add" + itemId, "snapshotId", 8, "syncId", sync, "reviewStatus", "PENDING"));
        return service.prepare(identity(19L, 42L), PlatformAiApprovalService.CAPABILITY_CHANGE_REVIEW,
                "CAPABILITY_CHANGE:orders:" + itemId, frozen);
    }

    private PlatformAiApprovalService.ReviewedItem reviewed(PlatformAiApprovalService.ApprovalView item) {
        return new PlatformAiApprovalService.ReviewedItem(item.id(), item.requestDigest());
    }

    @Test void pendingAllowsPairingAndReviewButApprovalCannotExtendExecutionOrTheFrozenDeadline() {
        var owner = actor(42L);
        var early = addition(1, "sync", "APPLY");
        assertEquals(early.createdAt().plusHours(1), early.expiresAt());
        var approved = service.decide(owner, early.id(), early.requestDigest(), true);
        assertEquals(approved.decidedAt().plusMinutes(30), approved.expiresAt());

        var late = addition(2, "sync", "APPLY");
        var originalEnd = LocalDateTime.now().withNano(0).plusMinutes(8);
        jdbc.update("UPDATE control_platform_ai_approval SET expires_at=? WHERE id=?", originalEnd, late.id());
        assertEquals(originalEnd, service.decide(owner, late.id(), late.requestDigest(), true).expiresAt());
    }

    @Test void onlyTheOwnerChoosesSpecificFrozenAdditionsAndTheSameConnectionExecutesOnce() {
        var owner = actor(42L);
        var connection = identity(19L, 42L);
        var one = addition(1, "sync", "APPLY");
        var two = addition(2, "sync", "APPLY");
        var left = addition(3, "sync", "APPLY");
        var ids = List.of(two.id(), one.id(), left.id());
        var selected = List.of(reviewed(one), reviewed(two));
        assertThrows(ResponseStatusException.class, () -> service.statuses(identity(20L, 42L), ids));
        assertThrows(ResponseStatusException.class, () -> service.statuses(identity(19L, 43L), ids));
        assertThrows(ResponseStatusException.class, () -> service.decideAdditions(actor(43L), selected, true));
        var rows = service.statuses(connection, ids);
        assertEquals(ids, rows.stream().map(PlatformAiApprovalService.ApprovalView::id).toList());
        assertTrue(rows.stream().allMatch(row -> row.arguments() == null));
        service.checkPendingAdditions(connection, rows);
        service.decideAdditions(owner, selected, true);
        assertEquals(List.of("APPROVED", "APPROVED", "PENDING"), service.statuses(connection, ids).stream()
                .map(PlatformAiApprovalService.ApprovalView::status).toList());
        assertThrows(ResponseStatusException.class, () -> service.decideAdditions(owner, selected, true));
        assertThrows(ResponseStatusException.class, () -> service.claim(identity(20L, 42L), one.id(), one.action()));
        assertEquals(one.id(), service.claim(connection, one.id(), one.action()).id());
        assertThrows(ResponseStatusException.class, () -> service.claim(connection, one.id(), one.action()));
        service.decideAdditions(owner, List.of(reviewed(left)), false);
        assertEquals("REJECTED", service.status(connection, left.id()).status());
    }

    @Test void delegatedLoginCannotReviewOrDecideAndCardReviewIsBoundToTheOriginalConnection() {
        var item = addition(1, "sync", "APPLY");
        var owner = actor(42L);
        for (var sessionId : List.of("pai_19", "review_20", "")) {
            var invalid = new PlatformAuthenticatedSession(owner.user(), sessionId, owner.expiresAt(), null, null, null);
            assertThrows(ResponseStatusException.class, () -> service.pendingCount(invalid));
            assertThrows(ResponseStatusException.class, () -> service.list(invalid));
            assertThrows(ResponseStatusException.class, () -> service.workQueue(invalid));
            assertThrows(ResponseStatusException.class, () -> service.review(invalid, item.id()));
            assertThrows(ResponseStatusException.class, () -> service.decide(invalid, item.id(), item.requestDigest(), true));
            assertThrows(ResponseStatusException.class, () -> service.decideAdditions(invalid, List.of(reviewed(item)), false));
        }
        var reviewer = new PlatformAuthenticatedSession(owner.user(), "review_19", owner.expiresAt(), null, null, null);
        assertNotNull(service.review(reviewer, item.id()).arguments());
        assertEquals("APPROVED", service.decide(reviewer, item.id(), item.requestDigest(), true).status());
        assertThrows(ResponseStatusException.class, () -> service.claim(new ConnectionIdentity(19L, "CODEX", reviewer),
                item.id(), PlatformAiApprovalService.CAPABILITY_CHANGE_REVIEW));
        assertEquals("APPROVED", service.status(identity(19L, 42L), item.id()).status());
        verify(audit).record(eq(reviewer), eq("PLATFORM_AI_APPROVAL_APPROVED"), eq("PLATFORM_AI_APPROVAL"), eq(item.id()),
                org.mockito.ArgumentMatchers.argThat(details -> "AI_CODING".equals(details.get("source"))));
    }

    @Test void previouslyApprovedItemsCannotBeMixedIntoAnotherSyncOrAction() {
        var connection = identity(19L, 42L);
        var pending = addition(1, "sync", "APPLY");
        for (var unrelated : List.of(addition(2, "other", "APPLY"), addition(3, "sync", "IGNORE"))) {
            service.decide(actor(42L), unrelated.id(), unrelated.requestDigest(), true);
            var rows = service.statuses(connection, List.of(pending.id(), unrelated.id()));
            assertThrows(ResponseStatusException.class, () -> service.checkPendingAdditions(connection, rows));
        }
    }

    @Test void nineteenAdditionsRequireARealOwnerSessionAndEachSelectedDigest() throws Exception {
        var rows = java.util.stream.LongStream.rangeClosed(1, 19)
                .mapToObj(i -> addition(i, "same-sync", "APPLY")).toList();
        var connection = identity(19L, 42L);
        var ids = rows.stream().map(PlatformAiApprovalService.ApprovalView::id).toList();
        service.checkPendingAdditions(connection, service.statuses(connection, ids));
        var mvc = MockMvcBuilders.standaloneSetup(new PlatformAiApprovalController(service,
                new PlatformRequestAuthorization(mock(PlatformAuthorizationService.class)))).build();
        String path = "/api/me/ai-approvals/capability-additions/decide";
        String attr = PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE;
        String body = new ObjectMapper().writeValueAsString(Map.of("selected", rows.stream().map(this::reviewed).toList(), "approve", true));
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        mvc.perform(post(path).requestAttr(attr, actor(99L)).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isNotFound());
        assertEquals(19, service.pendingCount(actor(42L)));
        mvc.perform(post(path).requestAttr(attr, actor(42L)).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.length()").value(19)).andExpect(jsonPath("$[18].status").value("APPROVED"));
        assertTrue(service.statuses(connection, ids).stream().allMatch(row -> "APPROVED".equals(row.status()) && row.arguments() == null));
        mvc.perform(post(path).requestAttr(attr, actor(42L)).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict());
    }

    @Test void mixedBatchesStaleDigestsDuplicatesAndUnrelatedActionsFailBeforeAnyDecision() {
        var one = addition(1, "sync", "APPLY");
        var two = addition(2, "sync", "APPLY");
        var mixed = addition(3, "other", "APPLY");
        var ignore = addition(4, "sync", "IGNORE");
        for (var invalid : List.of(reviewed(mixed), reviewed(ignore), reviewed(one),
                new PlatformAiApprovalService.ReviewedItem(two.id(), "stale"))) {
            assertThrows(ResponseStatusException.class, () ->
                    service.decideAdditions(actor(42L), List.of(reviewed(one), invalid), true));
        }
        assertEquals(4L, service.pendingCount(actor(42L)));
        jdbc.update("UPDATE control_platform_ai_approval SET expires_at=? WHERE id=?", LocalDateTime.now().minusMinutes(1), two.id());
        session.clearCache();
        assertThrows(ResponseStatusException.class, () ->
                service.decideAdditions(actor(42L), List.of(reviewed(one), reviewed(two)), true));
        assertEquals("PENDING", service.review(actor(42L), one.id()).status());
    }

    @Test void knowledgeDeleteAcceptsOnlyOneBaseOrAnExactBaseFilePair() {
        var connection = identity(19L, 42L);
        var owner = actor(42L);
        var action = PlatformAiApprovalService.KNOWLEDGE_DELETE;
        for (String subject : List.of("KNOWLEDGE_BASE:orders", "KNOWLEDGE_FILE:orders/a-01.pdf")) {
            var command = Map.<String, Object>of("invocationId", UUID.randomUUID().toString(),
                    "operation", subject.contains("/") ? "DELETE_FILE" : "DELETE_BASE");
            var request = service.prepare(connection, action, subject, command);
            assertEquals("APPROVED", service.decide(owner, request.id(), request.requestDigest(), true).status());
            assertEquals(subject, service.claim(connection, request.id(), action).subject());
        }
        for (String subject : List.of("KNOWLEDGE_FILE:orders", "KNOWLEDGE_FILE:/doc", "KNOWLEDGE_FILE:orders/",
                "KNOWLEDGE_FILE:orders/../doc", "KNOWLEDGE_FILE:orders/..", "KNOWLEDGE_FILE:orders/%2F",
                "KNOWLEDGE_FILE:orders/" + "x".repeat(65), "KNOWLEDGE_BASE:orders/doc", "KNOWLEDGE_BASE:.",
                "OTHER:orders/doc")) {
            assertEquals(400, assertThrows(ResponseStatusException.class,
                    () -> service.prepare(connection, action, subject,
                            Map.of("invocationId", UUID.randomUUID().toString()))).getStatusCode().value());
        }
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> service.prepare(connection,
                PlatformAiApprovalService.HTTP_API_WRITE, "KNOWLEDGE_FILE:orders/file",
                Map.of("invocationId", UUID.randomUUID().toString())))
                .getStatusCode().value());
    }

    @Test void mappingApprovalRequiresCanonicalBusinessUserSubject() {
        var connection = identity(19L, 42L);
        var owner = actor(42L);
        String action = PlatformAiApprovalService.IDENTITY_MAPPING_CHANGE;
        var current = service.prepare(connection, action, "BUSINESS_USER:7",
                Map.of("operation","BUSINESS_IDENTITY_SAVE","invocationId",UUID.randomUUID().toString()));
        for (String subject : List.of("RUNTIME_USER_MAPPING:NEW:7", "BUSINESS_USER:", "BUSINESS_USER:0",
                "BUSINESS_USER:-1", "BUSINESS_USER:07", "BUSINESS_USER:9223372036854775808", "OTHER:7")) {
            var invalid = assertThrows(ResponseStatusException.class, () -> service.prepare(connection, action, subject,
                    Map.of("operation", "BUSINESS_IDENTITY_SAVE", "invocationId", UUID.randomUUID().toString())));
            assertEquals(400, invalid.getStatusCode().value());
        }
        assertEquals(1L, service.pendingCount(owner));
        assertEquals("PENDING",service.review(owner,current.id()).status());
        assertNotNull(service.review(owner,current.id()).arguments());
        jdbc.update("update control_platform_ai_approval set subject='BUSINESS_USER:0' where id=?", current.id());
        session.clearCache();
        assertNull(service.review(owner, current.id()).arguments());
        assertThrows(ResponseStatusException.class, () -> service.decide(owner, current.id(), current.requestDigest(), true));
        jdbc.update("update control_platform_ai_approval set status='APPROVED' where id=?", current.id());
        session.clearCache();
        assertThrows(ResponseStatusException.class, () -> service.claim(connection, current.id(), action));
    }

    @Test void badgeIncludesOnlyTheOwnersUnexpiredUndecidedRequests() {
        var connection = identity(19L, 42L);
        var request = service.prepare(connection, PlatformAiApprovalService.REGISTRY_ENROLLMENT,
                "REGISTRY_ENROLLMENT:demo", Map.of("projectCode", "demo", "invocationId", UUID.randomUUID().toString()));
        var expired = service.prepare(connection, PlatformAiApprovalService.REGISTRY_ENROLLMENT,
                "REGISTRY_ENROLLMENT:other", Map.of("projectCode", "other", "invocationId", UUID.randomUUID().toString()));
        jdbc.update("UPDATE control_platform_ai_approval SET expires_at=? WHERE id=?", LocalDateTime.now().minusHours(1), expired.id());
        assertThrows(ResponseStatusException.class, () -> service.pendingCount(null));
        assertEquals(0L, service.pendingCount(actor(43L)));
        assertEquals(1L, service.pendingCount(actor(42L)));
        service.decide(actor(42L), request.id(), request.requestDigest(), true);
        assertEquals(0L, service.pendingCount(actor(42L)));
    }

    @Test void personalWorkIncludesOlderPendingApprovalsWithoutReadingFrozenPayloads() {
        var request = service.prepare(identity(19L, 42L), PlatformAiApprovalService.REGISTRY_ENROLLMENT,
                "REGISTRY_ENROLLMENT:demo", Map.of("projectCode", "demo", "invocationId", UUID.randomUUID().toString()));
        jdbc.update("""
                insert into control_platform_ai_approval
                (id,connection_id,owner_user_id,action,subject,request_key,request_digest,status,expires_at,payload_ciphertext,created_at)
                select concat('old-',series.seq),19,42,action,subject,concat('request-',series.seq),request_digest,'REJECTED',
                       expires_at,'do-not-read',dateadd('SECOND', 1, created_at)
                from control_platform_ai_approval cross join system_range(1, 105) as series(seq) where id=?
                """, request.id());
        var source = new PlatformApprovalWorkSource(service);
        assertTrue(source.load(actor(43L)).isEmpty());
        var items = source.load(actor(42L));
        assertEquals(106, items.size());
        assertTrue(items.stream().allMatch(i -> "demo".equals(i.projectCode())));
        assertEquals(List.of(request.id()), items.stream().filter(i -> i.state().equals("todo")).map(i -> i.ref()).toList());
        assertEquals(105L, items.stream().filter(i -> i.report() && i.status().equals("已驳回")).count());
        assertFalse(items.toString().contains("do-not-read"));
        assertFalse(items.toString().contains(request.requestDigest()));
    }

    @Test void personalWorkMatchesOnlyVerifiedActivitySubjectsEvenAfterCleanupOrKeyRotation() {
        var connection = identity(19L, 42L);
        var source = new PlatformApprovalWorkSource(service);
        String action = PlatformAiApprovalService.ACTIVITY_INSIGHT_GENERATE;
        String subject = "ACTIVITY_INSIGHT:orders";
        var request = Map.<String, Object>of("projectCode", "orders", "invocationId", UUID.randomUUID().toString(),
                "state", Map.of("projectCode", "orders"), "command", Map.of("days", 1));
        assertThrows(ResponseStatusException.class, () -> service.prepare(connection, action, "ACTIVITY_INSIGHT:another", request));
        assertThrows(ResponseStatusException.class, () -> service.prepare(connection, action, subject,
                Map.of("projectCode", "orders", "state", Map.of("projectCode", "other"), "invocationId", UUID.randomUUID().toString())));
        var pending = service.prepare(connection, action, subject, request);
        var unrelated = service.prepare(connection, PlatformAiApprovalService.HTTP_API_WRITE, subject,
                Map.of("projectCode", "orders", "invocationId", UUID.randomUUID().toString()));
        jdbc.update("UPDATE control_platform_ai_approval SET payload_key_id='retired' WHERE id=?", pending.id());
        session.clearCache();
        assertThrows(ResponseStatusException.class, () -> service.review(actor(42L), pending.id()));
        var rows = source.load(actor(42L));
        assertEquals("orders", rows.stream().filter(i -> i.ref().equals(pending.id())).findFirst().orElseThrow().projectCode());
        assertNull(rows.stream().filter(i -> i.ref().equals(unrelated.id())).findFirst().orElseThrow().projectCode());
        service.decide(actor(42L), pending.id(), pending.requestDigest(), false);
        var closed = source.load(actor(42L)).stream().filter(i -> i.ref().equals(pending.id())).findFirst().orElseThrow();
        assertEquals("orders", closed.projectCode());
        assertTrue(closed.report());
        jdbc.update("UPDATE control_platform_ai_approval SET subject='ACTIVITY_INSIGHT:orders:other' WHERE id=?", pending.id());
        session.clearCache(); // The test changed the historical subject outside MyBatis.
        var degraded = source.load(actor(42L));
        assertEquals(2, degraded.size());
        assertTrue(degraded.stream().allMatch(i -> i.projectCode() == null));
    }

    @Test void workflowPublicationRequiresReviewAndConsumesOnlyOneApproval() {
        var identity = identity(19L, 42L);
        var port = mock(com.enterprise.ai.control.mcp.application.port.McpPlatformWorkflowReleasePort.class);
        var snapshot = new java.util.LinkedHashMap<String, Object>();
        snapshot.put("contractVersion", 1); snapshot.put("workflowId", "wf-1"); snapshot.put("projectId", 3L); snapshot.put("projectCode", "orders");
        snapshot.put("baseRevision", "2026-10-29T10:00:00"); snapshot.put("version", "v1"); snapshot.put("note", null); snapshot.put("activeVersionId", null);
        snapshot.put("definition", Map.of("id", "wf-1", "projectId", 3L, "projectCode", "orders", "name", "待审核的流程"));
        snapshot.put("publishedGraph", "{}"); snapshot.put("publicationDigest", "a".repeat(64));
        doReturn(ResponseEntity.ok(snapshot)).when(port).context(any(), eq("wf-1"), any(), eq("v1"), any());
        var release = new com.enterprise.ai.control.mcp.application.platform.McpPlatformWorkflowReleaseService(port, service, new ObjectMapper());
        var prepared = (PlatformAiApprovalService.ApprovalView) release.request(identity, "wf-1", "2026-10-29T10:00:00", "v1", null,
                "00000000-0000-0000-0000-000000000010").getBody();
        assertThrows(ResponseStatusException.class, () -> release.execute(identity, prepared.id()));
        assertTrue(String.valueOf(service.review(actor(42L), prepared.id()).arguments()).contains("待审核的流程"));
        service.decide(actor(42L), prepared.id(), prepared.requestDigest(), true);
        doReturn(ResponseEntity.ok(Map.of("id", 8, "workflowId", "wf-1", "version", "v1", "status", "ACTIVE", "graphSpecSnapshotJson", "{}")))
                .when(port).publish(any(), eq("wf-1"), any(), eq("v1"), any(), eq(3L), eq("orders"), eq("a".repeat(64)));
        assertEquals(200, release.execute(identity, prepared.id()).getStatusCode().value());
        assertThrows(ResponseStatusException.class, () -> release.execute(identity, prepared.id()));
        verify(port, times(1)).publish(any(), any(), any(), any(), any(), any(), any(), any());
        assertNull(jdbc.queryForObject("SELECT payload_ciphertext FROM control_platform_ai_approval WHERE id=?", String.class, prepared.id()));
    }

    @Test void agentPublicationFreezesAnEncryptedReviewAndConcurrentExecutionHasOneWinner() throws Exception {
        var identity = identity(19L, 42L);
        var authoring = mock(com.enterprise.ai.control.mcp.application.port.McpPlatformAgentAuthoringPort.class);
        var draft = new java.util.LinkedHashMap<String, Object>(Map.of("agentId", "agent-1", "projectId", 3L, "projectCode", "orders",
                "revision", "a".repeat(64), "activeConfigVersionId", 4L, "workflowVersions", Map.of("wf-1", 100L),
                "identity", Map.of("name", "订单助手", "visibility", "PROJECT", "enabled", true),
                "base", Map.of("id", 8L, "agentId", "agent-1", "status", "DRAFT", "systemPrompt", "完整待审配置" + "x".repeat(70_000))));
        doReturn(ResponseEntity.ok(draft)).when(authoring).publicationContext(any(), eq("agent-1"), eq(8L), eq("a".repeat(64)));
        var release = new com.enterprise.ai.control.mcp.application.platform.McpPlatformAgentReleaseService(authoring, service, new ObjectMapper());
        var response = release.request(identity, "agent-1", 8L, "a".repeat(64), "00000000-0000-0000-0000-000000000009");
        var prepared = (PlatformAiApprovalService.ApprovalView) response.getBody();
        assertNotNull(prepared);
        assertEquals("PENDING", prepared.status());
        var recovered = service.findRequests(identity, prepared.invocationId());
        assertEquals(1, recovered.size());
        assertEquals(prepared.id(), recovered.get(0).id());
        assertNull(recovered.get(0).arguments());
        assertTrue(service.findRequests(identity(20L, 42L), prepared.invocationId()).isEmpty());
        assertTrue(service.findRequests(identity(19L, 99L), prepared.invocationId()).isEmpty());
        assertThrows(ResponseStatusException.class, () -> release.execute(identity, prepared.id()));
        assertThrows(ResponseStatusException.class, () -> service.decide(actor(99L), prepared.id(), prepared.requestDigest(), true));
        assertFalse(jdbc.queryForObject("SELECT payload_ciphertext FROM control_platform_ai_approval WHERE id=?", String.class, prepared.id()).contains("完整待审配置"));
        var reviewed = service.review(actor(42L), prepared.id());
        assertTrue(String.valueOf(reviewed.arguments()).contains("完整待审配置"));
        assertTrue(String.valueOf(reviewed.arguments()).contains("wf-1=100"));
        service.decide(actor(42L), prepared.id(), reviewed.requestDigest(), true);
        var published = new java.util.LinkedHashMap<>(draft);
        published.put("base", Map.of("id", 8L, "agentId", "agent-1", "status", "ACTIVE"));
        doReturn(ResponseEntity.ok(published)).when(authoring).publishApproved(any(), eq("agent-1"), eq(8L), eq("a".repeat(64)),
                eq(3L), eq("orders"), eq(Map.of("wf-1", 100L)));
        var ready = new CountDownLatch(2); var start = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var results = java.util.stream.IntStream.range(0, 2).mapToObj(ignored -> workers.submit(() -> {
                try (var threadSession = factory.openSession(true)) {
                    var threadRelease = new com.enterprise.ai.control.mcp.application.platform.McpPlatformAgentReleaseService(
                            authoring, service(threadSession), new ObjectMapper());
                    ready.countDown(); start.await();
                    try { return threadRelease.execute(identity, prepared.id()).getStatusCode().is2xxSuccessful(); }
                    catch (ResponseStatusException alreadyConsumed) { return false; }
                }
            })).toList();
            assertTrue(ready.await(5, TimeUnit.SECONDS)); start.countDown();
            int winners = 0;
            for (var result : results) if (result.get(15, TimeUnit.SECONDS)) winners++;
            assertEquals(1, winners);
        } finally { workers.shutdownNow(); }
        verify(authoring, times(1)).publishApproved(any(), any(), any(), any(), any(), any(), any());
        session.clearCache();
        assertEquals("SUCCEEDED", service.status(identity, prepared.id()).status());
        assertNull(jdbc.queryForObject("SELECT payload_ciphertext FROM control_platform_ai_approval WHERE id=?", String.class, prepared.id()));
        assertThrows(ResponseStatusException.class, () -> release.execute(identity, prepared.id()));
    }

    @Test
    void reviewIsOwnerScopedAndExactPayloadCanBeConsumedOnlyOnce() {
        var identity = identity(19L, 42L);
        var arguments = Map.<String, Object>of("invocationId", "00000000-0000-0000-0000-000000000001",
                "input", Map.of("password", "fixture-secret"));
        var prepared = service.prepare(identity, PlatformAiApprovalService.BUSINESS_METHOD_WRITE, "orders.lookup", arguments);
        assertEquals(prepared.id(), service.prepare(identity, PlatformAiApprovalService.BUSINESS_METHOD_WRITE,
                "orders.lookup", arguments).id());
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
                () -> service.prepare(identity, PlatformAiApprovalService.BUSINESS_METHOD_WRITE, "orders.lookup",
                        Map.of("invocationId", "00000000-0000-0000-0000-000000000001", "input", Map.of("x", 2)))).getStatusCode());
        String stored = jdbc.queryForObject("SELECT payload_ciphertext FROM control_platform_ai_approval WHERE id=?",
                String.class, prepared.id());
        assertFalse(stored.contains("fixture-secret"));
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                () -> service.review(actor(99L), prepared.id())).getStatusCode());
        var review = service.review(actor(42L), prepared.id());
        assertEquals(arguments, review.arguments());
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
                () -> service.decide(actor(42L), prepared.id(), "incorrect", true)).getStatusCode());
        assertEquals("APPROVED", service.decide(actor(42L), prepared.id(), review.requestDigest(), true).status());
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
                () -> service.claim(identity(20L, 42L), prepared.id(), PlatformAiApprovalService.BUSINESS_METHOD_WRITE)).getStatusCode());
        var claim = service.claim(identity, prepared.id(), PlatformAiApprovalService.BUSINESS_METHOD_WRITE);
        assertEquals(arguments, claim.arguments());
        assertEquals(arguments.get("invocationId"), service.status(identity, prepared.id()).invocationId());
        assertNull(jdbc.queryForObject("SELECT payload_ciphertext FROM control_platform_ai_approval WHERE id=?", String.class, prepared.id()));
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
                () -> service.claim(identity, prepared.id(), PlatformAiApprovalService.BUSINESS_METHOD_WRITE)).getStatusCode());
        service.finish(identity, prepared.id(), "SUCCEEDED", null);
        assertEquals("SUCCEEDED", service.status(identity, prepared.id()).status());
    }

    @Test
    void revocationAndExpiryPreventApprovalAndEraseTheExpiredPayload() {
        var identity = identity(19L, 42L);
        var prepared = service.prepare(identity, PlatformAiApprovalService.BUSINESS_METHOD_WRITE,
                "orders.lookup", Map.of("invocationId", "00000000-0000-0000-0000-000000000002", "input", Map.of("x", 1)));
        var review = service.review(actor(42L), prepared.id());
        jdbc.update("UPDATE control_platform_ai_connection SET status='REVOKED' WHERE id=19");
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
                () -> service.decide(actor(42L), prepared.id(), review.requestDigest(), true)).getStatusCode());
        jdbc.update("UPDATE control_platform_ai_approval SET expires_at=? WHERE id=?", LocalDateTime.now().minusMinutes(1), prepared.id());
        service.expireLapsed();
        assertEquals("EXPIRED", service.review(actor(42L), prepared.id()).status());
        assertNull(jdbc.queryForObject("SELECT payload_ciphertext FROM control_platform_ai_approval WHERE id=?", String.class, prepared.id()));
    }

    @Test
    void tamperingWithTheTargetInvalidatesTheEncryptedReview() {
        var prepared = service.prepare(identity(19L, 42L), PlatformAiApprovalService.BUSINESS_METHOD_WRITE,
                "orders.lookup", Map.of("invocationId", "00000000-0000-0000-0000-000000000003", "input", Map.of("x", 1)));
        jdbc.update("UPDATE control_platform_ai_approval SET subject='other.lookup' WHERE id=?", prepared.id());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(ResponseStatusException.class,
                () -> service.review(actor(42L), prepared.id())).getStatusCode());
    }

    @Test
    void concurrentClaimsHaveOnlyOneWinner() throws Exception {
        var identity = identity(19L, 42L);
        var prepared = service.prepare(identity, PlatformAiApprovalService.BUSINESS_METHOD_WRITE,
                "orders.lookup", Map.of("invocationId", "00000000-0000-0000-0000-000000000004", "input", Map.of("x", 1)));
        service.decide(actor(42L), prepared.id(), prepared.requestDigest(), true);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var results = java.util.stream.IntStream.range(0, 2).mapToObj(ignored -> workers.submit(() -> {
                try (var threadSession = factory.openSession(true)) {
                    ready.countDown(); start.await();
                    try { service(threadSession).claim(identity, prepared.id(), PlatformAiApprovalService.BUSINESS_METHOD_WRITE); return true; }
                    catch (ResponseStatusException denied) { return false; }
                }
            })).toList();
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            int winners = 0;
            for (var result : results) if (result.get(10, TimeUnit.SECONDS)) winners++;
            assertEquals(1, winners);
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void interruptedDispatchBecomesUnknownAndCannotBeReplayed() {
        var identity = identity(19L, 42L);
        var prepared = service.prepare(identity, PlatformAiApprovalService.BUSINESS_METHOD_WRITE,
                "orders.create", Map.of("invocationId", "00000000-0000-0000-0000-000000000005", "input", Map.of("x", 1)));
        service.decide(actor(42L), prepared.id(), prepared.requestDigest(), true);
        service.claim(identity, prepared.id(), PlatformAiApprovalService.BUSINESS_METHOD_WRITE);
        jdbc.update("UPDATE control_platform_ai_approval SET started_at=? WHERE id=?", LocalDateTime.now().minusMinutes(6), prepared.id());
        service.expireLapsed();
        var status = service.status(identity, prepared.id());
        assertEquals("UNKNOWN", status.status());
        assertEquals("00000000-0000-0000-0000-000000000005", status.invocationId());
        assertNull(status.arguments());
        assertThrows(ResponseStatusException.class,
                () -> service.claim(identity, prepared.id(), PlatformAiApprovalService.BUSINESS_METHOD_WRITE));
    }

    @Test
    void revokedConnectionAndChangedRequestKeyCannotConsumeAnApproval() {
        var identity = identity(19L, 42L);
        var prepared = service.prepare(identity, PlatformAiApprovalService.BUSINESS_METHOD_WRITE,
                "orders.create", Map.of("invocationId", "00000000-0000-0000-0000-000000000006", "input", Map.of("x", 1)));
        service.decide(actor(42L), prepared.id(), prepared.requestDigest(), true);
        jdbc.update("UPDATE control_platform_ai_connection SET status='REVOKED' WHERE id=19");
        assertThrows(ResponseStatusException.class,
                () -> service.claim(identity, prepared.id(), PlatformAiApprovalService.BUSINESS_METHOD_WRITE));
        jdbc.update("UPDATE control_platform_ai_connection SET status='ACTIVE' WHERE id=19");
        jdbc.update("UPDATE control_platform_ai_approval SET request_key=? WHERE id=?",
                "00000000-0000-0000-0000-000000000007", prepared.id());
        assertThrows(ResponseStatusException.class,
                () -> service.claim(identity, prepared.id(), PlatformAiApprovalService.BUSINESS_METHOD_WRITE));
    }

    @Test
    void humanReviewsFrozenWriteAndOnlyTheOriginatingConnectionExecutesOnce() throws Exception {
        var identity = identity(19L, 42L);
        var invocations = mock(McpPlatformCapabilityInvocationPort.class);
        var protocol = protocol(invocations);
        var context = Map.ofEntries(Map.entry("contractVersion", 1), Map.entry("name", "orders.create"),
                Map.entry("qualifiedName", "orders.create"), Map.entry("assetType", "BUSINESS_METHOD"),
                Map.entry("projectId", 3L), Map.entry("projectCode", "orders"),
                Map.entry("currentContractHash", "a".repeat(64)), Map.entry("acceptedContractHash", "a".repeat(64)),
                Map.entry("sourceContractHash", "a".repeat(64)), Map.entry("executionRevision", "b".repeat(64)),
                Map.entry("sourceAvailability", "READY"), Map.entry("enabled", true), Map.entry("sideEffect", "WRITE"),
                Map.entry("credentialAvailable", true), Map.entry("businessIdentityRequired", false), Map.entry("executable", true));
        doReturn(ResponseEntity.ok(context)).when(invocations).context(identity.session(), "orders.create");
        doReturn(ResponseEntity.ok(Map.of("status", "SUCCEEDED")))
                .when(invocations).invokeApproved(eq(identity.session()), eq("orders.create"), any());
        var args = Map.<String, Object>of("qualifiedName", "orders.create",
                "invocationId", "00000000-0000-0000-0000-000000000008", "expectedContractHash", "a".repeat(64),
                "expectedExecutionRevision", "b".repeat(64), "input", Map.of("item", "private-order"));
        var result = protocol.callTool(identity, "reachai_approval", Map.of(
                "stage", "REQUEST", "tool", "reachai_business_method_request_write", "arguments", args));
        assertTrue(result.success());
        var prepared = (PlatformAiApprovalService.ApprovalView) result.output().get("data");
        var mvc = MockMvcBuilders.standaloneSetup(new PlatformAiApprovalController(service,
                new PlatformRequestAuthorization(mock(PlatformAuthorizationService.class)))).build();
        String sessionAttribute = PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE;
        mvc.perform(get("/api/me/ai-approvals/" + prepared.id()))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me/ai-approvals/" + prepared.id()).requestAttr(sessionAttribute, actor(99L)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/me/ai-approvals/" + prepared.id()).requestAttr(sessionAttribute, actor(42L)))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.arguments.input.item").value("private-order"));
        mvc.perform(post("/api/me/ai-approvals/" + prepared.id() + "/approve")
                        .requestAttr(sessionAttribute, actor(42L)).contentType(MediaType.APPLICATION_JSON)
                        .content(new ObjectMapper().writeValueAsString(Map.of("expectedDigest", prepared.requestDigest()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"));
        assertFalse(protocol.callTool(identity(20L, 42L), "reachai_approval", Map.of(
                "stage", "EXECUTE", "tool", "reachai_business_method_execute_approved",
                "arguments", Map.of("approvalId", prepared.id()))).success());
        assertTrue(protocol.callTool(identity, "reachai_approval", Map.of(
                "stage", "EXECUTE", "tool", "reachai_business_method_execute_approved",
                "arguments", Map.of("approvalId", prepared.id()))).success());
        assertFalse(protocol.callTool(identity, "reachai_approval", Map.of(
                "stage", "EXECUTE", "tool", "reachai_business_method_execute_approved",
                "arguments", Map.of("approvalId", prepared.id()))).success());
        verify(invocations, times(1)).invokeApproved(eq(identity.session()), eq("orders.create"),
                eq(Map.of("invocationId", args.get("invocationId"), "expectedContractHash", args.get("expectedContractHash"),
                        "expectedExecutionRevision", args.get("expectedExecutionRevision"), "input", args.get("input"))));
        assertEquals("SUCCEEDED", service.status(identity, prepared.id()).status());
        assertNull(service.review(actor(42L), prepared.id()).arguments());
    }

    @Test
    void httpApiApprovalPreservesRequestPartsAndCanOnlyExecuteThroughItsOwnAction() {
        var identity = identity(19L, 42L);
        var invocations = mock(McpPlatformCapabilityInvocationPort.class);
        var protocol = protocol(invocations);
        var context = Map.ofEntries(Map.entry("apiId", 9L), Map.entry("projectId", 3L), Map.entry("projectCode", "orders"),
                Map.entry("qualifiedName", "orders.dev.POST./orders"), Map.entry("environment", "dev"),
                Map.entry("sideEffect", "WRITE"), Map.entry("httpMethod", "POST"), Map.entry("routeTemplate", "/orders"),
                Map.entry("targetDescription", "POST · https://orders.example.test/orders"), Map.entry("authMode", "API_KEY"),
                Map.entry("credentialRequired", true), Map.entry("credentialRevision", "c".repeat(64)),
                Map.entry("acceptedContractHash", "a".repeat(64)), Map.entry("sourceSetRevision", "b".repeat(64)),
                Map.entry("connectionRevision", 3L));
        doReturn(ResponseEntity.ok(context)).when(invocations).httpWriteContext(identity.session(), 9L);
        doReturn(ResponseEntity.ok(Map.of("status", "SUCCEEDED")))
                .when(invocations).invokeHttpApproved(eq(identity.session()), eq(9L), any());
        var args = Map.<String, Object>of("apiId", 9L, "invocationId", "00000000-0000-0000-0000-000000000009",
                "expectedContractHash", "a".repeat(64), "expectedSourceSetRevision", "b".repeat(64),
                "expectedCredentialRevision", "c".repeat(64), "connectionRevision", 3L,
                "pathParams", Map.of("id", "12"), "queryParams", Map.of("source", "fixture"),
                "body", Map.of("item", "private-order"));
        var requested = protocol.callTool(identity, "reachai_approval", Map.of(
                "stage", "REQUEST", "tool", "reachai_http_api_request_write", "arguments", args));
        assertTrue(requested.success());
        var prepared = (PlatformAiApprovalService.ApprovalView) requested.output().get("data");
        var review = service.review(actor(42L), prepared.id());
        @SuppressWarnings("unchecked") var frozen = (Map<String, Object>) review.arguments();
        assertEquals(args.get("pathParams"), frozen.get("pathParams"));
        assertEquals(args.get("queryParams"), frozen.get("queryParams"));
        assertEquals(args.get("body"), frozen.get("body"));
        service.decide(actor(42L), prepared.id(), review.requestDigest(), true);
        assertFalse(protocol.callTool(identity, "reachai_approval", Map.of(
                "stage", "EXECUTE", "tool", "reachai_business_method_execute_approved",
                "arguments", Map.of("approvalId", prepared.id()))).success());
        assertTrue(protocol.callTool(identity, "reachai_approval", Map.of(
                "stage", "EXECUTE", "tool", "reachai_http_api_execute_approved",
                "arguments", Map.of("approvalId", prepared.id()))).success());
        assertFalse(protocol.callTool(identity, "reachai_approval", Map.of(
                "stage", "EXECUTE", "tool", "reachai_http_api_execute_approved",
                "arguments", Map.of("approvalId", prepared.id()))).success());
        var expected = new java.util.LinkedHashMap<>(args); expected.remove("apiId");
        @SuppressWarnings("unchecked") var sent = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(invocations, times(1)).invokeHttpApproved(eq(identity.session()), eq(9L), sent.capture());
        assertEquals(3L, ((Number) sent.getValue().get("connectionRevision")).longValue());
        expected.put("connectionRevision", sent.getValue().get("connectionRevision"));
        assertEquals(expected, sent.getValue());
        assertEquals("SUCCEEDED", service.status(identity, prepared.id()).status());
    }

    private PlatformAiApprovalService service(SqlSession sqlSession) {
        return new PlatformAiApprovalService(sqlSession.getMapper(PlatformAiApprovalMapper.class),
                sqlSession.getMapper(PlatformAiConnectionMapper.class), cipher, audit, new ObjectMapper());
    }

    private McpPlatformProtocolService protocol(McpPlatformCapabilityInvocationPort invocations) {
        return new McpPlatformProtocolFixture()
                .invocations(invocations)
                .approvals(service)
                .objectMapper(new ObjectMapper())
                .audit(audit)
                .build();
    }

    private static ConnectionIdentity identity(long connection, long user) {
        var owner = actor(user);
        return new ConnectionIdentity(connection, "CODEX", new PlatformAuthenticatedSession(
                owner.user(), "pai_" + connection, owner.expiresAt(), owner.roles(),
                owner.permissions(), owner.permissionGrants()), false);
    }

    private static PlatformAuthenticatedSession actor(long user) {
        return new PlatformAuthenticatedSession(new PlatformPrincipal(user, "operator", "Operator"), "session",
                LocalDateTime.now().plusDays(1), List.of("OPERATOR"), List.of("platform:read", "capability:invoke"),
                List.of(new PlatformPermissionGrant("platform:read", "PROJECT", "orders"),
                        new PlatformPermissionGrant("capability:invoke", "PROJECT", "orders")));
    }
}
