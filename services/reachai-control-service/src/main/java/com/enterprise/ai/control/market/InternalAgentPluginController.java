package com.enterprise.ai.control.market;

import com.enterprise.ai.control.internalauth.ControlInternalServiceAuthVerifier;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.List;

@RestController
@RequiredArgsConstructor
public class InternalAgentPluginController {
    private final ControlInternalServiceAuthVerifier auth;
    private final AgentPluginCatalog catalog;

    @PostMapping("/internal/control/agent-plugins/resolve")
    public List<AgentPluginCatalog.Resolved> resolve(HttpServletRequest request, @RequestBody byte[] body) throws IOException {
        auth.requireRuntime(request, body);
        PluginPackage.check(body.length <= 8192, "插件引用过大");
        return catalog.resolve(PluginPackage.JSON.readTree(body));
    }
}
