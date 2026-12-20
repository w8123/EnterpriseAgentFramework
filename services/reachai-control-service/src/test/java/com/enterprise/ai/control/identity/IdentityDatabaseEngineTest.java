package com.enterprise.ai.control.identity;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.enterprise.ai.common.testing.DatabaseFixture;
import com.enterprise.ai.control.a2a.infrastructure.persistence.A2aRateLimitMapper;
import com.enterprise.ai.database.DatabaseAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.time.LocalDateTime;
import java.util.concurrent.ThreadLocalRandom;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "REACHAI_DB_TEST_SCHEMA", matches = DatabaseFixture.SCHEMAS)
class IdentityDatabaseEngineTest {
    @Test
    void repeatedRevocationsKeepHistoryAndDoNotAllowConcurrentActiveOwners() throws Exception {
        var source = DatabaseFixture.source();
        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.setDatabaseId(new DatabaseAutoConfiguration().reachAiDatabaseIdProvider().getDatabaseId(source));
        config.addMapper(RuntimeUserMappingMapper.class);
        config.addMapper(A2aRateLimitMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setConfiguration(config);
        try (var session = factory.getObject().openSession(false)) {
            var mapper = session.getMapper(RuntimeUserMappingMapper.class);
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(session.getConnection(),true));
            long user = ThreadLocalRandom.current().nextLong(1_000_000,Long.MAX_VALUE);
            for (int i=0; i<3; i++) {
                var record = new RuntimeUserMappingEntity();
                record.setTenantId("验证");
                record.setPlatformUserId(user);
                record.setRuntimeUserId("测试账号" + i);
                record.setStatus("ACTIVE");
                record.setActiveMarker(1);
                mapper.insert(record);
                assertNotNull(record.getId());
                assertEquals("测试账号" + i, mapper.selectById(record.getId()).getRuntimeUserId());
                if (i < 2) {
                    record.setActiveMarker(null);
                    record.setStatus("DELETED");
                    record.setDeletedAt(LocalDateTime.now());
                    assertEquals(1,mapper.updateById(record));
                }
            }
            assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM control_runtime_user_mapping WHERE platform_user_id=? AND active_marker IS NULL",Integer.class,user));
            var rate = session.getMapper(A2aRateLimitMapper.class);
            var minute = LocalDateTime.now().withNano(0);
            rate.increment(user,user,minute);
            rate.increment(user,user,minute);
            assertEquals(2,rate.current(user,user,minute));
            assertThrows(DuplicateKeyException.class, () -> jdbc.update("""
                    INSERT INTO control_runtime_user_mapping(tenant_id,platform_user_id,runtime_user_id,status,active_marker)
                    VALUES('验证',?,'竞争账号','ACTIVE',1)
                    """,user));
            session.rollback(true);
        }
    }
}
