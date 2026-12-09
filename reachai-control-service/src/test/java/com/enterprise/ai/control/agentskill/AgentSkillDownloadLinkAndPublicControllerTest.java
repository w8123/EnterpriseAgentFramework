package com.enterprise.ai.control.agentskill;

import com.enterprise.ai.control.agentskill.AgentSkillContracts.BindingDescriptor;
import com.enterprise.ai.control.agentskill.AgentSkillContracts.DownloadLinkView;
import com.enterprise.ai.control.agentskill.AgentSkillContracts.SkillSummary;
import com.enterprise.ai.control.agentskill.AgentSkillContracts.VersionView;
import com.enterprise.ai.control.config.web.AgentSkillExceptionHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AgentSkillDownloadLinkAndPublicControllerTest {

    private static final byte[] SIGNING_KEY = "test-signing-key-32-bytes-length".getBytes(StandardCharsets.UTF_8);
    private static final Instant FIXED_NOW = Instant.parse("2026-12-08T06:00:00Z");

    private AgentSkillCatalogService catalogService;
    private AgentSkillDownloadLinkService downloadLinkService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        catalogService = mock(AgentSkillCatalogService.class);
        downloadLinkService = new AgentSkillDownloadLinkService(
                catalogService,
                new ObjectMapper(),
                SIGNING_KEY,
                Clock.fixed(FIXED_NOW, ZoneOffset.UTC));
        AgentSkillPublicDownloadController controller =
                new AgentSkillPublicDownloadController(catalogService, downloadLinkService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new AgentSkillExceptionHandler())
                .build();
    }

    @Test
    void publicLatestAndExactVersionDownloadReturnZipForPublishedPublicSkills() throws Exception {
        byte[] zipBytes = "PK-test-zip".getBytes(StandardCharsets.UTF_8);
        SkillSummary skill = skill(11L, "reachai", "agent-ai-coding", "PUBLIC");
        VersionView version = version(21L, 11L, "0.1.3-beta.1", "PUBLISHED");
        when(catalogService.publicPublishedPackage("reachai", "agent-ai-coding", null))
                .thenReturn(new BindingDescriptor(skill, version));
        when(catalogService.publicPublishedPackage("reachai", "agent-ai-coding", "0.1.3-beta.1"))
                .thenReturn(new BindingDescriptor(skill, version));
        when(catalogService.packageBytes(version)).thenReturn(zipBytes);

        mockMvc.perform(get("/api/skills/public/reachai/agent-ai-coding/latest.zip"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-ReachAI-Skill-SHA256", version.sourceSha256()))
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "application/zip"))
                .andExpect(content().bytes(zipBytes));

        mockMvc.perform(get("/api/skills/public/reachai/agent-ai-coding/versions/0.1.3-beta.1.zip"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-ReachAI-Skill-SHA256", version.sourceSha256()))
                .andExpect(content().bytes(zipBytes));
    }

    @Test
    void signedTemporaryLinkDownloadsPublishedPrivateSkillAndRejectsTamperedExpiredOrRevokedLinks() throws Exception {
        byte[] zipBytes = "PK-private-zip".getBytes(StandardCharsets.UTF_8);
        SkillSummary skill = skill(15L, "community", "erp-stock-query", "PROJECT");
        VersionView version = version(31L, 15L, "1.2.0", "PUBLISHED");
        when(catalogService.publishedVersionPackage(15L, 31L))
                .thenReturn(new BindingDescriptor(skill, version));
        when(catalogService.packageBytes(15L, 31L)).thenReturn(zipBytes);

        DownloadLinkView link = downloadLinkService.issue(skill, version, 3600L, "https://console.example.com");
        assertTrue(link.url().startsWith("https://console.example.com/api/skills/downloads/"));
        assertTrue(link.url().endsWith("/erp-stock-query-1.2.0.zip"));
        String path = link.url().substring("https://console.example.com".length());

        mockMvc.perform(get(path))
                .andExpect(status().isOk())
                .andExpect(header().string("X-ReachAI-Skill-SHA256", version.sourceSha256()))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, private"))
                .andExpect(content().bytes(zipBytes));

        // Tampered token fails closed as 404.
        String tamperedPath = path.replace("/downloads/", "/downloads/X");
        mockMvc.perform(get(tamperedPath))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SKILL_NOT_FOUND"));

        // Expired token returns 410 Gone.
        AgentSkillDownloadLinkService expiredClockService = new AgentSkillDownloadLinkService(
                catalogService,
                new ObjectMapper(),
                SIGNING_KEY,
                Clock.fixed(FIXED_NOW.plusSeconds(3601), ZoneOffset.UTC));
        MockMvc expiredMvc = MockMvcBuilders.standaloneSetup(
                        new AgentSkillPublicDownloadController(catalogService, expiredClockService))
                .setControllerAdvice(new AgentSkillExceptionHandler())
                .build();
        expiredMvc.perform(get(path))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("SKILL_DOWNLOAD_LINK_EXPIRED"));

        // Once the version is revoked/unpublished, existing tokens stop working immediately.
        when(catalogService.publishedVersionPackage(15L, 31L))
                .thenThrow(AgentSkillException.notFound("Published Skill version not found"));
        mockMvc.perform(get(path))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SKILL_NOT_FOUND"));
    }

    @Test
    void issueRejectsUnpublishedVersionsAndOutOfRangeTtl() {
        SkillSummary skill = skill(15L, "community", "erp-stock-query", "PROJECT");
        VersionView draft = version(31L, 15L, "1.2.0", "REVIEW_PENDING");
        AgentSkillException unpublished = assertThrows(AgentSkillException.class,
                () -> downloadLinkService.issue(skill, draft, 3600L, "https://console.example.com"));
        assertEquals("SKILL_VERSION_STATE_INVALID", unpublished.code());

        VersionView published = version(32L, 15L, "1.2.1", "PUBLISHED");
        AgentSkillException tooLong = assertThrows(AgentSkillException.class,
                () -> downloadLinkService.issue(skill, published, 999_999L, "https://console.example.com"));
        assertEquals("SKILL_REQUEST_INVALID", tooLong.code());
    }

    @Test
    void requestBaseUrlPreservesNginxForwardedProtoAndCustomPortFromHostHeader() {
        MockHttpServletRequest proxied = new MockHttpServletRequest();
        proxied.setScheme("http");
        proxied.setServerName("127.0.0.1");
        proxied.setServerPort(18603);
        proxied.addHeader("X-Forwarded-Proto", "https");
        proxied.addHeader("Host", "reachaiconsole.w8123.com:9443");
        assertEquals("https://reachaiconsole.w8123.com:9443",
                AgentSkillDownloadLinkService.requestBaseUrl(proxied));

        MockHttpServletRequest direct = new MockHttpServletRequest();
        direct.setScheme("http");
        direct.setServerName("localhost");
        direct.setServerPort(18603);
        assertEquals("http://localhost:18603",
                AgentSkillDownloadLinkService.requestBaseUrl(direct));
    }

    private SkillSummary skill(Long id, String publisher, String name, String visibility) {
        return new SkillSummary(
                id, publisher, name, name, "说明", visibility,
                7L, "PROJECT".equals(visibility) ? "erp" : null, "ACTIVE",
                21L, 21L, 1L, LocalDateTime.now(), "1.0.0", "PUBLISHED", "1.0.0");
    }

    private VersionView version(Long id, Long skillId, String version, String status) {
        LocalDateTime now = LocalDateTime.now();
        return new VersionView(
                id, skillId, version, status, "UPLOAD", "skill.zip",
                "a".repeat(64), "b".repeat(64), 100L,
                null, null, false, null, null, null, null, null,
                null, null, null, null, now, now);
    }
}
