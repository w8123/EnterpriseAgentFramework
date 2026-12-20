package com.enterprise.ai.model.catalog;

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
class CatalogSnapshotDatabaseEngineTest {
    @Test
    void repeatedWritePreservesExistingRecord() throws Exception {
        var source = DatabaseFixture.source();
        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.setDatabaseId(new DatabaseAutoConfiguration().reachAiDatabaseIdProvider().getDatabaseId(source));
        config.addMapper(ModelCatalogSnapshotMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setConfiguration(config);
        try (var session = factory.getObject().openSession(false)) {
            var mapper = session.getMapper(ModelCatalogSnapshotMapper.class);
            var now = LocalDateTime.now().withNano(0);
            var item = new ModelCatalogSnapshotEntity();
            item.setSourceId(ThreadLocalRandom.current().nextLong(1000000, Long.MAX_VALUE));
            item.setSourceUrl("https://example.invalid/test");
            item.setContentSha256("f".repeat(64));
            var content = "验证长文本".repeat(5000);
            item.setContentSizeBytes(content.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
            item.setNormalizedContent(content);
            item.setParserVersion("test");
            item.setFetchedAt(now);
            item.setCreatedAt(now);
            mapper.insertOrResolve(item);
            Long first = item.getId();
            assertNotNull(first);
            item.setId(null);
            mapper.insertOrResolve(item);
            assertEquals(first, item.getId());
            assertEquals(content, mapper.selectById(first).getNormalizedContent());
            session.rollback(true);
        }
    }
}
