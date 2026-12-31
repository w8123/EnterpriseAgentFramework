package com.enterprise.ai.control.identity;

import com.enterprise.ai.common.registry.RegistryProjectCode;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** Control-to-Capability adapter for issuing a one-time registry enrollment token. */
@Component
public class CapabilityRegistryEnrollmentGateway {

    static final String PATH = "/internal/capability/registry/enrollments";

    private final RestTemplate restTemplate;
    private final String capabilityServiceUrl;
    private final ObjectMapper objectMapper;
    private final InternalServiceAuthSigner signer;

    @Autowired
    public CapabilityRegistryEnrollmentGateway(RestTemplateBuilder builder,
                                               @Value("${services.capability-service.url:http://localhost:18605}")
                                               String capabilityServiceUrl,
                                               ObjectMapper objectMapper,
                                               InternalServiceAuthSigner signer) {
        this(builder.build(), capabilityServiceUrl, objectMapper, signer);
    }

    CapabilityRegistryEnrollmentGateway(RestTemplate restTemplate,
                                        String capabilityServiceUrl,
                                        ObjectMapper objectMapper,
                                        InternalServiceAuthSigner signer) {
        this.restTemplate = restTemplate;
        this.capabilityServiceUrl = normalizeBaseUrl(capabilityServiceUrl);
        this.objectMapper = objectMapper;
        this.signer = signer;
    }

    public IssuedEnrollment issue(PlatformAuthenticatedSession session, EnrollmentProject project) {
        if (session == null || session.user() == null || session.user().getId() == null) {
            throw new IllegalArgumentException("a live platform session is required");
        }
        if (!signer.secretConfigured()) {
            throw new IllegalStateException("REACHAI_INTERNAL_SERVICE_SECRET is required before Enrollment Tokens can be issued");
        }
        try {
            byte[] bodyBytes = objectMapper.writeValueAsBytes(project);
            Map<String, String> signed = signer.sign(
                    "POST", PATH, "PLATFORM_SESSION", String.valueOf(session.user().getId()), bodyBytes);
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.setAccept(java.util.List.of(MediaType.APPLICATION_JSON));
            signed.forEach(headers::set);
            ResponseEntity<String> response = restTemplate.exchange(
                    capabilityServiceUrl + PATH, HttpMethod.POST, new HttpEntity<>(bodyBytes, headers), String.class);
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw new IllegalStateException("Capability service rejected Enrollment Token issuance");
            }
            JsonNode root = objectMapper.readTree(response.getBody() == null ? "{}" : response.getBody());
            String token = text(root, "enrollmentToken");
            String normalizedProjectCode = text(root, "projectCode");
            String expiresAt = text(root, "expiresAt");
            JsonNode ttl = root.path("ttlHours");
            if (!ttl.isIntegralNumber() || !ttl.canConvertToInt() || ttl.intValue() <= 0
                    || !StringUtils.hasText(token) || !StringUtils.hasText(normalizedProjectCode)
                    || !StringUtils.hasText(expiresAt)) {
                throw new IllegalStateException("Capability service returned an invalid Enrollment Token response");
            }
            return new IssuedEnrollment(token, normalizedProjectCode, expiresAt, ttl.intValue());
        } catch (HttpClientErrorException.BadRequest invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "项目编码或 SDK 接入配置无效", invalid);
        } catch (HttpClientErrorException.Conflict conflict) {
            String reason = Boolean.TRUE.equals(project.createOnly())
                    ? "项目名称或编码已被使用。待接入项目可从列表继续接入"
                    : "项目已注册或项目名称、编码已被使用";
            throw new ResponseStatusException(HttpStatus.CONFLICT, reason, conflict);
        } catch (RestClientException unavailable) {
            throw new IllegalStateException("Capability service is unavailable for Enrollment Token issuance", unavailable);
        } catch (Exception failure) {
            throw failure instanceof IllegalStateException state ? state
                    : new IllegalStateException("Enrollment Token issuance failed", failure);
        }
    }

    private static String text(JsonNode root, String name) {
        return root != null && root.hasNonNull(name) ? root.path(name).asText().trim() : null;
    }

    private static String normalizeBaseUrl(String raw) {
        String value = raw == null ? "" : raw.trim();
        return StringUtils.hasText(value) ? value.replaceAll("/+$", "") : "http://localhost:18605";
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EnrollmentProject(String projectCode, String name, String environment, String owner, String visibility,
                                    String baseUrl, String contextPath, String sdkLanguage, Boolean createOnly,
                                    Long projectId, String projectBackground) {
        public EnrollmentProject(String projectCode, String name, String environment, String owner, String visibility,
                                 String baseUrl, String contextPath, String sdkLanguage, Boolean createOnly, Long projectId) {
            this(projectCode, name, environment, owner, visibility, baseUrl, contextPath, sdkLanguage,
                    createOnly, projectId, null);
        }

        public EnrollmentProject {
            projectCode = projectCode == null || projectCode.isBlank() ? "" : RegistryProjectCode.normalize(projectCode);
        }
    }

    public record IssuedEnrollment(String enrollmentToken, String projectCode, String expiresAt, int ttlHours) {
    }
}
