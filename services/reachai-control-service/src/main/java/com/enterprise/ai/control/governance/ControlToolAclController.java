package com.enterprise.ai.control.governance;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/api/tool-acl")
@RequiredArgsConstructor
public class ControlToolAclController {

    private final ControlToolAclMapper mapper;
    private final ControlToolAclDecisionService decisionService;

    @GetMapping
    public ResponseEntity<Page<ControlToolAclEntity>> page(@RequestParam(defaultValue = "1") int current,
                                                           @RequestParam(defaultValue = "20") int size,
                                                           @RequestParam(required = false) String roleCode,
                                                           @RequestParam(required = false) String targetKind) {
        LambdaQueryWrapper<ControlToolAclEntity> wrapper = new LambdaQueryWrapper<ControlToolAclEntity>()
                .eq(StringUtils.hasText(roleCode), ControlToolAclEntity::getRoleCode, roleCode);
        if (StringUtils.hasText(targetKind)) {
            wrapper.eq(ControlToolAclEntity::getTargetKind, upper(targetKind));
        }
        wrapper.orderByDesc(ControlToolAclEntity::getId);
        return ResponseEntity.ok(mapper.selectPage(new Page<>(safePage(current), safeSize(size, 20, 500)), wrapper));
    }

    @GetMapping("/roles")
    public ResponseEntity<List<String>> roles() {
        List<String> roles = decisionService.knownRoleCodes().stream().sorted().toList();
        return ResponseEntity.ok(roles);
    }

    @PostMapping
    public ResponseEntity<ControlToolAclEntity> create(@RequestBody ControlToolAclEntity request) {
        ControlToolAclEntity entity = new ControlToolAclEntity();
        applyPayload(entity, request);
        LocalDateTime now = LocalDateTime.now();
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        requireOne(mapper.insert(entity));
        return ResponseEntity.ok(entity);
    }

    @PutMapping("/{id}")
    public ResponseEntity<ControlToolAclEntity> update(@PathVariable Long id,
                                                       @RequestBody ToolAclUpdateRequest request) {
        return updateRule(id, mapper.selectById(id), request);
    }

