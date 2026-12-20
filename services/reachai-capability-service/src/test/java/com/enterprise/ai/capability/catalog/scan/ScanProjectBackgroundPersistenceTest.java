package com.enterprise.ai.capability.catalog.scan;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.enterprise.ai.agent.capability.catalog.scan.ScanModuleMapper;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectMapper;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectToolMapper;
import com.enterprise.ai.agent.capability.catalog.tool.definition.ToolDefinitionMapper;
import com.enterprise.ai.agent.registry.CapabilitySnapshotMapper;
import com.enterprise.ai.agent.registry.CapabilitySyncLogMapper;
import com.enterprise.ai.agent.registry.ProjectInstanceMapper;
import com.enterprise.ai.agent.registry.RegistryContracts.InstanceHeartbeatRequest;
import com.enterprise.ai.agent.registry.RegistryContracts.ProjectRegisterRequest;
import com.enterprise.ai.agent.registry.RegistryContracts.RegistryProjectResponse;
import com.enterprise.ai.agent.registry.RegistryCredentialMapper;
import com.enterprise.ai.agent.registry.RegistryEnrollmentService;
import com.enterprise.ai.agent.registry.RegistryEnrollmentTokenMapper;
import com.enterprise.ai.agent.registry.RegistrySecurityService;
import com.enterprise.ai.capability.catalog.enrichment.CapabilityCatalogGroupingService;
import com.enterprise.ai.capability.internal.CapabilityProjectLookupService;
import com.enterprise.ai.capability.registry.CapabilityRegistryService;
import com.enterprise.ai.capability.registry.RegistryInstanceLifecycleService;
import com.enterprise.ai.capability.registry.RegistryProjectRegistrationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * End-to-end MyBatis-Plus + H2 persistence verification for {@code capability_scan_project.project_background}:
 * covers UTF-8 Chinese Markdown storage, explicit blank NULL clearing under default {@code FieldStrategy.NOT_NULL},
 * bulk list SQL exclusion, internal Agent lookup summary, and SDK registration/heartbeat non-overwrite guarantees.
 */
class ScanProjectBackgroundPersistenceTest {

    @Configuration
    @EnableTransactionManagement
    static class Transactions {
    }

    private AnnotationConfigApplicationContext context;
    private JdbcTemplate jdbc;
    private ScanProjectMapper projects;
    private CapabilityScanProjectCatalogService catalogService;
    private CapabilityProjectLookupService lookupService;
    private RegistryEnrollmentService enrollmentService;
    private CapabilityRegistryService registryService;

