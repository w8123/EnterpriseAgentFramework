package com.enterprise.ai.model.service;

import static org.junit.jupiter.api.Assertions.*;

import com.enterprise.ai.database.DatabaseVendor;
import com.enterprise.ai.database.SchemaManager;
import com.enterprise.ai.model.instance.*;
import com.enterprise.ai.model.price.ModelInstancePriceEntity;
import com.enterprise.ai.model.price.ModelInstancePriceMapper;
import com.enterprise.ai.model.runtime.OpenAiCompatibleStreamParser;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.*;

import java.math.BigDecimal;
import java.util.*;

class ModelMeterTest {
    private static final List<String> MODEL_DDL =
            List.of("model_invocation", "model_project_limit").stream()
                    .map(new SchemaManager(DatabaseVendor.MYSQL)::mysqlTableDdl).toList();

    @Test
    void absentUsageIsUnpricedButReportedZeroHasZeroCost() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var db = new JdbcTemplate(ds);
        MODEL_DDL.forEach(db::execute);
        var prices = org.mockito.Mockito.mock(ModelInstancePriceMapper.class);
        var price = new ModelInstancePriceEntity();
        price.setInputPricePerMillion(BigDecimal.ONE);
        price.setOutputPricePerMillion(BigDecimal.TEN);
        price.setCurrency("CNY");
        org.mockito.Mockito.when(prices.selectById("chat")).thenReturn(price);
        var meter = new ModelMeter(db, new TransactionTemplate(new DataSourceTransactionManager(ds)), prices);
        var model = ModelInstanceRuntime.builder().id("chat").modelType("LLM").revision("r1")
                .defaultOptions(Map.of()).build();
        var json = new ObjectMapper();
        var reported = json.createObjectNode();
        reported.putObject("usage").put("prompt_tokens", 0).put("completion_tokens", 0);
        for (var node : List.of(json.createObjectNode(), reported)) {
            meter.measure(model, "chat", 1, () -> ChatResponse.builder()
                    .usage(OpenAiCompatibleStreamParser.parseUsage(node)).build());
        }
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM model_invocation WHERE call_state='OK'"
                + " AND input_units IS NULL AND output_units IS NULL AND estimated_cost IS NULL", Integer.class));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM model_invocation WHERE call_state='OK'"
                + " AND input_units=0 AND output_units=0 AND estimated_cost=0", Integer.class));
    }

    @Test
    void signedApplicationBillingSeparatesBudgetsAndRejectsOtherScopes() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var db = new JdbcTemplate(ds);
        MODEL_DDL.forEach(db::execute);
        var meter = new ModelMeter(db, new TransactionTemplate(new DataSourceTransactionManager(ds)), null);
        var voice = ModelInstanceRuntime.builder().id("speech").modelType("TTS").revision("r1")
                .defaultOptions(Map.of("reachai", Map.of("unitPrice", 0.02))).build();
        meter.save(new ModelMeter.Limit("AGENT:hr", 0, 0, 0, 1, BigDecimal.ZERO, "CNY", "BLOCK"));
        var req = new MockHttpServletRequest("POST", "/model/media");
        req.addHeader(com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders.CALLER,
                com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders.CALLER_RUNTIME);
        var input = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode()
                .put("projectCode","AGENT:hr").put("callSource","AGENT");
        ModelMeter.Call.attach(req, input);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));
        try {
            assertTrue(ModelMeter.Call.current().independent());
            assertEquals("done", meter.measure(voice, "tts", 1, () -> "done"));
            assertThrows(ModelMeter.QuotaExceeded.class, () -> meter.measure(voice, "tts", 1, () -> "extra"));
            assertThrows(IllegalArgumentException.class, () -> ModelMeter.Call.attach(req,input.put("callSource","WORKFLOW")));
            ModelMeter.Call.attach(req,input.put("projectCode","WORKFLOW:hr"));
            assertThrows(com.enterprise.ai.common.exception.BizException.class,
                    () -> meter.measure(voice, "tts", 1, () -> "unbudgeted"));
            assertThrows(com.enterprise.ai.common.exception.BizException.class,
                    () -> meter.save(new ModelMeter.Limit("WORKFLOW:hr", 0, 0, 0, 2, BigDecimal.ZERO, "CNY", "WARN")));
            assertThrows(com.enterprise.ai.common.exception.BizException.class,
                    () -> meter.save(new ModelMeter.Limit("WORKFLOW:hr", 0, 10, 0, 0, BigDecimal.TEN, "CNY", "BLOCK")));
            meter.save(new ModelMeter.Limit("WORKFLOW:hr", 0, 0, 0, 2, BigDecimal.ZERO, "CNY", "BLOCK"));
            assertEquals("ok",meter.measure(voice, "tts", 1, () -> "ok"));
            assertEquals(2,db.queryForObject("select count(distinct project_code) from model_invocation",Integer.class));
            assertThrows(com.enterprise.ai.common.exception.BizException.class, () ->
                    meter.measure(voice.toBuilder().projectCode("erp").build(),"tts",1,() -> "invalid scope"));
            var sdk = new MockHttpServletRequest("POST","/internal/model/project-media");
            assertThrows(IllegalArgumentException.class,() -> ModelMeter.Call.attach(sdk,input));
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    void migrationAccountingQuotaAndConfigurationChanges() {
        var ds =
                new DriverManagerDataSource(
                        "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
                        "sa",
                        "");
        var db = new JdbcTemplate(ds);
        MODEL_DDL.forEach(db::execute);
        var meter =
                new ModelMeter(
                        db, new TransactionTemplate(new DataSourceTransactionManager(ds)), null);
        var voice =
                ModelInstanceRuntime.builder()
                        .id("speech")
                        .modelType("TTS")
                        .projectCode("orders")
                        .revision("original")
                        .defaultOptions(Map.of("reachai", Map.of("unitPrice", 0.02)))
                        .build();
        meter.save(
                new ModelMeter.Limit("orders", 0, 0, 1, 0, new BigDecimal("0.06"), "CNY", "BLOCK"));
        var request = new MockHttpServletRequest("POST", "/model/chat/probe");
        ModelMeter.Call.attach(request, null);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            assertEquals(
                    "done",
                    meter.measure(
                            voice,
                            "tts",
                            3,
                            () -> {
                                assertThrows(
                                        ModelMeter.QuotaExceeded.class,
                                        () -> meter.measure(voice, "tts", 2, () -> "nested"));
                                return "done";
                            }));
            assertThrows(
                    ModelMeter.QuotaExceeded.class,
                    () -> meter.measure(voice, "tts", 1, () -> "extra"));
            var times = new HashMap<String, Map<String, Long>>();
            assertEquals("OK", meter.tests(Map.of("speech", "original"), times).get("speech").get("tts"));
            assertNotNull(times.get("speech").get("tts"));
            times.clear();
            assertTrue(meter.tests(Map.of("speech", "changed"), times).isEmpty());
            assertTrue(times.isEmpty());
            assertEquals(1, meter.summary(7).size());
            assertEquals(
                    0,
                    new BigDecimal("0.06")
                            .compareTo((BigDecimal) meter.summary(7).get(0).get("cost")));
            assertFalse(
                    ModelRoutingService.isRetryableFailoverError(new ModelMeter.QuotaExceeded()));
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    void capabilityAndVectorSpaceMustSurviveFailover() {
        var main =
                ModelInstanceRuntime.builder()
                        .id("a")
                        .modelType("LLM")
                        .capabilities(Set.of("vision"))
                        .build();
        var text = main.toBuilder().id("b").capabilities(Set.of("chat")).build();
        var vision = main.toBuilder().id("c").build();
        var req =
                ChatRequest.builder()
                        .messages(
                                List.of(
                                        ChatRequest.ChatMessage.builder()
                                                .role("user")
                                                .imageUrls(List.of("https://example.org/photo"))
                                                .build()))
                        .build();
        assertEquals(
                List.of(main, vision),
                ModelRoutingService.eligible(List.of(main, text, vision), req, false));
        var vector = main.toBuilder().modelType("EMBEDDING").modelName("encoder-a").build();
        assertFalse(
                ModelFeatures.compatible(
                        vector, vector.toBuilder().modelName("encoder-b").build()));
        assertFalse(
                ModelFeatures.accepts(
                        vision.toBuilder()
                                .defaultOptions(
                                        Map.of("reachai", Map.of("disable", List.of("vision"))))
                                .build(),
                        Set.of("vision"),
                        false));
    }
}
