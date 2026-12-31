package com.enterprise.ai.document;

import com.enterprise.ai.common.internalauth.JdbcReplayNonceStore;
import com.enterprise.ai.database.SqlScriptSplitter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(
        classes = DocumentApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "reachai.bootstrap.enabled=false",
                "reachai.internal.service-secret=" + DocumentWorkspaceServiceIntegrationTest.DOCUMENT_TEST_SECRET,
                "reachai.internal.accepted-service-secrets=",
                "spring.datasource.driver-class-name=org.h2.Driver",
                "spring.datasource.url=jdbc:h2:mem:reachai_document_it;MODE=MySQL;DATABASE_TO_LOWER=TRUE;LOCK_TIMEOUT=5000;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
                "spring.datasource.username=sa",
                "spring.datasource.password=",
                "spring.datasource.hikari.maximum-pool-size=24"
        }
)
class DocumentWorkspaceServiceIntegrationTest {

    static final String DOCUMENT_TEST_SECRET = "isolated-document-workspace-integration-fixture";

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DocumentWorkspaceService workspaceService;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private Environment environment;

    @BeforeEach
    void setUpSchema() throws IOException {
        String baseline = new ClassPathResource("reachai/schema/initV2.sql").getContentAsString(StandardCharsets.UTF_8);
        var tables = SqlScriptSplitter.split(baseline).stream()
                .filter(sql -> sql.startsWith("CREATE TABLE IF NOT EXISTS `document_"))
                .toList();
        assertEquals(3, tables.size());
        // Execute twice to verify CREATE TABLE IF NOT EXISTS idempotency.
        tables.forEach(jdbcTemplate::execute);
        tables.forEach(jdbcTemplate::execute);

        jdbcTemplate.execute("DELETE FROM document_workspace_version");
        jdbcTemplate.execute("DELETE FROM document_workspace_doc");
        jdbcTemplate.execute("DELETE FROM document_internal_auth_nonce");
    }

    @Test
    void loadsServiceConfigurationAndSupportsInternalReplayNonceTable() {
        assertEquals("reachai-document-service", environment.getProperty("spring.application.name"));
        assertEquals("18609", environment.getProperty("server.port"));
        assertEquals(DOCUMENT_TEST_SECRET, environment.getProperty("reachai.internal.service-secret"));
        assertEquals("", environment.getProperty("reachai.internal.accepted-service-secrets"));

        JdbcReplayNonceStore nonceStore = new JdbcReplayNonceStore(jdbcTemplate, "document_internal_auth_nonce");
        long now = 1_765_000_000_000L;
        assertTrue(nonceStore.tryConsume("reachai-control-service", "doc-nonce-1", now, 300, 1000));
        assertFalse(nonceStore.tryConsume("reachai-control-service", "doc-nonce-1", now + 10, 300, 1000));
    }