    @BeforeEach
    void setUpDatabase() throws Exception {
        var datasource = new DriverManagerDataSource(
                "jdbc:h2:mem:project_bg_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        jdbc = new JdbcTemplate(datasource);
        Path sqlDir = Files.exists(Path.of("../../sql/initV2.sql")) ? Path.of("../../sql") : Path.of("sql");
        String baseline = Files.readString(sqlDir.resolve("initV2.sql"), StandardCharsets.UTF_8);

        for (String table : List.of(
                "capability_scan_project",
                "capability_registry_project_credential",
                "capability_registry_enrollment_token",
                "capability_project_instance")) {
            var match = Pattern.compile("(?is)CREATE TABLE(?: IF NOT EXISTS)? `?" + table + "`?\\s*\\(.*?\\) ENGINE[^\\r\\n]*;")
                    .matcher(baseline);
            assertTrue(match.find(), "baseline missing table " + table);
            jdbc.execute(match.group()
                    .replaceAll("(?is)\\) ENGINE=.*?;", ");")
                    .replaceAll("(?i)CHARACTER SET \\w+", "")
                    .replaceAll("(?i)COLLATE \\w+", "")
                    .replaceAll("(?i)(KEY\\s+)`([^`]+)`", "$1`" + table + "_$2`")
                    .replaceAll("(?i)\\bJSON\\b", "LONGTEXT"));
            var additions = Pattern.compile("CALL add_col_if_absent\\('" + table + "',\\s*'([^']+)',\\s*'((?:''|[^'])*)'\\);")
                    .matcher(baseline);
            while (additions.find()) {
                jdbc.execute("ALTER TABLE `" + table + "` ADD COLUMN IF NOT EXISTS `" + additions.group(1) + "` "
                        + additions.group(2).replace("''", "'")
                        .replaceAll("(?i)\\s+AFTER\\s+`[^`]+`", "")
                        .replaceAll("(?i)\\bJSON\\b", "LONGTEXT"));
            }
            var uniqueIndexes = Pattern.compile("CALL add_unique_idx_if_absent\\('" + table + "',\\s*'([^']+)',\\s*'([^']+)'\\);")
                    .matcher(baseline);
            while (uniqueIndexes.find()) {
                jdbc.execute("CREATE UNIQUE INDEX `" + table + "_" + uniqueIndexes.group(1)
                        + "` ON `" + table + "` (" + uniqueIndexes.group(2) + ")");
            }
        }

        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        for (Class<?> mapperType : List.of(
                ScanProjectMapper.class,
                RegistryCredentialMapper.class,
                RegistryEnrollmentTokenMapper.class,
                ProjectInstanceMapper.class)) {
            config.addMapper(mapperType);
        }
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(datasource);
        factory.setConfiguration(config);
        var session = new SqlSessionTemplate(factory.getObject());

        projects = session.getMapper(ScanProjectMapper.class);
        RegistryCredentialMapper credentials = session.getMapper(RegistryCredentialMapper.class);
        RegistryEnrollmentTokenMapper tokens = session.getMapper(RegistryEnrollmentTokenMapper.class);
        ProjectInstanceMapper instances = session.getMapper(ProjectInstanceMapper.class);
        ObjectMapper objectMapper = new ObjectMapper();

        context = new AnnotationConfigApplicationContext();
        context.register(Transactions.class);
        context.registerBean("transactionManager", DataSourceTransactionManager.class,
                () -> new DataSourceTransactionManager(datasource));
        context.registerBean(RegistryEnrollmentService.class,
                () -> new RegistryEnrollmentService(tokens, projects));
        context.registerBean(RegistrySecurityService.class,
                () -> new RegistrySecurityService(credentials, objectMapper));
        context.registerBean(RegistryProjectRegistrationService.class,
                () -> new RegistryProjectRegistrationService(
                        projects,
                        context.getBean(RegistrySecurityService.class),
                        context.getBean(RegistryEnrollmentService.class)));
        context.registerBean(RegistryInstanceLifecycleService.class,
                () -> new RegistryInstanceLifecycleService(instances, objectMapper));
        context.registerBean(CapabilityRegistryService.class,
                () -> new CapabilityRegistryService(
                        projects,
                        null,
                        null,
                        context.getBean(RegistrySecurityService.class),
                        context.getBean(RegistryProjectRegistrationService.class),
                        objectMapper,
                        null,
                        null,
                        null,
                        context.getBean(RegistryInstanceLifecycleService.class),
                        null,
                        null));
        context.registerBean(CapabilityProjectLookupService.class,
                () -> new CapabilityProjectLookupService(projects));
        context.registerBean(CapabilityScanRevisionService.class, () -> mock(CapabilityScanRevisionService.class));
        context.registerBean(CapabilityScanProjectCatalogService.class, () -> {
            var readiness = new CapabilityScanProjectReadinessService(
                    instances,
                    mock(CapabilitySnapshotMapper.class),
                    context.getBean(RegistrySecurityService.class),
                    objectMapper,
                    mock(CapabilitySyncLogMapper.class));
            return new CapabilityScanProjectCatalogService(
                    projects,
                    mock(ScanProjectToolMapper.class),
                    mock(ScanModuleMapper.class),
                    credentials,
                    context.getBean(RegistryEnrollmentService.class),
                    context.getBean(RegistrySecurityService.class),
                    mock(CapabilityScanProjectBlockerService.class),
                    mock(ToolDefinitionMapper.class),
                    mock(CapabilityScannerClient.class),
                    objectMapper,
                    mock(ScannerHttpApiIntakeService.class),
                    readiness,
                    mock(CapabilityCatalogGroupingService.class));
        });
        context.refresh();

        catalogService = context.getBean(CapabilityScanProjectCatalogService.class);
        lookupService = context.getBean(CapabilityProjectLookupService.class);
        enrollmentService = context.getBean(RegistryEnrollmentService.class);
        registryService = context.getBean(CapabilityRegistryService.class);
    }

    @AfterEach
    void tearDown() {
        if (context != null) {
            context.close();
        }
    }

    @Test
    void persistsPreservesExcludesFromBulkListAndExplicitlyClearsProjectBackgroundToNullInDatabase() {
        String initialBackground = """
                ## 芋道 ERP 订单履约中心
                1. 负责销售订单（SO）、出库单（DO）与退货售后审批。
                2. 金额单位统一为人民币「元」（保留两位小数）。
                """.strip();

        ScanProjectEntity created = catalogService.create(new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                "芋道 ERP",
                "yudao-erp",
                "SCAN",
                "prod",
                "供应链组",
                "PROJECT",
                "https://erp-api.example.com",
                "/admin-api",
                null,
                null,
                "https://erp.example.com/",
                "  " + initialBackground + "\n  "));
        Long id = created.getId();
        assertNotNull(id);

        // Detail read & raw SQL read-back confirm UTF-8 Chinese Markdown persisted cleanly.
        assertEquals(initialBackground, catalogService.get(id).getProjectBackground());
        assertEquals(initialBackground,
                jdbc.queryForObject("SELECT project_background FROM capability_scan_project WHERE id = ?", String.class, id));

        // Internal Agent lookup returns projectBackground for the requested project only.
        assertEquals(initialBackground, lookupService.getProject("yudao-erp").get("projectBackground"));
        assertEquals(initialBackground, lookupService.getProjectById(id).get("projectBackground"));

        // Bulk list SQL projection excludes project_background so large Markdown texts are not loaded in list queries.
        List<ScanProjectEntity> listed = catalogService.list(null, null, null, null);
        assertEquals(1, listed.size());
        assertEquals(id, listed.get(0).getId());
        assertEquals("yudao-erp", listed.get(0).getProjectCode());
        assertNull(listed.get(0).getProjectBackground());

        // Legacy/null update preserves existing project_background in DB.
        catalogService.update(id, new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                "芋道 ERP",
                "yudao-erp",
                "SCAN",
                "prod",
                "供应链研发组",
                "PROJECT",
                "https://erp-api.example.com",
                "/admin-api",
                null,
                null));
        assertEquals(initialBackground, catalogService.get(id).getProjectBackground());

