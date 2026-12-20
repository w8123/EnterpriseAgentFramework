package com.enterprise.ai.control.mcp.infrastructure.persistence;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.enterprise.ai.common.testing.DatabaseFixture;
import com.enterprise.ai.database.DatabaseAutoConfiguration;
import com.enterprise.ai.database.SchemaManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "REACHAI_DB_TEST_SCHEMA", matches = DatabaseFixture.SCHEMAS)
class PublicationDatabaseEngineTest {
    @Test
    void revisionFingerprintMatchesEntireUtf8Body() throws Exception {
        var source = DatabaseFixture.source();
        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.setDatabaseId(new DatabaseAutoConfiguration().reachAiDatabaseIdProvider().getDatabaseId(source));
        config.addMapper(McpPublicationRevisionMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setConfiguration(config);
        try (var session = factory.getObject().openSession(false)) {
            long id = ThreadLocalRandom.current().nextLong(1_000_000, Long.MAX_VALUE);
            String body = "[\"" + "工具".repeat(10_000) + "\"]";
            try (var insert = session.getConnection().prepareStatement("""
                    INSERT INTO control_mcp_publication_revision(publication_id,revision_no,tools_snapshot_json,published_at)
                    VALUES(?,1,?,CURRENT_TIMESTAMP)
                    """)) {
                insert.setLong(1, id);
                insert.setString(2, body);
                insert.executeUpdate();
            }
            var mapper = session.getMapper(McpPublicationRevisionMapper.class);
            var revisions = mapper.referenceMetadata(List.of(id), 1);
            assertEquals(1, revisions.size());
            assertEquals(SchemaManager.sha256(body), revisions.get(0).getSnapshotFingerprint());
            session.rollback(true);
        }
    }
}
