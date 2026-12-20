package com.enterprise.ai.runtime.automation;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.enterprise.ai.common.testing.DatabaseFixture;
import com.enterprise.ai.database.DatabaseAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.ThreadLocalRandom;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "REACHAI_DB_TEST_SCHEMA", matches = DatabaseFixture.SCHEMAS)
class AutomationDatabaseEngineTest {
    @Test
    void onlyOneSchedulerClaimsThePersistedOccurrence() throws Exception {
        var source = DatabaseFixture.source();
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(source);
        String count = "SELECT COUNT(*) FROM runtime_scheduler_task";
        assertEquals(0, jdbc.queryForObject(count, Integer.class), "requires an empty isolated task queue");
        RuntimeAutomationClusterClockTest.verifyClusterClock(source);
        assertEquals(0, jdbc.queryForObject(count, Integer.class));
    }

    @Test
    void utcClockAndExpiredLeaseTransferUseRealMapperSql() throws Exception {
        var source = DatabaseFixture.source();
        var config = new MybatisConfiguration();
        config.setDatabaseId(new DatabaseAutoConfiguration().reachAiDatabaseIdProvider().getDatabaseId(source));
        config.addMapper(RuntimeAutomationExecutionSlotMapper.class);
        config.addMapper(RuntimeAutomationOccurrenceMapper.class);
        config.addMapper(RuntimeAutomationMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setConfiguration(config);
        factory.setDataSource(source);
        try (var session = factory.getObject().openSession(false)) {
            var slots = session.getMapper(RuntimeAutomationExecutionSlotMapper.class);
            var now = session.getMapper(RuntimeAutomationOccurrenceMapper.class).databaseUtcNow();
            assertTrue(Math.abs(java.time.Duration.between(LocalDateTime.now(ZoneOffset.UTC),now).toSeconds()) < 90);
            var plans = session.getMapper(RuntimeAutomationMapper.class);
            var filter = new RuntimeAutomationMapper.Filter("test-clock", null, null, null, null, null, null, true);
            assertEquals(0, plans.countPage(filter));
            assertTrue(plans.page(filter, 10, 0).isEmpty());
            assertEquals(0, plans.updateFireTimes(-1L, now, now));
            long task = ThreadLocalRandom.current().nextLong(1_000_000,Long.MAX_VALUE - 3);
            slots.tryAcquire(task,0,task+1,"实例甲","lease-a",now.plusMinutes(5));
            slots.tryAcquire(task,0,task+2,"实例乙","lease-b",now.plusMinutes(5));
            assertEquals(1, slots.owns(task,0,task+1,"lease-a"));
            assertEquals(0, slots.owns(task,0,task+2,"lease-b"));
            assertEquals(1, slots.renew(task,0,task+1,"lease-a",now.minusMinutes(1)));
            slots.tryAcquire(task,0,task+2,"实例乙","lease-b",now.plusMinutes(5));
            assertEquals(1, slots.owns(task,0,task+2,"lease-b"));
            assertEquals(0, slots.release(task,0,task+1,"lease-a"));
            assertEquals(1, slots.release(task,0,task+2,"lease-b"));
            session.rollback(true);
        }
    }
}