    @Test
    void isolatesAcrossTenantSourceUserAndProjectAndRejectsInvalidIdentities() {
        ObjectNode createCmd = createCommand("隔离测试文档", singleParagraph("b1", "机密正文"), "biz-file-001");
        // Inject untrusted client identity fields inside command JSON to prove they are ignored.
        createCmd.put("tenantId", "spoofed-tenant");
        createCmd.put("userId", "spoofed-user");
        createCmd.put("source", "PLATFORM");
        createCmd.put("projectCode", "_personal");

        JsonNode docPlatformT1 = execJson("PLATFORM", "tenant-1", "user-1", "_personal", createCmd);
        JsonNode docPlatformT2 = execJson("PLATFORM", "tenant-2", "user-1", "_personal", createCmd);
        JsonNode docEmbedErpU1 = execJson("EMBED_SESSION", "tenant-1", "user-1", "yudao-erp", createCmd);
        JsonNode docEmbedErpU2 = execJson("EMBED_SESSION", "tenant-1", "user-2", "yudao-erp", createCmd);
        JsonNode docEmbedErpCaseUser = execJson("EMBED_SESSION", "tenant-1", "User-1", "yudao-erp", createCmd);
        JsonNode docEmbedMallU1 = execJson("EMBED_SESSION", "tenant-1", "user-1", "newbee-mall", createCmd);

        Set<String> distinctIds = new HashSet<>(List.of(
                docPlatformT1.get("id").asText(),
                docPlatformT2.get("id").asText(),
                docEmbedErpU1.get("id").asText(),
                docEmbedErpU2.get("id").asText(),
                docEmbedErpCaseUser.get("id").asText(),
                docEmbedMallU1.get("id").asText()));
        assertEquals(6, distinctIds.size());

        JsonNode listErpU1 = execJson("EMBED_SESSION", "tenant-1", "user-1", "yudao-erp", actionOnly("LIST"));
        assertEquals(1, listErpU1.get("documents").size());
        assertEquals(docEmbedErpU1.get("id").asText(), listErpU1.get("documents").get(0).get("id").asText());

        String targetId = docEmbedErpU1.get("id").asText();
        assertStatus(HttpStatus.NOT_FOUND, () ->
                workspaceService.execute("EMBED_SESSION", "tenant-1", "user-2", "yudao-erp", getCommand(targetId)));
        assertStatus(HttpStatus.NOT_FOUND, () ->
                workspaceService.execute("EMBED_SESSION", "tenant-1", "User-1", "yudao-erp", getCommand(targetId)));
        assertStatus(HttpStatus.NOT_FOUND, () ->
                workspaceService.execute("EMBED_SESSION", "tenant-2", "user-1", "yudao-erp", getCommand(targetId)));
        assertStatus(HttpStatus.NOT_FOUND, () ->
                workspaceService.execute("EMBED_SESSION", "tenant-1", "user-1", "newbee-mall", historyCommand(targetId)));
        assertStatus(HttpStatus.NOT_FOUND, () ->
                workspaceService.execute("PLATFORM", "tenant-1", "user-1", "_personal", versionCommand(targetId, 1)));
        assertStatus(HttpStatus.NOT_FOUND, () ->
                workspaceService.execute("EMBED_SESSION", "tenant-1", "user-2", "yudao-erp",
                        saveCommand(targetId, 1, singleParagraph("b1", "越权覆盖"), null, null)));

        assertStatus(HttpStatus.FORBIDDEN, () ->
                workspaceService.execute("PLATFORM", "tenant-1", "user-1", "yudao-erp", actionOnly("LIST")));
        assertStatus(HttpStatus.FORBIDDEN, () ->
                workspaceService.execute("EMBED_SESSION", "tenant-1", "user-1", "_personal", actionOnly("LIST")));
        assertStatus(HttpStatus.FORBIDDEN, () ->
                workspaceService.execute("UNTRUSTED_CLIENT", "tenant-1", "user-1", "_personal", actionOnly("LIST")));
        assertStatus(HttpStatus.FORBIDDEN, () ->
                workspaceService.execute("PLATFORM", " ", "user-1", "_personal", actionOnly("LIST")));
        assertStatus(HttpStatus.FORBIDDEN, () ->
                workspaceService.execute("PLATFORM", "tenant-1", "", "_personal", actionOnly("LIST")));
    }

