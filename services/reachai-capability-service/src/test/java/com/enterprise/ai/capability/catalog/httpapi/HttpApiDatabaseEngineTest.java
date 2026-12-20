package com.enterprise.ai.capability.catalog.httpapi;

import com.enterprise.ai.common.testing.DatabaseFixture;
import com.enterprise.ai.database.DatabaseAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.assertEquals;

@EnabledIfEnvironmentVariable(named = "REACHAI_DB_TEST_SCHEMA", matches = DatabaseFixture.SCHEMAS)
class HttpApiDatabaseEngineTest {
    @Test
    void currentSourceFilterUsesSupportedContractComparison() throws Exception {
        var source = DatabaseFixture.source();
        String vendor = new DatabaseAutoConfiguration().reachAiDatabaseIdProvider().getDatabaseId(source);
        var jdbc = new JdbcTemplate(source);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM capability_http_api_asset WHERE project_id = -1 AND "
                + HttpApiCatalogService.sourcePredicate(vendor), Integer.class));
    }
}
