package com.enterprise.ai.control.identity.sso;

import org.springframework.util.StringUtils;

import java.util.Locale;
import java.util.Set;

/**
 * Mobile / IM web-app silent OAuth configuration (WeCom 企业微信 & Feishu 飞书),
 * stored in {@code control_platform_auth_provider} with {@code provider_type = IM_OAUTH}.
 */
public record ImSsoProvider(
        String code,
        String label,
        boolean active,
        String corpId,
        String agentId,
        String appId,
        String secretCipher,
        String authorizeUrl,
        String apiBaseUrl,
        String verifyFileName,
        String verifyFileContent) {

    public static final String TYPE = "IM_OAUTH";
    public static final String WECOM = "wecom";
    public static final String FEISHU = "feishu";
    public static final Set<String> SUPPORTED_CODES = Set.of(WECOM, FEISHU);

    public static final String DEFAULT_WECOM_AUTHORIZE_URL = "https://open.weixin.qq.com/connect/oauth2/authorize";
    public static final String DEFAULT_WECOM_API_BASE_URL = "https://qyapi.weixin.qq.com";
    public static final String DEFAULT_FEISHU_AUTHORIZE_URL = "https://accounts.feishu.cn/open-apis/authen/v1/authorize";
    public static final String DEFAULT_FEISHU_API_BASE_URL = "https://open.feishu.cn";

    public ImSsoProvider {
        code = normalizeCode(code);
        label = StringUtils.hasText(label) ? label.trim() : defaultLabel(code);
        corpId = trimToNull(corpId);
        agentId = trimToNull(agentId);
        appId = trimToNull(appId);
        secretCipher = trimToNull(secretCipher);
        authorizeUrl = trimTrailingSlash(StringUtils.hasText(authorizeUrl)
                ? authorizeUrl : defaultAuthorizeUrl(code));
        apiBaseUrl = trimTrailingSlash(StringUtils.hasText(apiBaseUrl)
                ? apiBaseUrl : defaultApiBaseUrl(code));
        verifyFileName = trimToNull(verifyFileName);
        verifyFileContent = trimToNull(verifyFileContent);
    }

    public static ImSsoProvider empty(String rawCode) {
        String normalized = normalizeCode(rawCode);
        return new ImSsoProvider(
                normalized,
                defaultLabel(normalized),
                false,
                null,
                null,
                null,
                null,
                defaultAuthorizeUrl(normalized),
                defaultApiBaseUrl(normalized),
                null,
                null);
    }

    public static String normalizeCode(String rawCode) {
        if (!StringUtils.hasText(rawCode)) {
            throw new IllegalArgumentException("IM 认证源编码不能为空");
        }
        String normalized = rawCode.trim().toLowerCase(Locale.ROOT);
        if (!SUPPORTED_CODES.contains(normalized)) {
            throw new IllegalArgumentException("仅支持企业微信（wecom）与飞书（feishu）认证源");
        }
        return normalized;
    }

    public static String defaultLabel(String normalizedCode) {
        return FEISHU.equals(normalizedCode) ? "飞书" : "企业微信";
    }

    public static String defaultAuthorizeUrl(String normalizedCode) {
        return FEISHU.equals(normalizedCode) ? DEFAULT_FEISHU_AUTHORIZE_URL : DEFAULT_WECOM_AUTHORIZE_URL;
    }

    public static String defaultApiBaseUrl(String normalizedCode) {
        return FEISHU.equals(normalizedCode) ? DEFAULT_FEISHU_API_BASE_URL : DEFAULT_WECOM_API_BASE_URL;
    }

    public boolean isWecom() {
        return WECOM.equals(code);
    }

    public boolean isFeishu() {
        return FEISHU.equals(code);
    }

    public boolean secretPresent() {
        return StringUtils.hasText(secretCipher);
    }

    public boolean usable(boolean cipherAvailable) {
        if (!active || !cipherAvailable || !secretPresent()
                || !StringUtils.hasText(authorizeUrl) || !StringUtils.hasText(apiBaseUrl)) {
            return false;
        }
        if (isWecom()) {
            return StringUtils.hasText(corpId) && StringUtils.hasText(agentId);
        }
        return StringUtils.hasText(appId);
    }

    private static String trimToNull(String value) {
        if (!StringUtils.hasText(value)) return null;
        return value.trim();
    }

    private static String trimTrailingSlash(String value) {
        if (!StringUtils.hasText(value)) return null;
        String trimmed = value.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}
