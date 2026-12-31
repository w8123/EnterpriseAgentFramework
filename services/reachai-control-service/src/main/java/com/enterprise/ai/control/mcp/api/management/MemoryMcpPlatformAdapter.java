package com.enterprise.ai.control.mcp.api.management;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformDelegatedRequestScope;
import com.enterprise.ai.control.mcp.application.port.McpPlatformMemoryPort;
import com.enterprise.ai.control.memory.PersonalMemoryController;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver;
import com.enterprise.ai.control.memory.PersonalMemoryProposalService;
import com.enterprise.ai.control.memory.PersonalMemoryService;
import com.enterprise.ai.control.memory.PersonalMemorySettingsService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Platform connections can suggest a change. Only the separately authenticated owner may accept it. */
@Component
@RequiredArgsConstructor
class MemoryMcpPlatformAdapter implements McpPlatformMemoryPort {
    private final PersonalMemoryController memories;
    private final PersonalMemoryService memoryService;
    private final PersonalMemoryIdentityResolver identities;
    private final PlatformDelegatedRequestScope scope;
    private final PersonalMemoryProposalService proposals;
    private final PersonalMemorySettingsService settings;

    @Override
    public ResponseEntity<?> call(PlatformAuthenticatedSession actor, Operation operation, Long id, Map<String, Object> args) {
        return scope.run(actor, request -> {
            var owner = identities.resolve(request, null);
            var flags = settings.get(owner);
            if (!flags.readEnabled() && operation != Operation.REMEMBER)
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "已暂停读取记忆");
            return switch (operation) {
                case TREE -> ResponseEntity.ok(memories.tree(request));
                case LIST -> ResponseEntity.ok(memories.list(request, (String) args.get("scope"), (Long) args.get("groupId"), null,
                        (String) args.get("keyword"), (Integer) args.get("limit"), (Integer) args.get("offset")));
                case GET -> ResponseEntity.ok(memories.get(request, id));
                case EXPORT -> ResponseEntity.ok(memories.export(request).getBody());
                default -> {
                    if (!flags.writeEnabled() || actor.sessionId() == null || !actor.sessionId().matches("pai_[1-9][0-9]*"))
                        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前连接不能提交记忆变更");
                    Long connection = Long.valueOf(actor.sessionId().substring(4));
                    boolean entry = operation == Operation.UPDATE || operation == Operation.FORGET;
                    var previous = entry ? memoryService.get(owner,id) : null;
                    var project = entry ? previous.projectCode() : (String) args.get("projectCode");
                    String op = operation == Operation.REMEMBER ? "SAVE" : operation.name();
                    Long groupId = entry || operation == Operation.REMEMBER ? (Long) args.get("groupId") : id;
                    var proposed = new PersonalMemoryProposalService.Change(op, entry ? id : null,
                            entry ? previous.revision() : null, (String) args.getOrDefault("type",args.get("kind")),
                            (String) args.getOrDefault("title",args.get("name")),
                            (String) args.get("content"), tags(args.get("tags")),project,null,null,
                            null,"平台 MCP",groupId,null,null);
                    var receipt = proposals.propose(owner,connection,(String) args.get("clientRequestId"),
                            proposed,project == null ? Set.of() : Set.of(project));
                    yield ResponseEntity.ok(Map.of("status",receipt.state(),"pendingId",receipt.id(),
                            "message",receipt.reviewMessage("「我的记忆」")));
                }
            };
        });
    }

    private static List<String> tags(Object value) {
        return value instanceof List<?> list ? list.stream().map(String::valueOf).toList() : null;
    }
}
