package com.enterprise.ai.control.platform.sso;

import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.identity.sso.BusinessSsoSecretCipher;
import com.enterprise.ai.control.identity.sso.ImSsoProvider;
import com.enterprise.ai.control.identity.sso.ImSsoProviderStore;
import com.enterprise.ai.control.mcp.infrastructure.McpHubProperties;
import com.enterprise.ai.control.platform.PlatformPublicOrigin;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 平台管理 → 认证源: configure WeCom (企业微信) and Feishu (飞书) mobile silent OAuth2 sign-in.
 * Application secrets are AES-GCM encrypted at rest and never returned to the browser.
 */
@RestController
@RequiredArgsConstructor
public class ImSsoAdminController {

    private static final Pattern WECOM_VERIFY_FILE = Pattern.compile("WW_verify_[A-Za-z0-9]{4,128}\\.txt");

    private final ImSsoProviderStore store;
    private final ImSsoService service;
    private final BusinessSsoSecretCipher cipher;
    private final PlatformRequestAuthorization requestAuthorization;
    private final PlatformAuthAuditService audit;
    private final McpHubProperties properties;

    @GetMapping("/api/platform/im-sso-providers")
    public ResponseEntity<ImSsoProviderList> list(HttpServletRequest request) {
        requireAdmin(request);
        String origin = PlatformPublicOrigin.resolve(properties, request);
        return ResponseEntity.ok(new ImSsoProviderList(
                origin,
                origin + ImSsoService.CALLBACK_PATH,
                cipher.available(),
                store.listAll().stream().map(ImSsoAdminController::toView).toList()));
    }

    @PutMapping("/api/platform/im-sso-providers/{code}")
    @Transactional
    public ResponseEntity<ImSsoProviderView> save(
            HttpServletRequest request,
            @PathVariable String code,
            @RequestBody ImSsoProviderCommand command) {
        PlatformAuthenticatedSession actor = requireAdmin(request);
        if (command == null) {
            throw badRequest("请填写认证源配置");
        }
        String normalizedCode;
        try {
            normalizedCode = ImSsoProvider.normalizeCode(code);
        } catch (IllegalArgumentException unsupported) {
            throw badRequest(unsupported.getMessage());
        }

        ImSsoProvider existing = store.findOrEmpty(normalizedCode);
        String secretCipher = existing.secretCipher();
        if (StringUtils.hasText(command.secret())) {
            if (!cipher.available()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "服务器未配置加密密钥，暂时不能保存应用密钥");
            }
            secretCipher = cipher.encryptWithAad(command.secret().trim(), ImSsoService.aadFor(normalizedCode));
        }

        boolean active = Boolean.TRUE.equals(command.active());
        String corpId = trimMax(command.corpId(), "企业 ID (CorpID)", 128);
        String agentId = trimMax(command.agentId(), "应用 AgentId", 64);
        String appId = trimMax(command.appId(), "应用 App ID", 128);
        String authorizeUrl = validateOptionalUrl(command.authorizeUrl(), "网页授权地址",
                ImSsoProvider.defaultAuthorizeUrl(normalizedCode));
        String apiBaseUrl = validateOptionalUrl(command.apiBaseUrl(), "开放接口地址",
                ImSsoProvider.defaultApiBaseUrl(normalizedCode));
        String verifyFileName = trimMax(command.verifyFileName(), "域名校验文件名", 160);
        String verifyFileContent = trimMax(command.verifyFileContent(), "域名校验文件内容", 512);

        if (StringUtils.hasText(verifyFileName) && !WECOM_VERIFY_FILE.matcher(verifyFileName).matches()) {
            throw badRequest("企微可信域名校验文件名格式应为 WW_verify_xxx.txt");
        }
        if (active) {
            if (!StringUtils.hasText(secretCipher)) {
                throw badRequest("启用前请填写应用 Secret");
            }
            if (ImSsoProvider.WECOM.equals(normalizedCode)) {
                if (!StringUtils.hasText(corpId) || !StringUtils.hasText(agentId)) {
                    throw badRequest("启用企业微信免登需填写企业 ID（CorpID）与应用 AgentId");
                }
            } else if (!StringUtils.hasText(appId)) {
                throw badRequest("启用飞书免登需填写飞书应用 App ID");
            }
        }

        ImSsoProvider saved = store.save(new ImSsoProvider(
                normalizedCode,
                StringUtils.hasText(command.label()) ? trimMax(command.label(), "显示名称", 64) : existing.label(),
                active,
                corpId,
                agentId,
                appId,
                secretCipher,
                authorizeUrl,
                apiBaseUrl,
                verifyFileName,
                verifyFileContent));
        service.invalidateCachedToken(normalizedCode);

        audit.record(actor, "PLATFORM_IM_SSO_PROVIDER_SAVED", "AUTH_PROVIDER", normalizedCode,
                Map.of(
                        "provider", normalizedCode,
                        "active", saved.active(),
                        "secretPresent", saved.secretPresent()));
        return ResponseEntity.ok(toView(saved));
    }

    private PlatformAuthenticatedSession requireAdmin(HttpServletRequest request) {
        return requestAuthorization.requireGlobalPermission(request, PlatformPermissions.PLATFORM_ADMIN);
    }

    private static ImSsoProviderView toView(ImSsoProvider p) {
        return new ImSsoProviderView(
                p.code(),
                p.label(),
                p.active(),
                p.corpId(),
                p.agentId(),
                p.appId(),
                p.secretPresent(),
                p.authorizeUrl(),
                p.apiBaseUrl(),
                p.verifyFileName(),
                p.verifyFileContent());
    }

    private static String trimMax(String raw, String label, int max) {
        if (!StringUtils.hasText(raw)) return null;
        String trimmed = raw.trim();
        if (trimmed.length() > max) {
            throw badRequest(label + "长度不能超过 " + max + " 个字符");
        }
        return trimmed;
    }

    private static String validateOptionalUrl(String raw, String label, String fallback) {
        String target = StringUtils.hasText(raw) ? raw.trim() : fallback;
        URI uri;
        try {
            uri = URI.create(target);
        } catch (IllegalArgumentException invalid) {
            throw badRequest(label + "不是合法的 URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if ((!"https".equals(scheme) && !"http".equals(scheme)) || !StringUtils.hasText(uri.getHost())) {
            throw badRequest(label + "必须为 http 或 https 地址");
        }
        return target;
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    public record ImSsoProviderList(
            String publicOrigin,
            String callbackUrl,
            boolean cipherAvailable,
            List<ImSsoProviderView> providers) {
    }

    public record ImSsoProviderView(
            String code,
            String label,
            boolean active,
            String corpId,
            String agentId,
            String appId,
            boolean secretPresent,
            String authorizeUrl,
            String apiBaseUrl,
            String verifyFileName,
            String verifyFileContent) {
    }

    public record ImSsoProviderCommand(
            String label,
            Boolean active,
            String corpId,
            String agentId,
            String appId,
            String secret,
            String authorizeUrl,
            String apiBaseUrl,
            String verifyFileName,
            String verifyFileContent) {
    }
}
