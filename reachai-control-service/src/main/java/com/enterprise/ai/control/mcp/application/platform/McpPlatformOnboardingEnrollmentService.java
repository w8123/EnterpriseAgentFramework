package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.common.registry.RegistryProjectCode;
import com.enterprise.ai.control.identity.CapabilityRegistryEnrollmentGateway;
import com.enterprise.ai.control.identity.CapabilityRegistryEnrollmentGateway.EnrollmentProject;
import com.enterprise.ai.control.identity.PlatformAiApprovalService;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformAuthorizationService;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.application.port.McpPlatformOnboardingResourcesPort;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** A one-use enrollment token can be issued only after its project scope is reviewed. */
@Service
@RequiredArgsConstructor
public class McpPlatformOnboardingEnrollmentService {
    private static final Set<String> SDK_LANGUAGES = Set.of("java", "csharp", "python", "node", "go", "php");
    private final PlatformAiApprovalService approvals;
    private final PlatformAuthorizationService authorization;
    private final CapabilityRegistryEnrollmentGateway enrollments;
    private final McpPlatformOnboardingResourcesPort artifacts;

    public ResponseEntity<?> resources() {
        String baseUrl = McpPlatformIntegrationService.publicBaseUrl();
        if (baseUrl == null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "public ReachAI address is unavailable");
        return ResponseEntity.ok(artifacts.manifest(baseUrl));
    }

    public ResponseEntity<?> request(ConnectionIdentity actor, String projectCode, String name,
                                     String baseUrl, String sdkLanguage, String invocationId) {
        String code = validProjectCode(projectCode);
        if (invocationId == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invocationId is required");
        if (sdkLanguage != null && !SDK_LANGUAGES.contains(sdkLanguage)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的 SDK 技术栈");
        }
        requireProjectWrite(actor, code);
        Map<String, Object> arguments = new LinkedHashMap<>(Map.of(
                "contractVersion", 1, "projectCode", code, "ttlHours", 72, "invocationId", invocationId));
        if (name != null) arguments.put("name", name);
        if (baseUrl != null) arguments.put("baseUrl", baseUrl);
        if (sdkLanguage != null) arguments.put("sdkLanguage", sdkLanguage);
        return ResponseEntity.ok(approvals.prepare(actor, PlatformAiApprovalService.REGISTRY_ENROLLMENT,
                subject(code), arguments));
    }

    public ResponseEntity<?> execute(ConnectionIdentity actor, String approvalId) {
        var claim = approvals.claim(actor, approvalId, PlatformAiApprovalService.REGISTRY_ENROLLMENT);
        EnrollmentProject project;
        try {
            if (!Integer.valueOf(1).equals(claim.arguments().get("contractVersion"))
                    || !Integer.valueOf(72).equals(claim.arguments().get("ttlHours"))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "approved enrollment contract changed");
            }
            String code = validProjectCode((String) claim.arguments().get("projectCode"));
            if (!subject(code).equals(claim.subject())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "approved project changed");
            }
            requireProjectWrite(actor, code);
            project = new EnrollmentProject(code, (String) claim.arguments().get("name"), null, null, null,
                    (String) claim.arguments().get("baseUrl"), null, (String) claim.arguments().get("sdkLanguage"),
                    null, null);
        } catch (RuntimeException denied) {
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_PRE_DISPATCH_FAILED");
            throw denied;
        }

        String code = project.projectCode();
        CapabilityRegistryEnrollmentGateway.IssuedEnrollment issued;
        try {
            issued = enrollments.issue(actor.session(), project);
            if (!code.equals(issued.projectCode())) throw new IllegalStateException("issued project code changed");
        } catch (ResponseStatusException rejected) {
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_EXECUTION_REJECTED");
            throw rejected;
        } catch (RuntimeException failure) {
            approvals.finish(actor, approvalId, "UNKNOWN", "PLATFORM_APPROVAL_EXECUTION_UNKNOWN");
            return ResponseEntity.accepted().body(Map.of("status", "UNKNOWN", "approvalId", approvalId,
                    "projectCode", code, "message", "接入令牌签发结果未知，请先核对原审批和项目管理。"));
        }
        approvals.finish(actor, approvalId, "SUCCEEDED", null);
        return ResponseEntity.ok(Map.of("projectCode", code, "enrollmentToken", issued.enrollmentToken(),
                "expiresAt", issued.expiresAt(), "ttlHours", issued.ttlHours(),
                "message", "项目已保存为待接入。通过受保护的环境变量或密钥管理器提供一次性令牌，启动业务服务后完成首次注册。"));
    }

    private void requireProjectWrite(ConnectionIdentity actor, String code) {
        authorization.requireResourcePermission(actor.session(), PlatformPermissions.PLATFORM_WRITE, "PROJECT", null, code);
    }

    private static String validProjectCode(String code) {
        try {
            String normalized = RegistryProjectCode.normalize(code);
            if (!normalized.equals(code)) throw new IllegalArgumentException("projectCode is not canonical");
            return normalized;
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "projectCode must be canonical and contain at most 96 lowercase letters, numbers, underscores or hyphens", invalid);
        }
    }

    private static String subject(String code) {
        return "REGISTRY_ENROLLMENT:" + code;
    }
}
