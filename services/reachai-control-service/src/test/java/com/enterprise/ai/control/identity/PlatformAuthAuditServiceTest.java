package com.enterprise.ai.control.identity;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlatformAuthAuditServiceTest {

    @Test
    void recordsActorSessionAndOnlyCallerSuppliedSafeDetails() {
        PlatformAuthAuditEventMapper mapper = mock(PlatformAuthAuditEventMapper.class);
        PlatformAuthAuditService service = new PlatformAuthAuditService(mapper, new ObjectMapper());
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(7L);
        PlatformAuthenticatedSession actor = new PlatformAuthenticatedSession(
                PlatformPrincipal.fromUser(user), "pls_7", null, List.of(), List.of(), List.of());

        service.record(actor, "PLATFORM_AUTH_PROVIDER_SAVED", "AUTH_PROVIDER", "1",
                Map.of("providerCode", "LOCAL", "status", "ACTIVE"));

        ArgumentCaptor<PlatformAuthAuditEventEntity> captor = ArgumentCaptor.forClass(PlatformAuthAuditEventEntity.class);
        verify(mapper).insert(captor.capture());
        PlatformAuthAuditEventEntity event = captor.getValue();
        assertTrue(event.getDetailsJson().contains("providerCode"));
        assertFalse(event.getDetailsJson().contains("configJson"));
        assertTrue(event.getActorSessionId().equals("pls_7"));
    }

    @Test
    void textBoundaryUsesSerializedUtf8BytesNotJavaLength() throws Exception {
        var json = new ObjectMapper();
        int overhead = json.writeValueAsString(Map.of("label", "")).getBytes(UTF_8).length;
        String value = "查".repeat((65_535 - overhead) / 3) + "a".repeat((65_535 - overhead) % 3);
        var rows = new ArrayList<PlatformAuthAuditEventEntity>();
        var mapper = capturing(rows);
        var service = new PlatformAuthAuditService(mapper, json);
        service.record(null, "UPDATE", "RESOURCE", "id", Map.of("label", value));
        assertEquals(1, rows.size());
        assertEquals(65_535, rows.get(0).getDetailsJson().getBytes(UTF_8).length);
        assertEquals(json.writeValueAsString(Map.of("label", value)), rows.get(0).getDetailsJson());
        rows.clear();
        service.record(null, "UPDATE", "RESOURCE", "id", Map.of("label", value + "a"));
        assertEquals(65_536, json.readTree(rows.get(rows.size() - 1).getDetailsJson())
                .at("/_auditParts/utf8Bytes").intValue());
    }

    @Test
    void largeReleaseHasOneSummaryAndAllDetailsRoundTripInOrder() throws Exception {
        var json = new ObjectMapper();
        var rows = new ArrayList<PlatformAuthAuditEventEntity>();
        var service = new PlatformAuthAuditService(capturing(rows), json);
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(42L);
        var actor = new PlatformAuthenticatedSession(
                PlatformPrincipal.fromUser(user), "session", null, List.of(), List.of(), List.of());
        var details = Map.of("enabled", true, "revision", 7, "allowProject", true,
                "operations", IntStream.range(0, 2_000)
                        .mapToObj(i -> Map.of("sourceRef", "app:lookup" + i, "label", "查询🚲\"\\\n".repeat(4),
                                "version", "c".repeat(64))).toList(),
                "applications", List.of(), "writeGrants", List.of(), "comment", "\\".repeat(35_000));
        String original = json.writeValueAsString(details);
        assertTrue(original.getBytes(UTF_8).length > 65_535);
        service.record(actor, "INTERNAL_TOOL_RELEASE", "PROJECT", "app", details);
        var main = rows.get(rows.size() - 1);
        assertEquals("INTERNAL_TOOL_RELEASE", main.getEventType());
        var summary = json.readTree(main.getDetailsJson());
        assertEquals(7, summary.get("revision").intValue());
        assertTrue(summary.get("enabled").booleanValue());
        var manifest = summary.get("_auditParts");
        assertEquals(2_000, manifest.at("/counts/operations").intValue());
        assertEquals(0, manifest.at("/counts/writeGrants").intValue());
        assertEquals(rows.size() - 1, manifest.get("partCount").intValue());
        assertEquals(original.getBytes(UTF_8).length, manifest.get("utf8Bytes").intValue());
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(original.getBytes(UTF_8))),
                manifest.get("sha256").textValue());
        var recovered = new StringBuilder();
        int index = 0;
        for (var row : rows) {
            assertEquals(42L, row.getActorUserId());
            assertEquals("session", row.getActorSessionId());
            assertEquals("PROJECT", row.getTargetType());
            assertEquals("app", row.getTargetId());
            assertEquals(main.getCreatedAt(), row.getCreatedAt());
            assertTrue(row.getDetailsJson().getBytes(UTF_8).length <= 65_535);
            if (row == main) continue;
            assertEquals("AUDIT_DETAILS_PART", row.getEventType());
            var part = json.readTree(row.getDetailsJson());
            assertEquals(main.getEventType(), part.get("eventType").textValue());
            assertEquals(manifest.get("groupId"), part.get("groupId"));
            assertEquals(manifest.get("partCount"), part.get("partCount"));
            assertEquals(++index, part.get("partNumber").intValue());
            recovered.append(part.get("fragment").textValue());
        }
        assertEquals(original, recovered.toString());
    }

    @Test
    void multipartAuditRollsBackOnMissingSummaryAndJoinsCallerTransaction() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        var db = new JdbcTemplate(ds);
        db.execute("create table events (kind varchar(96))");
        var tx = new DataSourceTransactionManager(ds);
        var mapper = mock(PlatformAuthAuditEventMapper.class);
        when(mapper.insert(any(PlatformAuthAuditEventEntity.class))).thenAnswer(call -> {
            String kind = call.<PlatformAuthAuditEventEntity>getArgument(0).getEventType();
            return "FAIL".equals(kind) ? 0 : db.update("insert into events(kind) values (?)", kind);
        });
        var proxy = new ProxyFactory(new PlatformAuthAuditService(mapper, new ObjectMapper()));
        var interceptor = new TransactionInterceptor();
        interceptor.setTransactionManager(tx);
        interceptor.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        proxy.addAdvice(interceptor);
        var service = (PlatformAuthAuditService) proxy.getProxy();
        var data = Map.of("payload", "a".repeat(80_000));
        assertThrows(IllegalStateException.class, () -> service.record(null, "FAIL", "TYPE", "id", data));
        assertEquals(0, db.queryForObject("select count(*) from events", Integer.class));
        new TransactionTemplate(tx).executeWithoutResult(status -> {
            service.record(null, "OK", "TYPE", "id", data);
            assertTrue(db.queryForObject("select count(*) from events", Integer.class) > 1);
            status.setRollbackOnly();
        });
        assertEquals(0, db.queryForObject("select count(*) from events", Integer.class));
    }

    private static PlatformAuthAuditEventMapper capturing(List<PlatformAuthAuditEventEntity> rows) {
        var mapper = mock(PlatformAuthAuditEventMapper.class);
        when(mapper.insert(any(PlatformAuthAuditEventEntity.class))).thenAnswer(call -> {
            rows.add(call.getArgument(0));
            return 1;
        });
        return mapper;
    }
}
