package com.enterprise.ai.agent.registry;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.enterprise.ai.common.testing.DatabaseFixture;
import com.enterprise.ai.database.DatabaseAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.LocalDateTime;
import java.util.concurrent.ThreadLocalRandom;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "REACHAI_DB_TEST_SCHEMA", matches = DatabaseFixture.SCHEMAS)
class ProjectHeartbeatDatabaseEngineTest {
    @Test
    void repeatedWritePreservesExistingRecord() throws Exception {
        var source = DatabaseFixture.source();
        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.setDatabaseId(new DatabaseAutoConfiguration().reachAiDatabaseIdProvider().getDatabaseId(source));
        config.addMapper(ProjectInstanceMapper.class);
        config.addMapper(CapabilitySyncLogMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setConfiguration(config);
        try (var session = factory.getObject().openSession(false)) {
            var mapper = session.getMapper(ProjectInstanceMapper.class);
            var now = LocalDateTime.now().withNano(0);
            var item = new ProjectInstanceEntity();
            item.setProjectId(ThreadLocalRandom.current().nextLong(1000000, Long.MAX_VALUE));
            item.setProjectCode("test" + item.getProjectId());
            item.setInstanceId("test");
            item.setBaseUrl("https://example.invalid/test");
            item.setMetadataJson("{\"name\":\"实例\"}");
            item.setCreatedAt(now);
            item.setLastHeartbeatAt(now);
            item.setUpdatedAt(now);
            mapper.upsertHeartbeat(item);
            assertEquals(1, mapper.updateStatus(item.getProjectCode(), "test", "DISABLED", now));
            item.setUpdatedAt(now.minusMinutes(1));
            item.setLastHeartbeatAt(now.minusMinutes(1));
            mapper.upsertHeartbeat(item);
            var result = mapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<ProjectInstanceEntity>()
                    .eq("project_code", item.getProjectCode()).eq("instance_id", "test"));
            assertEquals("DISABLED", result.getStatus());
            assertEquals(now, result.getLastHeartbeatAt());
            assertTrue(result.getMetadataJson().contains("实例"));
            var callbacks = session.getMapper(CapabilitySyncLogMapper.class);
            callbacks.recordVerifiedCallback(item.getProjectId(), item.getProjectCode(), item.getBaseUrl(), "实例", "python", "sync-1");
            assertNotNull(callbacks.lastVerifiedCallback(item.getProjectId(), item.getBaseUrl()));
            assertNull(callbacks.lastVerifiedCallback(item.getProjectId(), item.getBaseUrl().toUpperCase(java.util.Locale.ROOT)));
            session.rollback(true);
        }
    }
}
