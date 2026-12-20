package com.enterprise.ai.control.prompt;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformDelegatedRequestScope;
import com.enterprise.ai.control.mcp.application.port.McpPlatformPromptRegistryPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

@Component
@RequiredArgsConstructor
final class PromptRegistryMcpPlatformAdapter implements McpPlatformPromptRegistryPort {

    private final PromptRegistryController controller;
    private final PlatformDelegatedRequestScope scope;
    private final ObjectMapper objectMapper;

    @Override
    @SuppressWarnings("unchecked")
    public ResponseEntity<?> call(PlatformAuthenticatedSession actor,
                                  Operation operation,
                                  String projectCode,
                                  String promptKey,
                                  Map<String, Object> arguments) {
        Map<String, Object> args = arguments == null ? Map.of() : arguments;
        return scope.run(actor, request -> switch (operation) {
            case LIST -> ResponseEntity.ok(controller.listTemplates(request, projectCode));
            case GET -> ResponseEntity.ok(controller.getPrompt(
                    request,
                    promptKey,
                    projectCode,
                    intOrNull(args.get("version")),
                    strOrNull(args.get("label"))));
            case VERSIONS -> ResponseEntity.ok(controller.listVersions(request, promptKey, projectCode));
            case DIFF -> ResponseEntity.ok(controller.diffVersions(
                    request,
                    promptKey,
                    projectCode,
                    requiredInt(args.get("fromVersion"), "fromVersion"),
                    requiredInt(args.get("toVersion"), "toVersion")));
            case RENDER -> ResponseEntity.ok(controller.renderPrompt(
                    request,
                    promptKey,
                    new PromptRegistryController.RenderPromptRequest(
                            projectCode,
                            intOrNull(args.get("version")),
                            strOrNull(args.get("label")),
                            args.get("variables") instanceof Map<?, ?> m
                                    ? (Map<String, Object>) m : Map.of())));
            case PUBLISH_VERSION -> {
                Map<String, Object> payload = new LinkedHashMap<>(args);
                payload.put("projectCode", projectCode);
                payload.put("promptKey", promptKey);
                ControlPromptRegistryService.PublishPromptCommand cmd = objectMapper.convertValue(
                        payload, ControlPromptRegistryService.PublishPromptCommand.class);
                yield ResponseEntity.ok(controller.publishVersion(request, cmd));
            }
            case ASSIGN_LABEL -> ResponseEntity.ok(controller.assignLabel(
                    request,
                    promptKey,
                    requiredStr(args.get("label"), "label"),
                    new PromptRegistryController.AssignLabelRequest(
                            projectCode,
                            requiredInt(args.get("version"), "version"))));
        });
    }

    private static Integer intOrNull(Object val) {
        if (val instanceof Number n) return n.intValue();
        return null;
    }

    private static int requiredInt(Object val, String name) {
        if (val instanceof Number n) return n.intValue();
        throw new IllegalArgumentException(name + " is required");
    }

    private static String strOrNull(Object val) {
        if (val == null) return null;
        String s = String.valueOf(val).trim();
        return s.isEmpty() ? null : s;
    }

    private static String requiredStr(Object val, String name) {
        String s = strOrNull(val);
        if (s == null) throw new IllegalArgumentException(name + " is required");
        return s;
    }
}