    @Test
    void supportsImmutableVersionHistoryAndRestoreViaSave() {
        JsonNode created = execJson(
                "PLATFORM", "default", "u-100", "_personal",
                createCommand("采购管理办法 v1", singleParagraph("p1", "第一版条文"), null));
        String docId = created.get("id").asText();
        assertEquals(1, created.get("revision").asInt());
        assertEquals("采购管理办法 v1", created.get("title").asText());
        assertFalse(created.has("label"));
        assertFalse(created.has("externalRef"));
        Instant t1 = Instant.parse(created.get("updatedAt").asText());

        JsonNode rev2 = execJson(
                "PLATFORM", "default", "u-100", "_personal",
                saveCommand(docId, 1, singleParagraph("p1", "第二版修订条文"), "采购管理办法 v2", "初审定稿"));
        assertEquals(2, rev2.get("revision").asInt());
        assertEquals("采购管理办法 v2", rev2.get("title").asText());
        assertEquals("初审定稿", rev2.get("label").asText());
        Instant t2 = Instant.parse(rev2.get("updatedAt").asText());
        assertTrue(t2.isAfter(t1));

        JsonNode rev3 = execJson(
                "PLATFORM", "default", "u-100", "_personal",
                saveCommand(docId, 2, singleParagraph("p1", "第三版补充说明"), null, null));
        assertEquals(3, rev3.get("revision").asInt());
        assertEquals("采购管理办法 v2", rev3.get("title").asText());
        assertFalse(rev3.has("label"));

        JsonNode history = execJson("PLATFORM", "default", "u-100", "_personal", historyCommand(docId));
        JsonNode versions = history.get("versions");
        assertEquals(3, versions.size());
        assertEquals(3, versions.get(0).get("revision").asInt());
        assertFalse(versions.get(0).has("label"));
        assertEquals(2, versions.get(1).get("revision").asInt());
        assertEquals("初审定稿", versions.get(1).get("label").asText());
        assertEquals(1, versions.get(2).get("revision").asInt());
        assertEquals("采购管理办法 v1", versions.get(2).get("title").asText());

        JsonNode v1Snapshot = execJson("PLATFORM", "default", "u-100", "_personal", versionCommand(docId, 1));
        assertEquals("第一版条文", v1Snapshot.at("/content/blocks/0/text").asText());
        assertEquals("采购管理办法 v1", v1Snapshot.get("title").asText());

        // Restore version 1 through SAVE as immutable revision 4.
        JsonNode restored = execJson(
                "PLATFORM", "default", "u-100", "_personal",
                saveCommand(docId, 3, v1Snapshot.get("content"), v1Snapshot.get("title").asText(), "从版本1恢复"));
        assertEquals(4, restored.get("revision").asInt());
        assertEquals("采购管理办法 v1", restored.get("title").asText());
        assertEquals("从版本1恢复", restored.get("label").asText());
        assertEquals("第一版条文", restored.at("/content/blocks/0/text").asText());

        // Historical revision 3 remains immutable after restoration.
        JsonNode v3Snapshot = execJson("PLATFORM", "default", "u-100", "_personal", versionCommand(docId, 3));
        assertEquals("第三版补充说明", v3Snapshot.at("/content/blocks/0/text").asText());
        assertStatus(HttpStatus.NOT_FOUND, () ->
                workspaceService.execute("PLATFORM", "default", "u-100", "_personal", versionCommand(docId, 99)));
    }

