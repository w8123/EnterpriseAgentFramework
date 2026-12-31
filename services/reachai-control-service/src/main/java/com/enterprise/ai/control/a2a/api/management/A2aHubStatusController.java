package com.enterprise.ai.control.a2a.api.management;

import com.enterprise.ai.control.a2a.domain.publication.A2aPublicationRevision;
import com.enterprise.ai.control.a2a.infrastructure.A2aHubProperties;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/a2a-hub")
@RequiredArgsConstructor
public class A2aHubStatusController {

    private final A2aHubProperties properties;
    private final A2aHubManagementAccess access;

    @GetMapping("/status")
    public StatusView status(HttpServletRequest request) {
        access.require(request, A2aHubManagementAccess.READ);
        return new StatusView(properties.isEnabled(), A2aPublicationRevision.PROTOCOL_VERSION);
    }

    public record StatusView(boolean protocolEnabled, String protocolVersion) {
    }
}
