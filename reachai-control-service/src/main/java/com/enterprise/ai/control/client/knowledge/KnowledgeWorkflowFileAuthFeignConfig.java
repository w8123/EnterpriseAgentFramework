package com.enterprise.ai.control.client.knowledge;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import feign.RequestInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.util.UUID;

/**
 * Per-client Feign interceptor signing Control → Knowledge workflow ephemeral file calls
 * with {@link InternalServiceAuthHeaders#CALLER_CONTROL} and {@code WORKFLOW_EPHEMERAL_FILE}.
 */
public class KnowledgeWorkflowFileAuthFeignConfig {

    public static final String SOURCE = "WORKFLOW_EPHEMERAL_FILE";
    public static final String ACTOR_ID = "control-workflow-file";

    @Bean
    public RequestInterceptor knowledgeWorkflowFileAuthInterceptor(
            @Value("${reachai.internal.service-secret:${REACHAI_INTERNAL_SERVICE_SECRET:}}") String serviceSecret) {
        String secret = serviceSecret == null ? "" : serviceSecret.trim();
        return template -> {
            if (!StringUtils.hasText(secret) || template == null) {
                return;
            }
            String timestamp = String.valueOf(System.currentTimeMillis());
            String nonce = UUID.randomUUID().toString();
            byte[] body = template.body() == null ? new byte[0] : template.body();
            String bodySha256 = InternalServiceHmac.bodySha256Hex(body);
            String path = normalizedPath(template.url());
            String canonical = InternalServiceHmac.canonical(
                    template.method(),
                    path,
                    InternalServiceAuthHeaders.CALLER_CONTROL,
                    SOURCE,
                    "default",
                    ACTOR_ID,
                    timestamp,
                    nonce,
                    bodySha256);
            setHeader(template, InternalServiceAuthHeaders.CALLER, InternalServiceAuthHeaders.CALLER_CONTROL);
            setHeader(template, InternalServiceAuthHeaders.TIMESTAMP, timestamp);
            setHeader(template, InternalServiceAuthHeaders.NONCE, nonce);
            setHeader(template, InternalServiceAuthHeaders.IDENTITY_SOURCE, SOURCE);
            setHeader(template, InternalServiceAuthHeaders.IDENTITY_TENANT_ID, "default");
            setHeader(template, InternalServiceAuthHeaders.IDENTITY_USER_ID, ACTOR_ID);
            setHeader(template, InternalServiceAuthHeaders.BODY_SHA256, bodySha256);
            setHeader(template, InternalServiceAuthHeaders.SIGNATURE, InternalServiceHmac.sign(secret, canonical));
        };
    }

    static String normalizedPath(String rawUrl) {
        String url = rawUrl == null ? "" : rawUrl;
        String path = url.startsWith("http://") || url.startsWith("https://")
                ? URI.create(url).getRawPath() : url;
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        if (path.startsWith("/ai/")) {
            path = path.substring(3);
        } else if ("/ai".equals(path)) {
            path = "/";
        }
        return path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }

    private static void setHeader(feign.RequestTemplate template, String name, String value) {
        template.removeHeader(name);
        template.header(name, value);
    }
}