    ResponseEntity<ControlToolAclEntity> updateRule(Long id, ControlToolAclEntity entity, ToolAclUpdateRequest request) {
        if (entity == null) {
            return ResponseEntity.notFound().build();
        }
        Long previousProjectId = entity.getProjectId();
        String previousProjectCode = entity.getProjectCode();
        applyPayload(entity, request);
        if (!request.projectIdPresent()) entity.setProjectId(previousProjectId);
        if (!request.projectCodePresent()) entity.setProjectCode(previousProjectCode);
        entity.setUpdatedAt(LocalDateTime.now());
        // Explicit NULL means platform scope; missing fields preserve the stored restriction.
        // updateById's non-null strategy would silently retain an explicitly cleared project.
        requireOne(mapper.update(null, new LambdaUpdateWrapper<ControlToolAclEntity>()
                .eq(ControlToolAclEntity::getId, id)
                .set(ControlToolAclEntity::getRoleCode, entity.getRoleCode())
                .set(ControlToolAclEntity::getProjectId, entity.getProjectId())
                .set(ControlToolAclEntity::getProjectCode, entity.getProjectCode())
                .set(ControlToolAclEntity::getTargetKind, entity.getTargetKind())
                .set(ControlToolAclEntity::getTargetName, entity.getTargetName())
                .set(ControlToolAclEntity::getPermission, entity.getPermission())
                .set(ControlToolAclEntity::getNote, entity.getNote())
                .set(ControlToolAclEntity::getEnabled, entity.getEnabled())
                .set(ControlToolAclEntity::getUpdatedAt, entity.getUpdatedAt())));
        return ResponseEntity.ok(entity);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Map<String, Object>> delete(@PathVariable Long id) {
        requireOne(mapper.deleteById(id));
        return ResponseEntity.ok(Map.of("ok", true));
    }

    @PostMapping("/{id}/toggle")
    public ResponseEntity<ControlToolAclEntity> toggle(@PathVariable Long id,
                                                       @RequestBody ToggleRequest request) {
        return toggleRule(mapper.selectById(id), request);
    }

    ResponseEntity<ControlToolAclEntity> toggleRule(ControlToolAclEntity entity, ToggleRequest request) {
        if (entity == null) {
            return ResponseEntity.notFound().build();
        }
        if (request == null || request.enabled() == null) throw new IllegalArgumentException("enabled is required");
        entity.setEnabled(request.enabled());
        entity.setUpdatedAt(LocalDateTime.now());
        requireOne(mapper.updateById(entity));
        return ResponseEntity.ok(entity);
    }

    @PostMapping("/batch")
    @Transactional
    public ResponseEntity<Map<String, Object>> grantBatch(@RequestBody GrantBatchRequest request) {
        return writeBatch(request, rows -> { });
    }

    ResponseEntity<Map<String, Object>> writeBatch(GrantBatchRequest request,
            java.util.function.Consumer<List<ControlToolAclEntity>> validateLocked) {
        String roleCode = requireText(request == null ? null : request.roleCode(), "roleCode");
        String permission = permission(request.permission());
        Long projectId = projectId(request.projectId());
        String projectCode = projectCode(request.projectCode());
        List<ToolAclTargetRef> targets = request.targets() == null ? List.of() : request.targets();
        var locked = new java.util.LinkedHashMap<ToolAclTargetRef, ControlToolAclEntity>();
        for (ToolAclTargetRef target : targets) {
            String targetKind = kind(target == null ? null : target.kind());
            String targetName = requireText(target == null ? null : target.name(), "target.name");
            var key = new ToolAclTargetRef(targetKind, targetName);
            if (locked.containsKey(key)) throw new IllegalArgumentException("duplicate target");
            locked.put(key, mapper.selectOne(matching(roleCode, targetKind, targetName, projectId, projectCode)
                    .last("FOR UPDATE")));
        }
        validateLocked.accept(locked.values().stream().filter(java.util.Objects::nonNull).toList());
        LocalDateTime now = LocalDateTime.now();
        int count = 0;
        for (var entry : locked.entrySet()) {
            String targetKind = entry.getKey().kind();
            String targetName = entry.getKey().name();
            ControlToolAclEntity entity = entry.getValue();
            if (entity == null) {
                entity = new ControlToolAclEntity();
                entity.setRoleCode(roleCode);
                entity.setTargetKind(targetKind);
                entity.setTargetName(targetName);
                entity.setCreatedAt(now);
            }
            entity.setProjectId(projectId);
            entity.setProjectCode(projectCode);
            entity.setPermission(permission);
            entity.setNote(trimToNull(request.note()));
            entity.setEnabled(true);
            entity.setUpdatedAt(now);
            if (entity.getId() == null) {
                requireOne(mapper.insert(entity));
            } else {
                requireOne(mapper.updateById(entity));
            }
            count++;
        }
        return ResponseEntity.ok(Map.of("ok", true, "count", count));
    }

    ControlToolAclEntity matchingRule(String roleCode, String targetKind, String targetName,
                                      Long projectId, String projectCode) {
        return mapper.selectOne(matching(roleCode, targetKind, targetName, projectId, projectCode));
    }

    private static void requireOne(int affected) {
        if (affected != 1) throw new ResponseStatusException(HttpStatus.CONFLICT, "tool ACL changed");
    }

    private static LambdaQueryWrapper<ControlToolAclEntity> matching(String roleCode, String targetKind,
            String targetName, Long projectId, String projectCode) {
        return new LambdaQueryWrapper<ControlToolAclEntity>()
                .eq(ControlToolAclEntity::getRoleCode, roleCode)
                .eq(ControlToolAclEntity::getTargetKind, targetKind)
                .eq(ControlToolAclEntity::getTargetName, targetName)
                .eq(projectId != null, ControlToolAclEntity::getProjectId, projectId)
                .isNull(projectId == null, ControlToolAclEntity::getProjectId)
                .eq(projectCode != null, ControlToolAclEntity::getProjectCode, projectCode)
                .isNull(projectCode == null, ControlToolAclEntity::getProjectCode);
    }

    @PostMapping("/explain")
    public ResponseEntity<Map<String, String>> explain(@RequestBody ExplainRequest request) {
        List<String> roles = request == null || request.roles() == null ? List.of() : request.roles().stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .toList();
        List<ToolAclTargetRef> targets = request == null || request.targets() == null ? List.of() : request.targets();
        List<ControlToolAclDecisionService.Target> decisionTargets = targets.stream()
                .map(target -> new ControlToolAclDecisionService.Target(
                        target == null ? null : target.kind(), target == null ? null : target.name()))
                .toList();
        return ResponseEntity.ok(decisionService.decideAll(roles,
                request == null ? null : projectId(request.projectId()),
                request == null ? null : projectCode(request.projectCode()), decisionTargets));
    }

    private void applyPayload(ControlToolAclEntity entity, ControlToolAclEntity request) {
        if (request == null) {
            throw new IllegalArgumentException("tool acl request is required");
        }
        entity.setRoleCode(requireText(request.getRoleCode(), "roleCode"));
        entity.setProjectId(projectId(request.getProjectId()));
        entity.setProjectCode(projectCode(request.getProjectCode()));
        entity.setTargetKind(kind(request.getTargetKind()));
        entity.setTargetName(requireText(request.getTargetName(), "targetName"));
        entity.setPermission(permission(request.getPermission()));
        entity.setNote(trimToNull(request.getNote()));
        if (request.getEnabled() != null) {
            entity.setEnabled(request.getEnabled());
        } else if (entity.getEnabled() == null) {
            throw new IllegalArgumentException("enabled is required");
        }
    }

    private Long projectId(Long value) {
        if (value != null && value <= 0) {
            throw new IllegalArgumentException("projectId must be positive");
        }
        return value;
    }

    private String projectCode(String value) {
        return value == null ? null : requireText(value, "projectCode");
    }

    private int safePage(int requested) {
        return Math.max(requested, 1);
    }

    private int safeSize(int requested, int fallback, int max) {
        int value = requested <= 0 ? fallback : requested;
        return Math.min(Math.max(value, 1), max);
    }

    private String kind(String value) {
        String normalized = upper(requireText(value, "targetKind"));
        if (!List.of("TOOL", "ALL").contains(normalized)) {
            throw new IllegalArgumentException("target kind is invalid");
        }
        return normalized;
    }

    private String permission(String value) {
        String normalized = upper(requireText(value, "permission"));
        if (!List.of("ALLOW", "DENY").contains(normalized)) {
            throw new IllegalArgumentException("permission is invalid");
        }
        return normalized;
    }

    private String upper(String value) {
        return value.trim().toUpperCase(Locale.ROOT);
    }

    private String requireText(String value, String field) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value.trim();
    }

    private String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    public record ToggleRequest(Boolean enabled) {
    }

    public static class ToolAclUpdateRequest extends ControlToolAclEntity {
        private boolean projectIdPresent;
        private boolean projectCodePresent;

        @Override
        public void setProjectId(Long projectId) {
            super.setProjectId(projectId);
            projectIdPresent = true;
        }

        @Override
        public void setProjectCode(String projectCode) {
            super.setProjectCode(projectCode);
            projectCodePresent = true;
        }

        boolean projectIdPresent() { return projectIdPresent; }
        boolean projectCodePresent() { return projectCodePresent; }
    }

    public record GrantBatchRequest(String roleCode, String permission, List<ToolAclTargetRef> targets, String note,
                                    Long projectId, String projectCode) {
    }

    public record ExplainRequest(List<String> roles, List<ToolAclTargetRef> targets,
                                 Long projectId, String projectCode) {
    }

    public record ToolAclTargetRef(String kind, String name) {
    }
}
