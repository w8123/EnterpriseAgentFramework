package com.enterprise.ai.control.governance;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformConsolePermissionPolicy;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

/**
 * Tool call permission rules for platform AI delegates: calls the console controller only after the console path policy
 * admits the delegate for the same method and path. Results are plain maps so callers outside this module never see
 * the persistence types.
 */
@Component
@RequiredArgsConstructor
public class ControlToolAclPlatformOperations {
    public enum Operation { CREATE, UPDATE, TOGGLE, DELETE }

    private final ControlToolAclController acl;
    private final ControlToolAclMapper mapper;

    public ResponseEntity<?> page(PlatformAuthenticatedSession actor, int current, int size, String roleCode, String targetKind) {
        admit(actor, "GET", "/api/tool-acl");
        return invoke(() -> acl.page(current, size, roleCode, targetKind));
    }

    public ResponseEntity<?> roles(PlatformAuthenticatedSession actor) {
        admit(actor, "GET", "/api/tool-acl/roles");
        return acl.roles();
    }

    public ResponseEntity<?> explain(PlatformAuthenticatedSession actor, List<String> roles, List<Map<String, String>> targets, Long projectId, String projectCode) {
        admit(actor, "POST", "/api/tool-acl/explain");
        var refs = targets.stream().map(target -> new ControlToolAclController.ToolAclTargetRef(target.get("kind"), target.get("name"))).toList();
        return invoke(() -> acl.explain(new ControlToolAclController.ExplainRequest(roles, refs, projectId, projectCode)));
    }

    public ResponseEntity<?> find(PlatformAuthenticatedSession actor, long id) {
        admit(actor, "GET", "/api/tool-acl/" + id);
        ControlToolAclEntity entity = mapper.selectById(id);
        if (entity == null) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(row(entity));
    }

    /** The stored rules a batch grant would overwrite: same role, same project scope, one of the given targets. */
    public List<Map<String, Object>> batchExisting(PlatformAuthenticatedSession actor, String roleCode, Long projectId, String projectCode,
                                                   List<Map<String, String>> targets) {
        admit(actor, "GET", "/api/tool-acl");
        var rows = new java.util.ArrayList<Map<String, Object>>();
        for (var target : targets) {
            ControlToolAclEntity entity = acl.matchingRule(roleCode, target.get("kind"), target.get("name"),
                    projectId, projectCode);
            if (entity != null) rows.add(row(entity));
        }
        return rows;
    }

    @Transactional
    public ResponseEntity<?> grantBatch(PlatformAuthenticatedSession actor, Map<String, Object> command,
                                        List<Map<String, Object>> overwritten) {
        admit(actor, "POST", "/api/tool-acl/batch");
        @SuppressWarnings("unchecked") var targets = ((List<Map<String, String>>) command.get("targets")).stream()
                .map(target -> new ControlToolAclController.ToolAclTargetRef(target.get("kind"), target.get("name"))).toList();
        var request = new ControlToolAclController.GrantBatchRequest((String) command.get("roleCode"),
                (String) command.get("permission"), targets, (String) command.get("note"),
                command.get("projectId") == null ? null : ((Number) command.get("projectId")).longValue(),
                (String) command.get("projectCode"));
        try {
            return acl.writeBatch(request, locked -> {
                if (overwritten == null || overwritten.size() != locked.size()) throw changed();
                for (int i = 0; i < locked.size(); i++) {
                    requireSnapshot(row(locked.get(i)), overwritten.get(i));
                }
            });
        } catch (org.springframework.dao.DuplicateKeyException concurrentInsert) {
            throw changed();
        }
    }

