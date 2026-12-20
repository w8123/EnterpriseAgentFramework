package com.enterprise.ai.model.service;

import static org.junit.jupiter.api.Assertions.*;

import com.enterprise.ai.model.instance.*;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.*;

import java.math.BigDecimal;
import java.util.*;

class ModelMeterTest {
    @Test
    void migrationAccountingQuotaAndConfigurationChanges() {
        var ds =
                new DriverManagerDataSource(
                        "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
                        "sa",
                        "");
        new ResourceDatabasePopulator(
                        new ClassPathResource("reachai/schema/database/20261220.01.sql"))
                .execute(ds);
        var db = new JdbcTemplate(ds);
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
            assertEquals("OK", meter.tests(Map.of("speech", "original")).get("speech").get("tts"));
            assertTrue(meter.tests(Map.of("speech", "changed")).isEmpty());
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