    @Test
    void enforcesOptimisticLockingOnSequentialAndConcurrentSaves() throws Exception {
        JsonNode created = execJson(
                "EMBED_SESSION", "default", "emp-1", "erp-core",
                createCommand("并发合同草稿", singleParagraph("b1", "初始版本"), null));
        String docId = created.get("id").asText();

        assertStatus(HttpStatus.CONFLICT, () ->
                workspaceService.execute("EMBED_SESSION", "default", "emp-1", "erp-core",
                        saveCommand(docId, 2, singleParagraph("b1", "错误超前基线"), null, null)));

        int threadCount = 12;
        ExecutorService pool = Executors.newFixedThreadPool(threadCount);
        CyclicBarrier startGate = new CyclicBarrier(threadCount);
        AtomicInteger conflictCount = new AtomicInteger();
        List<JsonNode> winners = Collections.synchronizedList(new ArrayList<>());

        try {
            List<Callable<Void>> tasks = new ArrayList<>(threadCount);
            for (int i = 0; i < threadCount; i++) {
                final int workerIndex = i;
                tasks.add(() -> {
                    startGate.await(10, TimeUnit.SECONDS);
                    try {
                        JsonNode saved = execJson(
                                "EMBED_SESSION", "default", "emp-1", "erp-core",
                                saveCommand(docId, 1,
                                        singleParagraph("b1", "并发提交-" + workerIndex),
                                        "并发标题-" + workerIndex,
                                        "worker-" + workerIndex));
                        winners.add(saved);
                    } catch (ResponseStatusException ex) {
                        if (ex.getStatusCode().value() == HttpStatus.CONFLICT.value()) {
                            conflictCount.incrementAndGet();
                        } else {
                            throw ex;
                        }
                    }
                    return null;
                });
            }
            List<Future<Void>> futures = pool.invokeAll(tasks);
            for (Future<Void> future : futures) {
                future.get(15, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, winners.size());
        assertEquals(threadCount - 1, conflictCount.get());
        JsonNode winner = winners.get(0);
        assertEquals(2, winner.get("revision").asInt());

        JsonNode current = execJson("EMBED_SESSION", "default", "emp-1", "erp-core", getCommand(docId));
        assertEquals(2, current.get("revision").asInt());
        assertEquals(winner.at("/content/blocks/0/text").asText(), current.at("/content/blocks/0/text").asText());

        // Stale baseRevision=1 after upgrade to revision 2 is still rejected.
        assertStatus(HttpStatus.CONFLICT, () ->
                workspaceService.execute("EMBED_SESSION", "default", "emp-1", "erp-core",
                        saveCommand(docId, 1, singleParagraph("b1", "过期覆盖尝试"), null, null)));

        JsonNode history = execJson("EMBED_SESSION", "default", "emp-1", "erp-core", historyCommand(docId));
        assertEquals(2, history.get("versions").size());
    }

    @Test
    void guaranteesExternalRefConcurrentIdempotencyWithoutCrossUserSharing() throws Exception {
        String extRef = "contract:2026:HD-0091";
        int threadCount = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threadCount);
        CyclicBarrier startGate = new CyclicBarrier(threadCount);

        List<JsonNode> results = new ArrayList<>(threadCount);
        try {
            List<Callable<JsonNode>> tasks = new ArrayList<>(threadCount);
            for (int i = 0; i < threadCount; i++) {
                final int idx = i;
                tasks.add(() -> {
                    startGate.await(10, TimeUnit.SECONDS);
                    return execJson(
                            "EMBED_SESSION", "tenant-hd", "buyer-7", "srm-prod",
                            createCommand("框架协议-" + idx, singleParagraph("b1", "候选初始内容-" + idx), extRef));
                });
            }
            for (Future<JsonNode> future : pool.invokeAll(tasks)) {
                results.add(future.get(15, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }

        String canonicalId = results.get(0).get("id").asText();
        String canonicalTitle = results.get(0).get("title").asText();
        String canonicalText = results.get(0).at("/content/blocks/0/text").asText();
        for (JsonNode res : results) {
            assertEquals(canonicalId, res.get("id").asText());
            assertEquals(1, res.get("revision").asInt());
            assertEquals(extRef, res.get("externalRef").asText());
            assertEquals(canonicalTitle, res.get("title").asText());
            assertEquals(canonicalText, res.at("/content/blocks/0/text").asText());
        }

        // Advance document to revision 2, then verify CREATE with same externalRef opens revision 2 without overwriting.
        execJson("EMBED_SESSION", "tenant-hd", "buyer-7", "srm-prod",
                saveCommand(canonicalId, 1, singleParagraph("b1", "已签署修订版"), "框架协议（已修订）", "v2"));

        JsonNode reopened = execJson("EMBED_SESSION", "tenant-hd", "buyer-7", "srm-prod",
                createCommand("试图用新CREATE覆盖", singleParagraph("b1", "不应生效"), extRef));
        assertEquals(canonicalId, reopened.get("id").asText());
        assertEquals(2, reopened.get("revision").asInt());
        assertEquals("框架协议（已修订）", reopened.get("title").asText());
        assertEquals("已签署修订版", reopened.at("/content/blocks/0/text").asText());

        JsonNode list = execJson("EMBED_SESSION", "tenant-hd", "buyer-7", "srm-prod", actionOnly("LIST"));
        assertEquals(1, list.get("documents").size());

        // Another user with the exact same externalRef gets a completely separate document.
        JsonNode otherUserDoc = execJson("EMBED_SESSION", "tenant-hd", "buyer-8", "srm-prod",
                createCommand("他人同名关联文档", singleParagraph("b1", "独立归属"), extRef));
        assertNotEquals(canonicalId, otherUserDoc.get("id").asText());
        assertEquals(1, otherUserDoc.get("revision").asInt());

        // Blank/null externalRef never deduplicates.
        JsonNode unlinkedA = execJson("EMBED_SESSION", "tenant-hd", "buyer-7", "srm-prod",
                createCommand("无关联草稿", singleParagraph("b1", "草稿A"), "   "));
        JsonNode unlinkedB = execJson("EMBED_SESSION", "tenant-hd", "buyer-7", "srm-prod",
                createCommand("无关联草稿", singleParagraph("b1", "草稿B"), null));
        assertNotEquals(unlinkedA.get("id").asText(), unlinkedB.get("id").asText());
    }

    @Test
    void preservesChineseUtf8RoundTripAcrossAllFieldsAndActions() {
        String title = "《2026年度华东供应链数字化改造方案》——（终审版）𠀀𪚥";
        String externalRef = "立项档案/2026/华东区-供应链-001.docx";
        String blockText1 = "第一章 总则：单笔采购金额 < 50000 元 且 综合评分 > 85.5（参见<附件一：评审细则>）。";
        String blockText2 = "第二章 生僻字与多语种校验：中文「睿池工作区」、繁體「企業智能體」、生僻字「𠀀𪚥」。";
        String commentText = "法务批注：请核对第四条违约金上限表述。";
        String suggestionText = "建议将交货周期由 15 个自然日调整为 10 个工作日。";

        ObjectNode content = objectMapper.createObjectNode();
        ArrayNode blocks = content.putArray("blocks");
        blocks.addObject()
                .put("id", "blk-heading-1")
                .put("kind", "heading")
                .put("level", 1)
                .put("text", blockText1);
        blocks.addObject()
                .put("id", "blk-para-2")
                .put("kind", "paragraph")
                .put("text", blockText2);
        content.putArray("comments").addObject()
                .put("id", "cmt-1")
                .put("blockId", "blk-para-2")
                .put("authorName", "张敏")
                .put("text", commentText);
        content.putArray("suggestions").addObject()
                .put("id", "sug-1")
                .put("blockId", "blk-heading-1")
                .put("replacementText", suggestionText);
        content.putObject("metadata")
                .put("department", "供应链管理部")
                .put("originalFileName", "供应链改造方案_终审稿.docx");

        JsonNode created = execJson("PLATFORM", "集团租户", "员工_王磊", "_personal",
                createCommand(title, content, externalRef));
        String docId = created.get("id").asText();

        String label = "总经理办公会审定稿（2026-12-15）";
        execJson("PLATFORM", "集团租户", "员工_王磊", "_personal",
                saveCommand(docId, 1, content, title, label));

        JsonNode fetched = execJson("PLATFORM", "集团租户", "员工_王磊", "_personal", getCommand(docId));
        assertEquals(title, fetched.get("title").asText());
        assertEquals(label, fetched.get("label").asText());
        assertEquals(externalRef, fetched.get("externalRef").asText());
        assertEquals(blockText1, fetched.at("/content/blocks/0/text").asText());
        assertEquals(blockText2, fetched.at("/content/blocks/1/text").asText());
        assertEquals(commentText, fetched.at("/content/comments/0/text").asText());
        assertEquals(suggestionText, fetched.at("/content/suggestions/0/replacementText").asText());
        assertEquals("供应链改造方案_终审稿.docx", fetched.at("/content/metadata/originalFileName").asText());
        assertFalse(fetched.toString().contains("??"));

        JsonNode list = execJson("PLATFORM", "集团租户", "员工_王磊", "_personal", actionOnly("LIST"));
        assertEquals(title, list.at("/documents/0/title").asText());
        assertEquals(label, list.at("/documents/0/label").asText());

        JsonNode history = execJson("PLATFORM", "集团租户", "员工_王磊", "_personal", historyCommand(docId));
        assertEquals(label, history.at("/versions/0/label").asText());
        JsonNode v1 = execJson("PLATFORM", "集团租户", "员工_王磊", "_personal", versionCommand(docId, 1));
        assertEquals(blockText2, v1.at("/content/blocks/1/text").asText());
    }

    @Test
    void supportsOriginalDocxAndEnforces12MiBLimitAndSecurityValidation() throws Exception {
        byte[] originalDocxBytes = buildSampleDocxBytes("年度经营分析报告：收入同比增长 28.6%", 512 * 1024);
        String docxBase64 = Base64.getEncoder().encodeToString(originalDocxBytes);

        ObjectNode docxContent = singleParagraph("docx-b1", "年度经营分析报告：收入同比增长 28.6%");
        docxContent.put("originalDocx", docxBase64);

        JsonNode created = execJson("PLATFORM", "default", "analyst-1", "_personal",
                createCommand("2026年度经营分析报告", docxContent, "report-2026.docx"));
        String docId = created.get("id").asText();

        JsonNode readBack = execJson("PLATFORM", "default", "analyst-1", "_personal", getCommand(docId));
        byte[] decodedBytes = Base64.getDecoder().decode(
                readBack.at("/content/originalDocx").asText());
        assertArrayEquals(originalDocxBytes, decodedBytes);
        for (String invalid : List.of("not-base64!", "", "data:application/octet-stream;base64,AAAA", "AA===")) {
            ObjectNode invalidContent = docxContent.deepCopy().put("originalDocx", invalid);
            assertStatus(HttpStatus.BAD_REQUEST, () ->
                    workspaceService.execute("PLATFORM", "default", "analyst-1", "_personal",
                            saveCommand(docId, 1, invalidContent, null, null)));
        }
        assertStatus(HttpStatus.BAD_REQUEST, () ->
                workspaceService.execute("PLATFORM", "default", "analyst-1", "_personal",
                        createCommand("无效原件", docxContent.deepCopy().put("originalDocx", 42), null)));

        // Exceeding 12 MiB content limit must fail with 413 PAYLOAD_TOO_LARGE on both CREATE and SAVE.
        byte[] ninehalfMiBRaw = new byte[9_600_000];
        new Random(42L).nextBytes(ninehalfMiBRaw);
        // Base64 expansion of 9.6 MB is ~12.8 MB (> 12 MiB = 12,582,912 bytes).
        String oversizedBase64 = Base64.getEncoder().encodeToString(ninehalfMiBRaw);
        ObjectNode oversizedContent = singleParagraph("b1", "超大附件文档");
        oversizedContent.put("originalDocx", oversizedBase64);

        assertStatus(HttpStatus.PAYLOAD_TOO_LARGE, () ->
                workspaceService.execute("PLATFORM", "default", "analyst-1", "_personal",
                        createCommand("超限文档", oversizedContent, null)));
        assertStatus(HttpStatus.PAYLOAD_TOO_LARGE, () ->
                workspaceService.execute("PLATFORM", "default", "analyst-1", "_personal",
                        saveCommand(docId, 1, oversizedContent, null, null)));

        // Action whitelist (uppercase only; no DELETE or lowercase).
        assertStatus(HttpStatus.BAD_REQUEST, () ->
                workspaceService.execute("PLATFORM", "default", "analyst-1", "_personal", actionOnly("list")));
        assertStatus(HttpStatus.BAD_REQUEST, () ->
                workspaceService.execute("PLATFORM", "default", "analyst-1", "_personal", actionOnly("DELETE")));

        // Blocks structure validation.
        ObjectNode emptyBlocks = objectMapper.createObjectNode();
        emptyBlocks.putArray("blocks");
        assertStatus(HttpStatus.BAD_REQUEST, () ->
                workspaceService.execute("PLATFORM", "default", "analyst-1", "_personal",
                        createCommand("空块文档", emptyBlocks, null)));

        ObjectNode missingTextBlock = objectMapper.createObjectNode();
        missingTextBlock.putArray("blocks").addObject().put("id", "b1").put("kind", "paragraph");
        assertStatus(HttpStatus.BAD_REQUEST, () ->
                workspaceService.execute("PLATFORM", "default", "analyst-1", "_personal",
                        createCommand("缺text文档", missingTextBlock, null)));

        // Arbitrary HTML & script rejection.
        ObjectNode htmlKindContent = singleParagraph("b1", "<div>hello</div>");
        ((ObjectNode) htmlKindContent.get("blocks").get(0)).put("kind", "html");
        assertStatus(HttpStatus.BAD_REQUEST, () ->
                workspaceService.execute("PLATFORM", "default", "analyst-1", "_personal",
                        createCommand("HTML块文档", htmlKindContent, null)));

        ObjectNode rawHtmlFieldContent = singleParagraph("b1", "正文");
        rawHtmlFieldContent.put("rawHtml", "<p>unsafe</p>");
        assertStatus(HttpStatus.BAD_REQUEST, () ->
                workspaceService.execute("PLATFORM", "default", "analyst-1", "_personal",
                        createCommand("rawHtml字段文档", rawHtmlFieldContent, null)));

        ObjectNode scriptPayloadContent = singleParagraph("b1", "正文 <script>alert(1)</script>");
        assertStatus(HttpStatus.BAD_REQUEST, () ->
                workspaceService.execute("PLATFORM", "default", "analyst-1", "_personal",
                        createCommand("脚本注入文档", scriptPayloadContent, null)));

        // Credential storage rejection.
        ObjectNode credentialKeyContent = singleParagraph("b1", "正文");
        credentialKeyContent.putObject("metadata").put("apiKey", "plain-value");
        assertStatus(HttpStatus.BAD_REQUEST, () ->
                workspaceService.execute("PLATFORM", "default", "analyst-1", "_personal",
                        createCommand("含凭据键文档", credentialKeyContent, null)));

        ObjectNode privateKeyValueContent = singleParagraph(
                "b1", "-----BEGIN RSA PRIVATE KEY-----\nMIIEpAIBAAKCAQEA...");
        assertStatus(HttpStatus.BAD_REQUEST, () ->
                workspaceService.execute("PLATFORM", "default", "analyst-1", "_personal",
                        createCommand("含私钥文档", privateKeyValueContent, null)));
    }

    @Test
    void pdfCommandsRequireAnOwnedPdfAndValidInput() {
        ObjectNode fake = singleParagraph("pdf-1", "不可信");
        fake.put("format", "pdf-v1").put("originalPdf", "bm90LXBkZg==");
        assertStatus(HttpStatus.BAD_REQUEST, () -> personal(createCommand("错格式", fake, null)));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> personal(createCommand("错格式", fake, null).put("action", "PDF_CREATE")));
        String id = personal(createCommand("普通稿", singleParagraph("a", "正文"), null)).path("id").asText();
        assertStatus(HttpStatus.BAD_REQUEST, () -> personal(saveCommand(id, 1, fake, null, null)));
        assertStatus(HttpStatus.BAD_REQUEST, () -> personal(actionOnly("PDF_APPLY").put("id", id).put("baseRevision", 1)));
        assertStatus(HttpStatus.NOT_FOUND, () -> personal(actionOnly("PDF_PAGE")
                .put("id", "missing").put("revision", 1).put("page", 1)));
    }

    private JsonNode personal(JsonNode cmd) {
        return execJson("PLATFORM", "default", "pdf-user", "_personal", cmd);
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "reachai.pdf.test", matches = "true")
    void realPdfPreviewIsReadOnlyAndVerifiedCommitIsVersionBound() throws Exception {
        String sample = System.getProperty("reachai.pdf.sample");
        byte[] bytes = sample == null ? samplePdf() : Files.readAllBytes(Path.of(sample));
        String old = sample == null ? "101" : "综合实力";
        String replacement = sample == null ? "102" : "综合能力";
        int num = sample == null ? 1 : 31;
        ObjectNode input = singleParagraph("forged", "由服务重新提取")
                .put("format", "pdf-v1").put("originalPdf", Base64.getEncoder().encodeToString(bytes));
        JsonNode first = personal(createCommand("核验", input, null).put("action", "PDF_CREATE"));
        String id = first.get("id").asText();
        ObjectNode content = first.withObject("/content");
        String text = content.at("/blocks/" + (num - 1) + "/text").asText();
        int start = text.lastIndexOf(old);
        assertTrue(start >= 0);
        ObjectNode page = actionOnly("PDF_PAGE").put("id", id).put("revision", 1).put("page", num);
        assertTrue(personal(page).path("glyphs").size() > 0);
        assertStatus(HttpStatus.NOT_FOUND, () -> execJson("PLATFORM", "default", "other", "_personal", page));
        ObjectNode op = actionOnly("PDF_PREVIEW").put("id", id).put("page", num)
                .put("baseRevision", 1).put("replacement", replacement);
        op.putObject("anchor").put("blockId", "pdf-" + num).put("start", start)
                .put("end", start + old.length()).put("quote", old);
        JsonNode preview = personal(op);
        assertTrue(preview.path("after").textValue().startsWith("iVBOR"));
        assertEquals(1, personal(getCommand(id)).get("revision").asInt());
        op.put("action", "PDF_APPLY").put("proof", "forged");
        op.putArray("comments");
        op.putArray("suggestions");
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> personal(op));
        op.set("proof", preview.get("proof"));
        JsonNode second = personal(op);
        assertEquals(2, second.get("revision").asInt());
        assertEquals(text.substring(0, start) + replacement + text.substring(start + old.length()),
                second.at("/content/blocks/" + (num - 1) + "/text").asText());
        assertStatus(HttpStatus.CONFLICT, () -> personal(op));
        assertStatus(HttpStatus.BAD_REQUEST, () -> personal(saveCommand(id, 2, content, null, null)));
        assertStatus(HttpStatus.BAD_REQUEST, () -> personal(saveCommand(id, 2, singleParagraph("a","b"), null, null)));
        assertEquals(input.get("originalPdf"), personal(versionCommand(id, 1)).at("/content/originalPdf"));
        JsonNode restored = personal(actionOnly("PDF_RESTORE").put("baseRevision", 2).put("revision", 1).put("id", id));
        assertEquals(3, restored.get("revision").asInt());
        assertEquals(content, restored.get("content"));
    }

    private byte[] samplePdf() {
        String stream = "BT /F1 12 Tf 30 710 Td (Item 101) Tj 0 -32 Td (Item 101) Tj ET\n";
        List<String> objects = List.of("<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>",
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
                "<< /Length " + stream.length() + " >>\nstream\n" + stream + "endstream");
        StringBuilder pdf = new StringBuilder("%PDF-1.4\n");
        StringBuilder xref = new StringBuilder("xref\n0 6\n0000000000 65535 f \n");
        for (int i = 0; i < objects.size(); i++) {
            xref.append(String.format(java.util.Locale.ROOT, "%010d 00000 n \n", pdf.length()));
            pdf.append(i + 1).append(" 0 obj\n").append(objects.get(i)).append("\nendobj\n");
        }
        int offset = pdf.length();
        return pdf.append(xref).append("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n").append(offset)
                .append("\n%%EOF\n").toString().getBytes(StandardCharsets.US_ASCII);
    }

    private JsonNode execJson(String source, String tenantId, String userId, String projectCode, JsonNode command) {
        Object response = workspaceService.execute(source, tenantId, userId, projectCode, command);
        assertNotNull(response);
        return objectMapper.valueToTree(response);
    }

    private ObjectNode actionOnly(String action) {
        ObjectNode cmd = objectMapper.createObjectNode();
        cmd.put("action", action);
        return cmd;
    }

    private ObjectNode getCommand(String id) {
        ObjectNode cmd = actionOnly("GET");
        cmd.put("id", id);
        return cmd;
    }

    private ObjectNode historyCommand(String id) {
        ObjectNode cmd = actionOnly("HISTORY");
        cmd.put("id", id);
        return cmd;
    }

    private ObjectNode versionCommand(String id, int revision) {
        ObjectNode cmd = actionOnly("VERSION");
        cmd.put("id", id);
        cmd.put("revision", revision);
        return cmd;
    }

    private ObjectNode createCommand(String title, JsonNode content, String externalRef) {
        ObjectNode cmd = actionOnly("CREATE");
        cmd.put("title", title);
        cmd.set("content", content);
        if (externalRef != null) {
            cmd.put("externalRef", externalRef);
        }
        return cmd;
    }

    private ObjectNode saveCommand(String id, int baseRevision, JsonNode content, String title, String label) {
        ObjectNode cmd = actionOnly("SAVE");
        cmd.put("id", id);
        cmd.put("baseRevision", baseRevision);
        cmd.set("content", content);
        if (title != null) {
            cmd.put("title", title);
        }
        if (label != null) {
            cmd.put("label", label);
        }
        return cmd;
    }

    private ObjectNode singleParagraph(String blockId, String text) {
        ObjectNode content = objectMapper.createObjectNode();
        content.putArray("blocks").addObject()
                .put("id", blockId)
                .put("kind", "paragraph")
                .put("text", text);
        content.putArray("comments");
        content.putArray("suggestions");
        return content;
    }

    private static void assertStatus(HttpStatus expected, Runnable executable) {
        ResponseStatusException thrown = assertThrows(ResponseStatusException.class, executable::run);
        assertEquals(expected.value(), thrown.getStatusCode().value(),
                () -> "Expected HTTP " + expected + " but got " + thrown.getStatusCode() + ": " + thrown.getReason());
        assertNotNull(thrown.getReason());
        assertFalse(thrown.getReason().isBlank());
    }

    private static byte[] buildSampleDocxBytes(String paragraphText, int attachmentPaddingBytes) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream(attachmentPaddingBytes + 4096);
        try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
            zip.write(("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                    + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                    + "<Override PartName=\"/word/document.xml\" "
                    + "ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>"
                    + "</Types>").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();

            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write(("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                    + "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">"
                    + "<w:body><w:p><w:r><w:t>" + paragraphText + "</w:t></w:r></w:p></w:body>"
                    + "</w:document>").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();

            byte[] mediaBytes = new byte[attachmentPaddingBytes];
            new Random(20261215L).nextBytes(mediaBytes);
            zip.putNextEntry(new ZipEntry("word/media/chart1.bin"));
            zip.write(mediaBytes);
            zip.closeEntry();
        }
        return out.toByteArray();
    }
}