    private static Map<String, Object> row(ControlToolAclEntity entity) {
        var row = new java.util.LinkedHashMap<String, Object>();
        row.put("id", entity.getId()); row.put("roleCode", entity.getRoleCode()); row.put("projectId", entity.getProjectId());
        row.put("projectCode", entity.getProjectCode()); row.put("targetKind", entity.getTargetKind()); row.put("targetName", entity.getTargetName());
        row.put("permission", entity.getPermission()); row.put("note", entity.getNote()); row.put("enabled", entity.getEnabled());
        row.put("updatedAt", entity.getUpdatedAt() == null ? null : entity.getUpdatedAt().toString());
        return row;
    }

    @Transactional
    public ResponseEntity<?> change(PlatformAuthenticatedSession actor, Operation operation, Long id,
                                    Map<String, Object> before, Map<String, Object> rule) {
        if (operation == Operation.CREATE) {
            admit(actor, "POST", "/api/tool-acl");
            if (before != null || id != null) throw changed();
            return invoke(() -> acl.create(entity(new ControlToolAclEntity(), rule)));
        }
        if (id == null || id <= 0) throw changed();
        String method = operation == Operation.DELETE ? "DELETE" : operation == Operation.TOGGLE ? "POST" : "PUT";
        admit(actor, method, "/api/tool-acl/" + id + (operation == Operation.TOGGLE ? "/toggle" : ""));
        var locked = mapper.selectOne(new LambdaQueryWrapper<ControlToolAclEntity>()
                .eq(ControlToolAclEntity::getId, id).last("FOR UPDATE"));
        if (locked == null) throw changed();
        var stored = row(locked);
        stored.remove("id"); // The individual approval binds the id separately as aclId.
        requireSnapshot(stored, before);
        return switch (operation) {
            case UPDATE -> {
                var request = new ControlToolAclController.ToolAclUpdateRequest();
                entity(request, rule);
                yield invoke(() -> acl.updateRule(id, locked, request));
            }
            case TOGGLE -> invoke(() -> acl.toggleRule(locked,
                    new ControlToolAclController.ToggleRequest((Boolean) rule.get("enabled"))));
            case DELETE -> acl.delete(id);
            default -> throw changed();
        };
    }

    private static void requireSnapshot(Map<String, Object> stored, Map<String, Object> approved) {
        if (approved == null || !stored.keySet().equals(approved.keySet())) throw changed();
        for (var entry : stored.entrySet()) {
            Object expected = approved.get(entry.getKey());
            // JSON decodes small integral ids as Integer, while MyBatis maps both id columns as Long.
            if (entry.getValue() instanceof Long && expected instanceof Integer number) expected = number.longValue();
            if (!java.util.Objects.equals(entry.getValue(), expected)) throw changed();
        }
    }

    private static ResponseStatusException changed() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "tool ACL changed since approval");
    }

    private static ControlToolAclEntity entity(ControlToolAclEntity entity, Map<String, Object> rule) {
        entity.setRoleCode((String) rule.get("roleCode"));
        // Both project fields are always set so an update states the scope explicitly, as the console form does.
        entity.setProjectId(rule.get("projectId") == null ? null : ((Number) rule.get("projectId")).longValue());
        entity.setProjectCode((String) rule.get("projectCode"));
        entity.setTargetKind((String) rule.get("targetKind"));
        entity.setTargetName((String) rule.get("targetName"));
        entity.setPermission((String) rule.get("permission"));
        entity.setNote((String) rule.get("note"));
        entity.setEnabled((Boolean) rule.get("enabled"));
        return entity;
    }

    private static void admit(PlatformAuthenticatedSession actor, String method, String path) {
        var rule = PlatformConsolePermissionPolicy.ruleFor(path).orElseThrow();
        if (actor == null || actor.user() == null || !PlatformConsolePermissionPolicy.admits(rule, method, path, actor)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "tool call permission rules are outside the caller's permissions");
        }
    }

    private static ResponseEntity<?> invoke(java.util.function.Supplier<ResponseEntity<?>> action) {
        try { return action.get(); }
        catch (IllegalArgumentException invalid) { return ResponseEntity.badRequest().build(); }
    }
}
