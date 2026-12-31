package com.enterprise.ai.control.memory;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.memory.PersonalMemoryService.QueryCommand;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.session.LocalCacheScope;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Single-threaded, in-memory H2. Exercise the actual owner, mapper, settings and link predicates. */
final class PersonalMemoryRetrievalFixture implements AutoCloseable {
    static final int K = 12;
    static final int CHARS = 6_000;
    static final ObjectMapper JSON = new ObjectMapper();
    static final String PROJECT = "local";
    static final PersonalMemoryPrincipal OWNER = identity(0);
    static final String PREFIX = "memory/retrieval-v1";
    static final LocalDateTime TIME = LocalDateTime.of(2025, 1, 1, 0, 0);

    static PersonalMemoryPrincipal identity(int number) {
        return PersonalMemoryPrincipal.business("tenant", "staff-" + number, number == 0 ? PROJECT : "peer-" + number);
    }

    static QueryCommand command(String question) {
        return new QueryCommand(question, null, K, CHARS, "session", "trace", "assistant", PROJECT);
    }

    final SingleConnectionDataSource source = new SingleConnectionDataSource(
            "jdbc:h2:mem:retrieval_" + UUID.randomUUID()
                    + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;QUERY_STATISTICS=TRUE;QUERY_STATISTICS_MAX_ENTRIES=1000",
            "sa", "", true);
    final JdbcTemplate jdbc = new JdbcTemplate(source);
    final PersonalMemoryService memories;
    final PersonalMemoryIdentityLinkLookup links;
    final PersonalMemorySharedQueryService shared;
    final PersonalMemoryRecallService recall;
    final PersonalMemorySettingsService settings;
    private final List<Object[]> rows = new ArrayList<>();
    private final PersonalMemoryGroupService groups;
    private record GroupKey(PersonalMemoryPrincipal owner, PersonalMemoryScope scope, String kind) { }
    private final Map<GroupKey, Long> groupIds = new java.util.HashMap<>();

    PersonalMemoryRetrievalFixture(int peers) throws Exception { this(peers,null); }

    PersonalMemoryRetrievalFixture(int peers, PersonalMemoryKnowledgeQueryClient projection) throws Exception {
        new ResourceDatabasePopulator(new ClassPathResource(PREFIX + ".sql")).execute(source);
        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.setLocalCacheScope(LocalCacheScope.STATEMENT);
        config.addMapper(PersonalMemoryMapper.class);
        config.addMapper(PersonalMemoryGroupMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setConfiguration(config);
        factory.setDataSource(source);
        var session = new SqlSessionTemplate(factory.getObject());
        var mapper = session.getMapper(PersonalMemoryMapper.class);
        var catalog = new DefaultListableBeanFactory();
        catalog.registerSingleton("catalog", (PersonalMemoryProjectCatalog) List::of);
        groups = new PersonalMemoryGroupService(session.getMapper(PersonalMemoryGroupMapper.class), mapper,
                catalog.getBeanProvider(PersonalMemoryProjectCatalog.class));
        var guard = new PersonalMemoryWriteGuard(jdbc);
        groups.useGuard(guard);
        memories = new PersonalMemoryService(mapper, groups, JSON, guard, null, projection, null, 1_000);
        settings = new PersonalMemorySettingsService(jdbc, guard);
        links = new PersonalMemoryIdentityLinkLookup(jdbc, settings, "default");
        shared = new PersonalMemorySharedQueryService(memories, links);
        recall = new PersonalMemoryRecallService(memories, shared, K, CHARS);
        for (int n = 0; n <= peers; n++) {
            String app = n == 0 ? PROJECT : "peer-" + n;
            jdbc.update("INSERT INTO control_business_user VALUES (?, 'tenant', 'ACTIVE')", n + 1);
            jdbc.update("INSERT INTO control_external_user_binding VALUES (?, 'tenant', ?, ?, ?, 'ACTIVE')",
                    n + 1, n + 1, app, identity(n).runtimeUserId());
            if (n > 0) jdbc.update("""
                    INSERT INTO control_personal_memory_identity_link
                    VALUES (?, 'tenant', 1, ?, 1, ?, 'local', 'staff-0', ?, ?, 'ACTIVE', 1)
                    """, n, n + 1, n + 1, app, identity(n).runtimeUserId());
        }
        if (links.linkedOwners(OWNER).size() != peers) throw new AssertionError("fixture link count");
    }

    void add(long id, PersonalMemoryPrincipal person, String project, String kind, String title, String body,
             String tag, String semanticKey) throws Exception {
        var scope = PersonalMemoryScope.of(project);
        long group = groupIds.computeIfAbsent(new GroupKey(person, scope, PersonalMemoryGroupService.kindFor(kind)),
                key -> groups.targetGroupId(person, scope, null, kind));
        rows.add(new Object[]{id, "key-" + id, UUID.randomUUID().toString(), person.tenantId(), person.ownerDomain(),
                person.runtimeUserId(), scope.key(), project, group, kind, title, body,
                PersonalMemoryService.sha256(body), tag == null ? null : JSON.writeValueAsString(List.of(tag)),
                semanticKey, TIME.plusSeconds(id), TIME.plusSeconds(id)});
        if (rows.size() >= 500) flush();
    }

    void flush() {
        if (rows.isEmpty()) return;
        jdbc.batchUpdate("""
                INSERT INTO control_personal_memory
                (id, memory_key, revision_key, tenant_id, owner_domain, owner_id, scope_key, project_code,
                 group_id, memory_type, title, content, content_sha256, tags_json, semantic_key, created_at, updated_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, rows);
        rows.clear();
    }

    /** Server measurements are SQL executions and returned rows, not optimizer scan estimates. */
    long[] counts() {
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(execution_count),0), COALESCE(SUM(cumulative_row_count),0),
                       COALESCE(SUM(CASE WHEN LOWER(sql_statement) LIKE '%from control_personal_memory %'
                                        THEN cumulative_row_count ELSE 0 END),0)
                FROM information_schema.query_statistics
                WHERE LOWER(TRIM(sql_statement)) LIKE 'select%' AND LOWER(sql_statement) LIKE '%control_%'
                      AND LOWER(sql_statement) NOT LIKE '%query_statistics%'
                """, (rs, n) -> new long[]{rs.getLong(1), rs.getLong(2), rs.getLong(3)});
    }

    static String resource(String suffix) throws Exception {
        return new ClassPathResource(PREFIX + suffix).getContentAsString(StandardCharsets.UTF_8);
    }

    List<Map<String,Object>> auto(String question) {
        var context = recall.recall(OWNER, Map.of("message", question, "projectCode", PROJECT,
                "sessionId","session","traceId","trace","agentId","assistant"));
        @SuppressWarnings("unchecked")
        var hits = (List<Map<String,Object>>) context.getOrDefault("memories", List.of());
        return hits;
    }

    @Override public void close() { source.destroy(); }
}
