package com.enterprise.ai.control.pageworkbench.application;

import com.enterprise.ai.common.capability.ProjectModuleCatalog.Assignment;
import com.enterprise.ai.control.pageworkbench.persistence.PageModuleMapper;
import com.enterprise.ai.control.pageworkbench.persistence.PageSemanticMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class PageModuleAssignmentsTest {
    private TransactionTemplate tx;
    private PageModuleAssignments pages;
    private PageSemanticMapper semanticPages;
    private JdbcTemplate db;

    @BeforeEach void setup() throws Exception {
        var data = new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
        db = new JdbcTemplate(data);
        db.execute("""
                CREATE TABLE control_project_page(id bigint primary key, project_id bigint, project_code varchar(30),
                  page_key varchar(70), name varchar(100), lifecycle_status varchar(20), route_pattern varchar(80),
                  component_path varchar(128), module_key varchar(70), module_name varchar(70),
                  formal_module_key varchar(64), module_refs_json varchar(4096),
                  module_revision bigint not null default 0, updated_at timestamp)
                """);
        db.execute("""
                INSERT INTO control_project_page(id,project_id,project_code,page_key,name,lifecycle_status,route_pattern,module_key)
                VALUES (1,7,'shop','admin','订单履约','ACTIVE','/order','legacy'),
                (2,7,'shop','mall','我的订单','ACTIVE','/order','legacy'),
                (3,8,'other','foreign','其他系统','ACTIVE','/order','legacy'),
                (4,7,'shop','gone','已归档','ARCHIVED','/prior',null)
                """);
        db.execute("CREATE TABLE control_page_action(page_id bigint, project_id bigint, project_code varchar(30), status varchar(20))");
        db.execute("INSERT INTO control_page_action VALUES (1,7,'shop','ACTIVE'), (1,7,'shop','ARCHIVED'), (1,8,'other','ACTIVE')");
        var config = new Configuration();
        config.setMapUnderscoreToCamelCase(true);
        config.addMapper(PageModuleMapper.class);
        config.addMapper(PageSemanticMapper.class);
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(data);
        factory.setConfiguration(config);
        var mapper = new SqlSessionTemplate(factory.getObject()).getMapper(PageModuleMapper.class);
        semanticPages = new SqlSessionTemplate(factory.getObject()).getMapper(PageSemanticMapper.class);
        pages = new PageModuleAssignments(mapper, new ObjectMapper());
        tx = new TransactionTemplate(new DataSourceTransactionManager(data));
    }

    @Test void semanticLookupsBatchOnlyTheRequestedCurrentProjectPagesAndPreserveAmbiguousRoutes() {
        assertEquals(2, semanticPages.active(7, "shop").size());
        assertEquals(2, semanticPages.matching(7, "shop", Set.of(), Set.of("/order")).size());
        var matching = semanticPages.matching(7, "shop", Set.of("admin", "foreign", "gone"), Set.of("/prior"));
        assertEquals(1, matching.size());
        assertEquals("订单履约", matching.get(0).title());
        assertEquals("admin", matching.get(0).pageKey());
        assertEquals("/order", matching.get(0).routePattern());
        assertTrue(semanticPages.matching(7, "other", Set.of("admin"), Set.of()).isEmpty());
        assertTrue(semanticPages.matching(7, "shop", Set.of(), Set.of()).isEmpty());
    }

    private void assign(Assignment... assignments) {
        tx.executeWithoutResult(status -> pages.assign(7L, "shop", List.of(assignments), Set.of("orders", "sales")));
    }

    private Assignment move(long id, long revision) {
        return new Assignment("PAGE", id, "orders", List.of("sales"), revision);
    }

    @Test void archiveReadWaitsForCommittedPageLinksAndIncludesRetainedReferences() {
        db.update("UPDATE control_project_page SET formal_module_key='foreign' WHERE id=3");
        db.update("UPDATE control_project_page SET module_refs_json='[\"sales\"]' WHERE id=4");
        db.update("UPDATE control_project_page SET formal_module_key='orders' WHERE id=1");
        tx.executeWithoutResult(t -> {
            assertTrue(pages.inUse(7, "shop", "orders"));
            assertTrue(pages.inUse(7, "shop", "sales"));
            assertFalse(pages.inUse(7, "shop", "foreign"));
            assertFalse(pages.inUse(7, "shop", "legacy"));
        });
    }

    @Test void pageKeyDistinguishesSameRouteAndLegacySyncCannotOverwriteAnExplicitClassification() {
        var list = pages.list(7, "shop");
        assertEquals(List.of("admin", "mall"), list.stream().map(PageModuleAssignments.Page::pageKey).toList());
        assertEquals(1, list.get(0).actionCount());
        assertEquals(0, list.get(1).actionCount());
        assertNull(list.get(0).primary());
        assign(move(1, 0));
        db.execute("UPDATE control_project_page SET module_key='other-source' WHERE id=1");
        var assigned = pages.list(7, "shop").get(0);
        assertEquals("other-source", assigned.legacyModuleKey());
        assertEquals("orders", assigned.primary());
        assertEquals(java.util.Map.of("admin", "orders"), pages.primary(7, "shop"));
        assertEquals(List.of("sales"), assigned.references());
        assertEquals(1, assigned.revision());
        assign(new Assignment("PAGE", 1L, null, List.of(), 1L));
        var cleared = pages.list(7, "shop").get(0);
        assertNull(cleared.primary());
        assertEquals(2, cleared.revision());
        assertTrue(cleared.references().isEmpty());
    }

    @Test void staleArchivedOrForeignTargetRollsBackTheWholeBatch() {
        for (var invalid : List.of(move(2, 9), move(3, 0), move(4, 0))) {
            var error = assertThrows(ResponseStatusException.class, () -> assign(invalid, move(1, 0)));
            assertEquals(409, error.getStatusCode().value());
            assertEquals(0, pages.list(7, "shop").get(0).revision());
        }
    }

    @Test void refusesAmbiguousReferencesAndNonPageKinds() {
        for (var invalid : List.of(new Assignment("PAGE",1L,"orders",List.of("orders"),0L),
                new Assignment("PAGE",1L,null,List.of("missing"),0L),
                new Assignment("PAGE",1L,null,List.of("sales","sales"),0L),
                new Assignment("HTTP_API",1L,"sales",List.of(),0L))) {
            var error = assertThrows(ResponseStatusException.class, () -> assign(invalid));
            assertEquals(400, error.getStatusCode().value());
        }
        assertThrows(ResponseStatusException.class, () -> assign(move(1,0),move(1,0)));
    }
}
