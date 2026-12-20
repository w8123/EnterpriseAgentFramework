package com.enterprise.ai.capability.catalog.enrichment;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.enterprise.ai.agent.capability.catalog.scan.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Classification and grouping lifecycle against baseline SQL and real Mapper/transaction boundaries. */
class CatalogEnrichmentPersistenceTest {
    JdbcTemplate jdbc;
    ScanProjectToolMapper observations;
    ScanModuleMapper modules;
    CatalogGroupMemberMapper members;
    ScanProjectMapper projects;
    DataSourceTransactionManager tx;
    CatalogSubjectResolver subjects;
    CapabilityCatalogGroupingService grouping;
    final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    @BeforeEach void database() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:enrichment_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        String baseline = Files.readString(Path.of("../../sql/initV2.sql"));
        for (String table : List.of("capability_scan_project", "capability_scan_module", "capability_scan_project_tool", "capability_catalog_group_member", "capability_catalog_classification_state")) {
            var match = Pattern.compile("(?is)CREATE TABLE(?: IF NOT EXISTS)? `?" + table + "`?\\s*\\(.*?;").matcher(baseline);
            assertTrue(match.find(), table);
            jdbc.execute(match.group().replaceAll("(?is)\\) ENGINE=.*?;", ");").replaceAll("(?i)CHARACTER SET \\w+|COLLATE \\w+", "")
                    .replaceAll("(?i)(KEY\\s+)`([^`]+)`", "$1`" + table + "_$2`").replaceAll("(?i)\\bJSON\\b", "LONGTEXT"));
            var additions = Pattern.compile("CALL add_col_if_absent\\('" + table + "',\\s*'([^']+)',\\s*'((?:''|[^'])*)'\\);", Pattern.DOTALL).matcher(baseline);
            while (additions.find()) jdbc.execute("ALTER TABLE `" + table + "` ADD COLUMN IF NOT EXISTS `" + additions.group(1) + "` "
                    + additions.group(2).replace("''", "'").replaceAll("(?i)\\s+AFTER\\s+`[^`]+`", "").replaceAll("(?i)\\bJSON\\b", "LONGTEXT"));
        }
        jdbc.update("INSERT INTO capability_scan_project(id,project_code,name,base_url) VALUES"
                + "(7,'orders','Orders','http://fixture.invalid'),(8,'other','Other','http://fixture.invalid')");
        var config = new MybatisConfiguration(); config.setMapUnderscoreToCamelCase(true);
        for (var mapper : List.of(ScanProjectMapper.class, ScanModuleMapper.class, ScanProjectToolMapper.class, CatalogGroupMemberMapper.class, CatalogClassificationStateMapper.class)) config.addMapper(mapper);
        var factory = new MybatisSqlSessionFactoryBean(); factory.setDataSource(ds); factory.setConfiguration(config);
        var session = new SqlSessionTemplate(factory.getObject());
        observations = session.getMapper(ScanProjectToolMapper.class); modules = session.getMapper(ScanModuleMapper.class); members = session.getMapper(CatalogGroupMemberMapper.class);
        projects = session.getMapper(ScanProjectMapper.class); subjects = mock(CatalogSubjectResolver.class);
        tx = new DataSourceTransactionManager(ds);
        grouping = transactional(new CapabilityCatalogGroupingService(modules, projects, observations, members,
                session.getMapper(CatalogClassificationStateMapper.class), json), tx);
    }

    @Test void sdkClassFallbackAndDeclaredModuleKeepTheirGroupsWhileScannerUsesItsSourceClass() {
        var first = observation(41L, "unused"); first.setAssetType("BUSINESS_METHOD"); first.setSourceLocation("sdk:orders:read");
        first.setCapabilityMetadataJson("{\"module\":\"common\",\"className\":\"fixture.OrdersService\"}"); observations.insert(first);
        var fallback = observation(42L, "unused"); fallback.setAssetType("BUSINESS_METHOD"); fallback.setSourceLocation("sdk:orders:count");
        fallback.setCapabilityMetadataJson("{\"module\":\" \",\"className\":\"fixture.OrdersService\"}"); observations.insert(fallback);
        var scanned = observation(43L, "OrdersController"); scanned.setCapabilityMetadataJson("{\"module\":\"common\"}"); observations.insert(scanned);
        grouping.bootstrap(7L, List.of(first, fallback, scanned));
        assertEquals(3, grouping.list(7L).size());
        var declared = modules.selectById(first.getModuleId()); var byClass = modules.selectById(fallback.getModuleId());
        assertEquals("common", declared.getName()); assertEquals("fixture.OrdersService", byClass.getName());
        assertEquals("OrdersController", modules.selectById(scanned.getModuleId()).getName());
        grouping.rename(7L, declared.getId(), "公开订单实验");
        fallback = observations.selectById(42L); fallback.setModuleId(null);
        grouping.bootstrap(7L, List.of(fallback));
        assertEquals(byClass.getId(), observations.selectById(42L).getModuleId());
        assertEquals("公开订单实验", modules.selectById(declared.getId()).getDisplayName());
        assertEquals(3, grouping.list(7L).size());
    }

    @Test void renameKeepsSourceGroupsAndAdditionalMembershipAndRejectsCrossProjectChanges() {
        ScanModuleEntity first = group("OrdersController"), second = group("PaymentsController"); modules.insert(first); modules.insert(second);
        var row = observation(41L, "PaymentsController"); row.setModuleId(second.getId()); observations.insert(row);
        CatalogSubject method = owner("BUSINESS_METHOD", List.of(row)); grouping.assign(method, first.getId());
        grouping.rename(7L, first.getId(), "Order operations");
        assertNotNull(modules.selectById(second.getId()));
        assertEquals(List.of("OrdersController"), grouping.parseClasses(modules.selectById(first.getId()).getSourceClasses()));
        row = observations.selectById(41L); row.setModuleId(null); grouping.bootstrap(7L, List.of(row));
        assertEquals(second.getId(), observations.selectById(41L).getModuleId()); assertEquals(2, grouping.list(7L).size());
        assertEquals(List.of(first.getId()), grouping.groups(method).stream().map(ScanModuleEntity::getId).toList());
        assertThrows(IllegalArgumentException.class, () -> grouping.rename(8L, first.getId(), "foreign"));
        assertThrows(IllegalArgumentException.class, () -> grouping.assign(owner("BUSINESS_METHOD", List.of()), 999L));
        assertEquals("Order operations", modules.selectById(first.getId()).getDisplayName());
    }

    @Test void groupMemberReadUsesOnlyPersistedFormalOwnersInTheRequestedProjectAndGroup() {
        var selected = group("Orders"); var other = group("Reporting"); modules.insert(selected); modules.insert(other);
        for (var entry : List.of(new Object[]{7L, selected.getId(), "BUSINESS_METHOD", 11L},
                new Object[]{7L, selected.getId(), "HTTP_API", 21L},
                new Object[]{7L, selected.getId(), "SOURCE_OBSERVATION", 41L},
                new Object[]{7L, other.getId(), "BUSINESS_METHOD", 12L},
                new Object[]{8L, selected.getId(), "BUSINESS_METHOD", 13L})) {
            var member = new CatalogGroupMemberEntity(); member.setProjectId((Long) entry[0]); member.setGroupId((Long) entry[1]);
            member.setSubjectType((String) entry[2]); member.setSubjectId((Long) entry[3]); members.insert(member);
        }
        assertEquals(new CapabilityCatalogGroupingService.OwnerMemberIds(List.of(11L), List.of(21L)),
                grouping.formalMemberIds(7L, selected.getId()));
    }

    @Test void candidateManualGroupingBecomesOwnerReferenceAndSurvivesObservationCleanup() {
        var group = group("Order operations"); modules.insert(group); var observation = observation(41L, "OrdersController"); observations.insert(observation);
        var candidate = new CatalogSubject("SOURCE_OBSERVATION", 41L, 7L, "source-observation:41", "Candidate", "", "old", false, "GET", "/orders", List.of(), List.of(observation));
        grouping.assign(candidate, group.getId()); var owner = owner("HTTP_API", List.of(observation));
        new TransactionTemplate(tx).executeWithoutResult(status -> {
            projects.lockCapabilityChanges(owner.projectId());
            grouping.adoptInLockedProject(owner);
        });
        observations.deleteById(41L);
        assertEquals(group.getId(), grouping.groups(owner("HTTP_API", List.of())).get(0).getId());
        assertEquals("HTTP_API", jdbc.queryForObject("SELECT subject_type FROM capability_catalog_group_member", String.class));
        assertEquals(21L, jdbc.queryForObject("SELECT subject_id FROM capability_catalog_group_member", Long.class));
    }

    @Test void initialHttpClassificationSurvivesResyncAndManualEmptyIsAuthoritative() {
        grouping.seedHttpApi(7L, 21L, List.of("字典查询与统计"), "STARTER_MVC", "mvc:app.DictionaryController#count()");
        var id = grouping.ownerGroupIds(7L, "HTTP_API", 21L).get(0);
        assertEquals("字典查询与统计", modules.selectById(id).getDisplayName());
        grouping.seedHttpApi(7L, 21L, List.of("Changed source"), "STARTER_MVC", "mvc:app.NewController#count()");
        assertEquals(List.of(id), grouping.ownerGroupIds(7L, "HTTP_API", 21L));
        assertEquals(List.of(id), grouping.groups(owner("HTTP_API", List.of())).stream().map(ScanModuleEntity::getId).toList(), "no source is needed to retain classification");
        var editor = transactional(new CatalogClassificationEditorService(subjects, grouping, projects), tx);
        when(subjects.ownerIds(eq(7L), eq("HTTP_API"), anySet())).thenReturn(java.util.Set.of(21L));
        var before = editor.read(7L, "HTTP_API", 21L);
        editor.replace(7L, "HTTP_API", new CatalogClassificationEditorService.EditRequest(
                List.of(new CatalogClassificationEditorService.ExpectedSubject(21L, before.revision())), List.of(), List.of()));
        grouping.seedHttpApi(7L, 21L, List.of("字典查询与统计"), "STARTER_MVC", "mvc:app.DictionaryController#count()");
        assertEquals(List.of(), grouping.ownerGroupIds(7L, "HTTP_API", 21L));
        assertTrue(editor.read(7L, "HTTP_API", 21L).revision() > before.revision());
        assertEquals(1, grouping.list(7L).size());
    }

    @Test void batchValidatesAllOwnersAndRevisionsAndRollsBackCreatedCategories() {
        when(subjects.ownerIds(eq(7L), eq("HTTP_API"), anySet())).thenAnswer(call -> { var ids = new java.util.HashSet<Long>(call.getArgument(2)); ids.retainAll(java.util.Set.of(21L, 22L)); return ids; });
        var editor = transactional(new CatalogClassificationEditorService(subjects, grouping, projects), tx);
        var subjectsToEdit = List.of(new CatalogClassificationEditorService.ExpectedSubject(21L, 0L), new CatalogClassificationEditorService.ExpectedSubject(22L, 0L));
        assertThrows(IllegalArgumentException.class, () -> editor.replace(7L, "HTTP_API", new CatalogClassificationEditorService.EditRequest(
                subjectsToEdit, List.of(), List.of("created then rolled back", " "))));
        assertEquals(0, grouping.list(7L).size()); assertEquals(0, grouping.revision(7L, "HTTP_API", 21L));
        var saved = editor.replace(7L, "HTTP_API", new CatalogClassificationEditorService.EditRequest(subjectsToEdit, List.of(), List.of("共享业务", "共享业务")));
        assertEquals(1, grouping.list(7L).size()); assertEquals(saved.get(0).groupIds(), saved.get(1).groupIds());
        assertThrows(IllegalStateException.class, () -> editor.replace(7L, "HTTP_API", new CatalogClassificationEditorService.EditRequest(subjectsToEdit, List.of(), List.of("must not create"))));
        assertThrows(IllegalArgumentException.class, () -> editor.replace(7L, "HTTP_API", new CatalogClassificationEditorService.EditRequest(
                List.of(new CatalogClassificationEditorService.ExpectedSubject(99L, 0L)), List.of(), List.of("foreign"))));
        assertThrows(IllegalArgumentException.class, () -> editor.replace(7L, "BUSINESS_METHOD", new CatalogClassificationEditorService.EditRequest(subjectsToEdit, List.of(), List.of("wrong type"))));
        assertEquals(1, grouping.list(7L).size()); assertEquals(saved.get(0).groupIds(), grouping.ownerGroupIds(7L, "HTTP_API", 21L));
    }

    @Test void fallbackControllerAndExplicitLabelsShareExistingProjectCategories() {
        grouping.seedHttpApi(7L, 21L, List.of(), "STARTER_MVC", "mvc:app.DictionaryController#count()");
        assertEquals("DictionaryController", grouping.list(7L).get(0).getDisplayName());
        var existing = grouping.create(7L, "字典查询与统计");
        grouping.seedHttpApi(7L, 22L, List.of("字典查询与统计"), "OPENAPI_SCAN", "spec.json#/paths/~1dictionary/get");
        assertEquals(List.of(existing.getId()), grouping.ownerGroupIds(7L, "HTTP_API", 22L));
        grouping.seedOwner(7L, "BUSINESS_METHOD", 22L, List.of(existing.getId()));
        grouping.replaceOwner(7L, "HTTP_API", 22L, List.of(), true);
        assertEquals(List.of(existing.getId()), grouping.ownerGroupIds(7L, "BUSINESS_METHOD", 22L));
        assertEquals(2, grouping.list(7L).size());
        assertEquals(0, grouping.list(8L).size());
    }

    @Test void standaloneEmptyClassificationDeduplicatesConcurrentNamesAndRemainsProjectShared() {
        var first = CompletableFuture.supplyAsync(() -> grouping.create(7L, "  订单 Orders  "));
        var second = CompletableFuture.supplyAsync(() -> grouping.create(7L, "订单 orders"));
        var created = first.join(); var repeated = second.join();
        assertEquals(created.getId(), repeated.getId());
        assertEquals(1, grouping.list(7L).size());
        assertTrue(created.getName().startsWith("category:"));
        assertEquals("订单 orders", created.getDisplayName().toLowerCase(java.util.Locale.ROOT));
        assertEquals(List.of(), grouping.parseClasses(created.getSourceClasses()));
        var foreign = grouping.create(8L, "订单 orders");
        assertNotEquals(created.getId(), foreign.getId());
        assertEquals(1, grouping.list(8L).size());
        for (String table : List.of("capability_catalog_group_member", "capability_catalog_classification_state",
                "capability_scan_project_tool")) {
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class), table);
        }
    }

    @Test void standaloneClassificationAcceptsTrimmedBoundaryAndRejectsInvalidNamesBeforeInserting() {
        String boundary = "分".repeat(128);
        var created = grouping.create(7L, "  " + boundary + "  ");
        assertEquals(boundary, modules.selectById(created.getId()).getDisplayName(), "Chinese name must round trip without corruption");
        for (String invalid : java.util.Arrays.asList(null, "", "  ", "分".repeat(129), "分类\n名称", "\t分类", "分类\u007f")) {
            assertThrows(IllegalArgumentException.class, () -> grouping.create(7L, invalid));
        }
        assertEquals(1, grouping.list(7L).size());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM capability_catalog_group_member", Integer.class));
    }

    @SuppressWarnings("unchecked")
    private <T> T transactional(T target, DataSourceTransactionManager tx) {
        var interceptor = new TransactionInterceptor(); interceptor.setTransactionManager(tx); interceptor.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        var proxy = new ProxyFactory(target); proxy.setProxyTargetClass(true); proxy.addAdvice(interceptor);
        return (T) proxy.getProxy();
    }
    private CatalogSubject owner(String type, List<ScanProjectToolEntity> observations) { return new CatalogSubject(type, 21L, 7L, "orders:" + type, "Orders", "", "hash", true, "GET", "/orders", List.of(), observations); }
    private ScanProjectToolEntity observation(Long id, String sourceClass) { var row = new ScanProjectToolEntity(); row.setId(id); row.setProjectId(7L); row.setName("source_" + id); row.setTitle("Source " + id); row.setDescription("来源说明"); row.setAssetType("HTTP_API"); row.setSourceLocation("src#" + sourceClass + "#find"); return row; }
    private ScanModuleEntity group(String name) { var group = new ScanModuleEntity(); group.setProjectId(7L); group.setName(name); group.setDisplayName(name); group.setSourceClasses("[\"" + name + "\"]"); return group; }
}
