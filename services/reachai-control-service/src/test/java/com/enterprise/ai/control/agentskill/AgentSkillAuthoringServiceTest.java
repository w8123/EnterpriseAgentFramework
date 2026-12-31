package com.enterprise.ai.control.agentskill;

import com.enterprise.ai.control.ReachAiControlServiceApplication;
import com.enterprise.ai.control.agentskill.AgentSkillContracts.AuthorSkillCommand;
import com.enterprise.ai.control.agentskill.AgentSkillContracts.EditFileCommand;
import com.enterprise.ai.control.agentskill.AgentSkillContracts.FilePreview;
import com.enterprise.ai.control.agentskill.AgentSkillContracts.ImportResult;
import com.enterprise.ai.control.agentskill.AgentSkillContracts.VersionView;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.identity.PlatformUserEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(
        classes = ReachAiControlServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.datasource.url=jdbc:h2:mem:agent_skill_authoring;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
                "spring.datasource.driver-class-name=org.h2.Driver",
                "spring.datasource.username=sa",
                "spring.datasource.password=",
                "spring.sql.init.mode=always",
                "spring.sql.init.schema-locations=classpath:agent-skill-test-schema.sql",
                "eaf.embed-token.secret=test-only-agent-skill-key",
                "reachai.ai-coding-task.secret-pepper=test-only-agent-skill-pepper",
                "reachai.auth.local.bootstrap-admin.enabled=false",
                "reachai.registry.enabled=false",
                "reachai.skill.builtin-bootstrap-enabled=false",
                "reachai.context.personal-memory.outbox-enabled=false",
                "reachai.context.personal-memory.lifecycle-enabled=false"
        })
class AgentSkillAuthoringServiceTest {

    // The Skill fixture contains no approval or memory tables for unrelated background jobs.
    @MockitoBean(name = "taskScheduler")
    private TaskScheduler taskScheduler;

    private static final Path ARTIFACT_ROOT = temporaryArtifactRoot();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("reachai.skill.artifact-root", () -> ARTIFACT_ROOT.toString());
    }

    @Autowired
    private AgentSkillCatalogService catalogService;

    @Autowired
    private AgentSkillAuthoringService authoringService;

    @Autowired
    private AgentSkillMapper skillMapper;

    @Autowired
    private AgentSkillVersionMapper versionMapper;

    @Autowired
    private AgentSkillReviewMapper reviewMapper;

    @BeforeEach
    void cleanTables() {
        reviewMapper.delete(null);
        versionMapper.delete(null);
        skillMapper.delete(null);
    }

    @Test
    void authorNewSkillAndEditFilesCreateImmutableVersionsAndRespectPermissions() {
        PlatformAuthenticatedSession manager = session(10L,
                List.of("skill:read", "skill:import", "skill:review", "skill:publish"),
                "PROJECT", "yudao-erp");

        // 1. Author online without frontmatter -> auto frontmatter + direct publish & default.
        ImportResult created = authoringService.authorNewSkill(new AuthorSkillCommand(
                null,
                "erp-stock-guide",
                "芋道 ERP 库存查询",
                "按商品编码查询实时库存",
                "PROJECT",
                "yudao-erp",
                null,
                "# 操作步骤\n\n1. 先查商品编号\n2. 再查分仓库存\n",
                true,
                "manager",
                10L), manager);

        assertEquals("PUBLISHED", created.version().status());
        assertEquals("1.0.0", created.version().version());
        assertEquals(created.version().id(), created.skill().defaultVersionId());
        FilePreview skillMd = catalogService.previewFile(created.skill().id(), created.version().id(), "SKILL.md");
        assertTrue(skillMd.content().contains("name: erp-stock-guide"));
        assertTrue(skillMd.content().contains("先查商品编号"));

        // 2. Add a companion reference file online -> creates 1.0.1 keeping SKILL.md intact.
        ImportResult v2 = authoringService.editVersionFile(created.skill().id(), created.version().id(),
                new EditFileCommand(
                        "references/warehouses.md",
                        "# 仓库清单\n\n- WH-SH-01 华东主仓\n",
                        null,
                        "补充仓库口径说明",
                        true,
                        "manager",
                        10L), manager);

        assertEquals("1.0.1", v2.version().version());
        assertEquals("PUBLISHED", v2.version().status());
        assertNotEquals(created.version().id(), v2.version().id());
        assertEquals(v2.version().id(), v2.skill().defaultVersionId());
        assertTrue(catalogService.previewFile(created.skill().id(), v2.version().id(), "SKILL.md").content()
                .contains("先查商品编号"));
        assertTrue(catalogService.previewFile(created.skill().id(), v2.version().id(), "references/warehouses.md")
                .content().contains("华东主仓"));

        // 3. Author-only user (no review/publish permission) requesting direct publish stays REVIEW_PENDING.
        PlatformAuthenticatedSession authorOnly = session(11L,
                List.of("skill:read", "skill:import"), "PROJECT", "yudao-erp");
        ImportResult v3 = authoringService.editVersionFile(created.skill().id(), v2.version().id(),
                new EditFileCommand(
                        "SKILL.md",
                        "# 操作步骤\n\n1. 先查商品编号\n2. 再查库存并提醒补货\n",
                        null,
                        "补充补货提醒",
                        true,
                        "dev",
                        11L), authorOnly);
        assertEquals("1.0.2", v3.version().version());
        assertEquals("REVIEW_PENDING", v3.version().status());

        // 4. Manager approves and publishes v3 in one step.
        VersionView publishedV3 = authoringService.approveAndPublish(
                created.skill().id(), v3.version().id(), "核对无误", true, "manager");
        assertEquals("PUBLISHED", publishedV3.status());
        assertEquals(publishedV3.id(), catalogService.detail(created.skill().id()).skill().defaultVersionId());

        // 5. Path traversal is rejected.
        AgentSkillException badPath = assertThrows(AgentSkillException.class, () ->
                authoringService.editVersionFile(created.skill().id(), v3.version().id(),
                        new EditFileCommand("../escape.md", "bad", null, null, false, "manager", 10L), manager));
        assertEquals("SKILL_REQUEST_INVALID", badPath.code());
    }

    private PlatformAuthenticatedSession session(Long userId,
                                                 List<String> permissions,
                                                 String scopeType,
                                                 String scopeValue) {
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(userId);
        user.setUsername("user-" + userId);
        List<PlatformPermissionGrant> grants = permissions.stream()
                .map(p -> new PlatformPermissionGrant(p, scopeType, scopeValue))
                .toList();
        return new PlatformAuthenticatedSession(
                PlatformPrincipal.fromUser(user),
                "session",
                LocalDateTime.now().plusHours(1),
                List.of(),
                permissions,
                grants);
    }

    private static Path temporaryArtifactRoot() {
        try {
            return Files.createTempDirectory("reachai-skill-author-test-");
        } catch (IOException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }
}
