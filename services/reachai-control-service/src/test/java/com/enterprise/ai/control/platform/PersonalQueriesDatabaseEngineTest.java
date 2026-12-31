package com.enterprise.ai.control.platform;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.enterprise.ai.common.testing.DatabaseFixture;
import com.enterprise.ai.control.memory.PersonalMemoryGroupService;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.memory.PersonalMemoryMapper;
import com.enterprise.ai.control.memory.PersonalMemoryService;
import com.enterprise.ai.control.memory.PersonalMemoryWriteGuard;
import com.enterprise.ai.database.DatabaseAutoConfiguration;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** Read-only syntax and mapper checks against the explicitly selected MySQL or DM8 test schema. */
@EnabledIfEnvironmentVariable(named = "REACHAI_DB_TEST_SCHEMA", matches = DatabaseFixture.SCHEMAS)
class PersonalQueriesDatabaseEngineTest {
    @Test
    void idleAndPagedMemoryQueriesAcceptAbsentSyntheticIdentities() throws Exception {
        var source = DatabaseFixture.source();
        var actor = UUID.randomUUID().toString();
        var conversations = new PersonalConversationService(new JdbcTemplate(source),null,null,null);
        assertFalse(conversations.appearsIdle("embed-" + actor.replace("-", ""), 1L));
        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.setDatabaseId(new DatabaseAutoConfiguration().reachAiDatabaseIdProvider().getDatabaseId(source));
        config.addMapper(PersonalMemoryMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setConfiguration(config);
        try (var session = factory.getObject().openSession(false)) {
            var memory = new PersonalMemoryService(session.getMapper(PersonalMemoryMapper.class),
                    mock(PersonalMemoryGroupService.class), new ObjectMapper(), mock(PersonalMemoryWriteGuard.class), null, null, null, 1_000);
            var owner = new PersonalMemoryPrincipal(actor, actor, 1L, "test", "test");
            assertTrue(memory.list(owner, "personal", null, null, null, 10, 5).items().isEmpty());
        }
    }
}