        // Explicit blank update clears project_background to SQL NULL (not ignored by MyBatis-Plus NOT_NULL strategy).
        catalogService.update(id, new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                "芋道 ERP",
                "yudao-erp",
                "SCAN",
                "prod",
                "供应链研发组",
                "PROJECT",
                "https://erp-api.example.com",
                "/admin-api",
                null,
                null,
                "https://erp.example.com/",
                "   \t\n "));
        assertNull(catalogService.get(id).getProjectBackground());
        assertNull(jdbc.queryForObject("SELECT project_background FROM capability_scan_project WHERE id = ?", String.class, id));
        assertNull(lookupService.getProjectById(id).get("projectBackground"));
    }

    @Test
    void sdkFirstEnrollmentReregistrationAndHeartbeatNeverOverwriteProjectBackground() throws Exception {
        var issued = enrollmentService.create(new RegistryEnrollmentService.EnrollmentProject(
                "newbee-mall", "新蜂商城", "prod", "电商组", "PROJECT",
                "http://mall.local:8080", "/api", "java", true, null), 101L);
        ScanProjectEntity pending = projects.selectOne(null);
        assertEquals("PENDING", pending.getSdkRegistrationStatus());

        String background = "# 新蜂商城订单系统\n- 支持订单查询、物流跟踪与售后退款申请；退款超 500 元需主管审批。";
        catalogService.update(pending.getId(), new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                "新蜂商城",
                "newbee-mall",
                "REGISTERED",
                "prod",
                "电商组",
                "PROJECT",
                "http://mall.local:8080",
                "/api",
                null,
                null,
                "https://mall.example.com/",
                background));
        assertEquals(background, catalogService.get(pending.getId()).getProjectBackground());

        // 1. First SDK registration consumes enrollment token and updates registration metadata without touching project_background.
        RegistryProjectResponse enrolled = registryService.registerProject(
                new ProjectRegisterRequest(
                        "newbee-mall",
                        "新蜂商城后端",
                        "prod",
                        "电商平台组",
                        "PROJECT",
                        "http://mall-1.local:8080",
                        "/api",
                        null,
                        null,
                        List.of("https://mall.example.com"),
                        List.of("mall-order-assistant"),
                        600,
                        Map.of("projectBackground", "untrusted-sdk-attempt")),
                issued.enrollmentToken(),
                null);
        assertEquals(pending.getId(), enrolled.projectId());
        assertEquals(background, catalogService.get(pending.getId()).getProjectBackground());

        // 2. Signed SDK re-registration on restart with changed baseUrl/TTL still preserves project_background.
        registryService.registerProject(
                new ProjectRegisterRequest(
                        "newbee-mall",
                        "新蜂商城后端",
                        "prod",
                        "电商平台组",
                        "PROJECT",
                        "http://mall-2.local:8080",
                        "/api",
                        null,
                        null,
                        List.of("https://mall.example.com"),
                        List.of("mall-order-assistant"),
                        900,
                        Map.of("projectBackground", "untrusted-reregister-attempt")),
                null,
                sign(enrolled));
        assertEquals(background, catalogService.get(pending.getId()).getProjectBackground());

        // 3. Signed SDK instance heartbeat preserves project_background.
        registryService.heartbeat(
                "newbee-mall",
                new InstanceHeartbeatRequest(
                        "mall-inst-1",
                        "http://mall-2.local:8080",
                        "mall-2.local",
                        8080,
                        "2.4.0",
                        "1.2.0",
                        Map.of("sdkLanguage", "java", "projectBackground", "untrusted-heartbeat-attempt")),
                sign(enrolled));
        assertEquals(background, catalogService.get(pending.getId()).getProjectBackground());
        assertEquals(background, lookupService.getProject("newbee-mall").get("projectBackground"));
    }

    @Test
    void upgradeSqlScriptContainsIdempotentColumnCheckAndTargetColumnDefinition() throws Exception {
        Path sqlDir = Files.exists(Path.of("../../sql/upgrade-20261215-project-background.sql"))
                ? Path.of("../../sql")
                : Path.of("sql");
        Path upgradeFile = sqlDir.resolve("upgrade-20261215-project-background.sql");
        assertTrue(Files.exists(upgradeFile), "upgrade-20261215-project-background.sql must exist");
        String sql = Files.readString(upgradeFile, StandardCharsets.UTF_8);
        assertTrue(sql.contains("INFORMATION_SCHEMA.TABLES"));
        assertTrue(sql.contains("INFORMATION_SCHEMA.COLUMNS"));
        assertTrue(sql.contains("capability_scan_project"));
        assertTrue(sql.contains("ADD COLUMN `project_background` TEXT DEFAULT NULL"));
        assertTrue(sql.contains("业务系统项目背景说明"), "upgrade SQL comments must retain valid UTF-8 Chinese");
        assertFalse(sql.contains("\uFFFD"));
    }

    private RegistrySecurityService.RegistrySignatureHeaders sign(RegistryProjectResponse credential) throws Exception {
        String timestamp = Long.toString(System.currentTimeMillis());
        String nonce = UUID.randomUUID().toString();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(credential.appSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String payload = credential.projectCode() + "\n" + timestamp + "\n" + nonce;
        String signature = HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        return new RegistrySecurityService.RegistrySignatureHeaders(credential.appKey(), timestamp, nonce, signature);
    }
}
