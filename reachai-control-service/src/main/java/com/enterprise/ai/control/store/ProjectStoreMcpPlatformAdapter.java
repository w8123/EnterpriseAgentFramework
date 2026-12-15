package com.enterprise.ai.control.store;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformDelegatedRequestScope;
import com.enterprise.ai.control.mcp.application.port.McpPlatformProjectStorePort;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
@RequiredArgsConstructor
final class ProjectStoreMcpPlatformAdapter implements McpPlatformProjectStorePort {

    private final ProjectStoreConsoleController controller;
    private final PlatformDelegatedRequestScope scope;

    @Override
    @SuppressWarnings("unchecked")
    public ResponseEntity<?> call(PlatformAuthenticatedSession actor,
                                  Operation operation,
                                  String projectCode,
                                  Map<String, Object> arguments) {
        Map<String, Object> args = arguments == null ? Map.of() : arguments;
        return scope.run(actor, request -> switch (operation) {
            case NAMESPACES -> ResponseEntity.ok(controller.listNamespaces(
                    request,
                    projectCode,
                    strOrNull(args.get("prefix")),
                    intOrNull(args.get("maxDepth")),
                    intOrNull(args.get("limit"))));
            case SEARCH -> ResponseEntity.ok(controller.searchItems(
                    request,
                    new ProjectStoreConsoleController.ConsoleSearchRequest(
                            projectCode,
                            args.get("namespacePrefix"),
                            strOrNull(args.get("query")),
                            args.get("filter") instanceof Map<?, ?> m ? (Map<String, Object>) m : null,
                            intOrNull(args.get("limit")))));
            case GET -> ResponseEntity.ok(controller.getItem(
                    request,
                    projectCode,
                    requiredStr(args.get("namespace"), "namespace"),
                    requiredStr(args.get("key"), "key")));
        });
    }

    private static Integer intOrNull(Object val) {
        if (val instanceof Number n) return n.intValue();
        return null;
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
