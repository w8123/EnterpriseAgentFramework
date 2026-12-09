package com.enterprise.ai.control.agentskill;

import com.enterprise.ai.control.agentskill.AgentSkillContracts.BindingDescriptor;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

/**
 * Unauthenticated package download endpoints for external AI tools:
 * - Public published Skills via stable publisher/name URLs
 * - Private/project/shared published Skills via short-lived HMAC-signed tokens
 */
@RestController
@RequestMapping("/api/skills")
public class AgentSkillPublicDownloadController {

    private final AgentSkillCatalogService catalogService;
    private final AgentSkillDownloadLinkService downloadLinkService;

    public AgentSkillPublicDownloadController(AgentSkillCatalogService catalogService,
                                              AgentSkillDownloadLinkService downloadLinkService) {
        this.catalogService = catalogService;
        this.downloadLinkService = downloadLinkService;
    }

    @GetMapping("/public/{publisher}/{name}/latest.zip")
    public ResponseEntity<byte[]> downloadPublicLatest(@PathVariable String publisher,
                                                       @PathVariable String name) {
        BindingDescriptor descriptor = catalogService.publicPublishedPackage(publisher, name, null);
        byte[] body = catalogService.packageBytes(descriptor.version());
        String filename = AgentSkillDownloadLinkService.zipFilename(
                descriptor.skill().name(), descriptor.version().version());
        return zipResponse(filename, descriptor.version().sourceSha256(), body, false);
    }

    @GetMapping("/public/{publisher}/{name}/versions/{version}.zip")
    public ResponseEntity<byte[]> downloadPublicVersion(@PathVariable String publisher,
                                                        @PathVariable String name,
                                                        @PathVariable String version) {
        BindingDescriptor descriptor = catalogService.publicPublishedPackage(publisher, name, version);
        byte[] body = catalogService.packageBytes(descriptor.version());
        String filename = AgentSkillDownloadLinkService.zipFilename(
                descriptor.skill().name(), descriptor.version().version());
        return zipResponse(filename, descriptor.version().sourceSha256(), body, false);
    }

    @GetMapping({"/downloads/{token}", "/downloads/{token}/{filename}"})
    public ResponseEntity<byte[]> downloadSigned(@PathVariable String token,
                                                 @PathVariable(required = false) String filename) {
        AgentSkillDownloadLinkService.ResolvedDownload download = downloadLinkService.resolveAndLoad(token);
        return zipResponse(download.filename(), download.sha256(), download.body(), true);
    }

    private ResponseEntity<byte[]> zipResponse(String filename,
                                               String sha256,
                                               byte[] body,
                                               boolean privateTemporary) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(filename, StandardCharsets.UTF_8)
                        .build()
                        .toString())
                .header("X-ReachAI-Skill-SHA256", sha256)
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType("application/zip"))
                .contentLength(body.length);
        if (privateTemporary) {
            builder.cacheControl(CacheControl.noStore().cachePrivate());
        }
        return builder.body(body);
    }
}
