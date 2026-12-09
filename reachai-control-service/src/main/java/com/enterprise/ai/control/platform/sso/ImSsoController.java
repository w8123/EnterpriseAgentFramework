package com.enterprise.ai.control.platform.sso;

import com.enterprise.ai.control.identity.sso.ImSsoProviderStore;
import com.enterprise.ai.control.mcp.infrastructure.McpHubProperties;
import com.enterprise.ai.control.platform.PlatformPublicOrigin;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Public endpoints for WeCom (企业微信) and Feishu (飞书) mobile silent OAuth2 sign-in
 * and WeCom trusted-domain verification file hosting.
 */
@RestController
@RequiredArgsConstructor
public class ImSsoController {

    private final ImSsoService service;
    private final ImSsoProviderStore store;
    private final McpHubProperties properties;

    @GetMapping("/api/platform/auth/im-sso/providers")
    public ResponseEntity<ImSsoService.PublicImLoginStatus> providers(HttpServletRequest request) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(service.publicStatus(request));
    }

    @GetMapping("/api/platform/auth/im-sso/{provider}/start")
    public ResponseEntity<Void> start(
            @PathVariable String provider,
            @RequestParam(required = false) String redirect,
            HttpServletRequest request) {
        try {
            ImSsoService.RedirectOutcome started = service.startFlow(
                    provider, PlatformPublicOrigin.resolve(properties, request), redirect);
            return redirectResponse(started.location(), started.cookies());
        } catch (BusinessSsoException failure) {
            String location = "/login?sso_error="
                    + URLEncoder.encode(failure.getMessage(), StandardCharsets.UTF_8)
                    + "&im_skip=1";
            return redirectResponse(location, List.of());
        }
    }

    @GetMapping("/api/platform/auth/im-sso/callback")
    public ResponseEntity<Void> callback(
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String error,
            HttpServletRequest request) {
        ImSsoService.RedirectOutcome outcome = service.callback(code, state, error, request);
        return redirectResponse(outcome.location(), outcome.cookies());
    }

    /** Hosts WeCom trusted-domain verification file ({@code WW_verify_xxx.txt}) when configured by an admin. */
    @GetMapping(value = "/WW_verify_{token}.txt", produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> wecomVerifyFile(@PathVariable String token) {
        if (token == null || !token.matches("[A-Za-z0-9]{4,128}")) {
            return ResponseEntity.notFound().build();
        }
        String fileName = "WW_verify_" + token + ".txt";
        return store.resolveWecomVerifyContent(fileName)
                .map(content -> ResponseEntity.ok()
                        .contentType(new MediaType(MediaType.TEXT_PLAIN, StandardCharsets.UTF_8))
                        .body(content))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    private static ResponseEntity<Void> redirectResponse(String location, List<String> cookies) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(HttpStatus.FOUND)
                .header(HttpHeaders.LOCATION, location)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("Referrer-Policy", "no-referrer");
        if (cookies != null && !cookies.isEmpty()) {
            builder.header(HttpHeaders.SET_COOKIE, cookies.toArray(new String[0]));
        }
        return builder.build();
    }
}
