package com.enterprise.ai.control.identity;

import com.enterprise.ai.control.internalauth.ControlInternalServiceAuthVerifier;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;

/** Runtime supplies the attested application and dependency IDs from the selected execution version. */
@RestController
@RequiredArgsConstructor
public class InternalResourceAccessController {
    public static final String PATH = "/internal/control/resource-access/check";
    private final ControlInternalServiceAuthVerifier auth;
    private final ResourceAccessService access;
    private final ObjectMapper json;

    public record Check(String appKind, String appId, String resourceKind, String resourceId) {}
    public record Decision(boolean allowed, boolean externalQuery) {}

    @PostMapping(PATH)
    public Decision check(HttpServletRequest request, @RequestBody byte[] body) {
        auth.requireRuntime(request, body);
        Check check;
        try {
            check = json.readValue(body, Check.class);
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid resource access request", e);
        }
        boolean allowed = check != null && access.allowsUse(check.appKind(), check.appId(),
                check.resourceKind(), check.resourceId());
        return new Decision(allowed, allowed && "WORKFLOW".equals(check.appKind())
                && "KNOWLEDGE".equals(check.resourceKind())
                && access.allowsExternalQuery(check.appId(), check.resourceId()));
    }
}
