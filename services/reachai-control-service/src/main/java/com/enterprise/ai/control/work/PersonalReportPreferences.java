package com.enterprise.ai.control.work;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** An account's delivery policy. Apply only after a work source has authorized the item. */
@Service
public class PersonalReportPreferences {
    private static final Pattern PROJECT_CODE = Pattern.compile("[a-z0-9][a-z0-9_-]{0,95}");
    private static final int MAX_PROJECTS = 100;
    private static final Set<String> MODES = Set.of("milestones", "completed", "daily");
    private static final Settings DEFAULT = new Settings("milestones", true, false, List.of(), 0);
    private final JdbcTemplate db;
    private final ObjectMapper mapper;

    public PersonalReportPreferences(JdbcTemplate db, ObjectMapper mapper) {
        this.db = db;
        this.mapper = mapper;
    }

    public record Settings(String mode, boolean immediateExceptions, boolean quiet, List<String> projects, long version) {
        public Settings {
            projects = List.copyOf(projects);
        }

        public boolean includes(String projectCode) {
            return projects.isEmpty() || (projectCode != null && projects.contains(projectCode));
        }
    }

    public record Update(String mode, Boolean immediateExceptions, Boolean quiet, List<String> projects, Long version) {
        // Reject lossy binding, especially fractional optimistic versions and non-string project codes.
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        static Update parse(JsonNode body) {
            if (body == null || !body.path("mode").isTextual() || !body.path("quiet").isBoolean()
                    || !body.path("immediateExceptions").isBoolean() || !body.path("version").isIntegralNumber()
                    || !body.path("version").canConvertToLong()) {
                throw new IllegalArgumentException("汇报设置字段不完整或类型错误");
            }
            return new Update(body.get("mode").textValue(), body.get("immediateExceptions").booleanValue(),
                    body.get("quiet").booleanValue(), projectList(body.path("projects")), body.get("version").longValue());
        }
    }

    /** The controller supplies only the trusted platform principal's ID, never a request parameter. */
    public Settings get(long ownerId) {
        requireOwner(ownerId);
        return db.query("""
                SELECT report_mode, immediate_exceptions, quiet_enabled, projects_json, revision
                FROM control_personal_report_preference WHERE owner_id=?
                """, (rs, n) -> {
            try {
                String mode = rs.getString(1);
                List<String> projects = projectList(mapper.readTree(rs.getString(4)));
                long version = rs.getLong(5);
                if (!valid(mode, projects) || version < 1) throw new IllegalArgumentException();
                return new Settings(mode, rs.getBoolean(2), rs.getBoolean(3), projects, version);
            } catch (JsonProcessingException | IllegalArgumentException invalid) {
                // A damaged saved filter must never silently revert to all projects.
                throw new IllegalStateException("无法读取已保存的汇报设置");
            }
        }, ownerId).stream().findFirst().orElse(DEFAULT);
    }

    public Settings save(long ownerId, Update command) {
        requireOwner(ownerId);
        if (command == null || command.immediateExceptions() == null || command.quiet() == null
                || command.version() == null || command.version() < 0 || command.version() == Long.MAX_VALUE
                || !valid(command.mode(), command.projects())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请核对汇报设置、版本和项目编码，最多选择 100 个项目");
        }
        List<String> projects = List.copyOf(new LinkedHashSet<>(command.projects()));
        String json;
        try {
            json = mapper.writeValueAsString(projects);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("无法保存汇报设置", failure);
        }
        int exceptions = command.immediateExceptions() ? 1 : 0;
        int quiet = command.quiet() ? 1 : 0;
        if (command.version() == 0) {
            try {
                db.update("""
                        INSERT INTO control_personal_report_preference
                        (owner_id, report_mode, immediate_exceptions, quiet_enabled, projects_json, revision)
                        VALUES (?, ?, ?, ?, ?, 1)
                        """, ownerId, command.mode(), exceptions, quiet, json);
            } catch (DuplicateKeyException concurrentCreate) {
                throw stale();
            }
        } else {
            int changed = db.update("""
                    UPDATE control_personal_report_preference
                    SET report_mode=?, immediate_exceptions=?, quiet_enabled=?, projects_json=?,
                        revision=revision+1, updated_at=CURRENT_TIMESTAMP
                    WHERE owner_id=? AND revision=?
                    """, command.mode(), exceptions, quiet, json, ownerId, command.version());
            if (changed != 1) throw stale();
        }
        return new Settings(command.mode(), command.immediateExceptions(), command.quiet(), projects, command.version() + 1);
    }

    private static List<String> projectList(JsonNode node) {
        if (node == null || !node.isArray() || node.size() > MAX_PROJECTS)
            throw new IllegalArgumentException("项目列表无效");
        List<String> result = new ArrayList<>(node.size());
        for (JsonNode value : node) {
            if (!value.isTextual()) throw new IllegalArgumentException("项目编码必须为字符串");
            result.add(value.textValue());
        }
        return result;
    }

    private static boolean valid(String mode, List<String> projects) {
        return mode != null && MODES.contains(mode) && projects != null && projects.size() <= MAX_PROJECTS
                && projects.stream().allMatch(code -> code != null && PROJECT_CODE.matcher(code).matches());
    }

    private static void requireOwner(long ownerId) {
        if (ownerId <= 0) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请重新登录");
    }

    private static ResponseStatusException stale() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "汇报设置已在其他页面更新，请刷新后重试");
    }
}
