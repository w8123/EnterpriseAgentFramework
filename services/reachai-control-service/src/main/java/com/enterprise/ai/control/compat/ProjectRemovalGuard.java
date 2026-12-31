package com.enterprise.ai.control.compat;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Never expose another application's name, ID or arguments to a system administrator. */
@Service
@RequiredArgsConstructor
class ProjectRemovalGuard {
    private static final String IMPACT = "/internal/runtime/project-removal-impact";
    private static final Pattern SYSTEM_CODE = Pattern.compile("[A-Za-z0-9_.-]{1,96}");
    static final String REMOVE = "/internal/capability/project-removal";
    private final RuntimeProxyClient runtime;
    private final InternalServiceAuthSigner signer;
    private final JdbcTemplate db;
    private final ObjectMapper json;

    record Target(long projectId, String projectCode) {}

    HttpHeaders headers(byte[] body, long user) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        signer.sign("POST", REMOVE, InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                Long.toString(user), body).forEach(headers::set);
        return headers;
    }

    Map<String,Long> inspect(Target target, long user) throws IOException {
        byte[] body = json.writeValueAsBytes(target);
        var proof = runtime.projectRemovalImpact(signer.sign("POST", IMPACT,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, Long.toString(user), body), body);
        var counts = verifiedCounts(target, proof);
        long id = target.projectId();
        String code = target.projectCode();
        add(counts, "INTERNAL_TOOLS", "control_internal_tool_release where (project_id=? or project_code=?) and enabled=1", id, code);
        add(counts, "BUSINESS_WRITE", "control_business_write_target where project_code=? and pending_key is not null", code);
        add(counts, "PROJECT_PROMPT", """
                control_prompt_template where resource_mode='PROJECT' and status<>'ARCHIVED'
                  and (project_id=? or project_code=?)
                """, id, code);
        add(counts, "MCP", "control_mcp_client where (project_id=? or project_code=?) and enabled=1", id, code);
        add(counts, "MCP", "control_mcp_employee_access where (project_id=? or project_code=?) and enabled=1", id, code);
        add(counts, "MCP", "control_mcp_write_approval where (project_id=? or project_code=?) and (state is null or state not in ('SUCCEEDED','FAILED','REJECTED','EXPIRED'))", id, code);
        add(counts, "A2A", "control_a2a_publication where (project_id=? or project_code=?) and status<>'ARCHIVED'", id, code);
        add(counts, "IDENTITY", "control_external_user_binding where app_id=? and status='ACTIVE'", code);
        add(counts, "IDENTITY", "control_embed_session where project_code=? and status='ACTIVE' and expires_at>CURRENT_TIMESTAMP", code);
        add(counts, "AUTHORIZATION", "control_platform_user_role where scope_type='PROJECT' and scope_value=?", code);
        add(counts, "AUTHORIZATION", "control_project_access_rule where project_code=? and enabled=1", code);
        add(counts, "AUTHORIZATION", "control_tool_acl where (project_id=? or project_code=?) and enabled=1", id, code);
        add(counts, "AUTHORIZATION", "control_project_resource_grant where project_id=? or project_code=?", id, code);
        add(counts, "PAGE", "control_project_page where (project_id=? or project_code=?) and lifecycle_status<>'ARCHIVED'", id, code);

        var scopeReader = json.reader().with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        db.query("select project_id,project_code,systems_json from control_embed_app_grant where status in ('ACTIVE','PENDING')",
                (org.springframework.jdbc.core.RowCallbackHandler) row -> {
                    boolean referencesTarget = grantReferences(scopeReader, row.getString(3), code);
                    if (referencesTarget || row.getLong(1) == id || code.equals(row.getString(2))) {
                        counts.merge("HOST_GRANT", 1L, Math::addExact);
                    }
                });
        return counts;
    }

    // Match EmbedApplicationGrants.propose. Validate both lists even when the host or a prior entry matches.
    private static boolean grantReferences(ObjectReader reader, String raw, String code) {
        if (raw == null || raw.isBlank()) throw invalidGrantScope();
        JsonNode scope;
        try {
            scope = reader.readTree(raw);
        } catch (IOException invalid) {
            // Parser exceptions can include another application's data.
            throw invalidGrantScope();
        }
        if (!scope.isObject() || scope.size() != 2) throw invalidGrantScope();
        var read = scope.path("read");
        var write = scope.path("write");
        if (read.isEmpty() && write.isEmpty()) throw invalidGrantScope();
        boolean matched = false;
        for (JsonNode systems : List.of(read, write)) {
            if (!systems.isArray() || systems.size() > 8) throw invalidGrantScope();
            var seen = new HashSet<String>();
            for (JsonNode system : systems) {
                String value = system.textValue();
                if (value == null || !SYSTEM_CODE.matcher(value).matches() || !seen.add(value)) {
                    throw invalidGrantScope();
                }
                matched |= code.equals(value);
            }
        }
        return matched;
    }

    private static IllegalStateException invalidGrantScope() {
        return new IllegalStateException("宿主授权范围无法核对");
    }

    static Map<String,Long> verifiedCounts(Target target, JsonNode proof) {
        if (proof == null || !proof.path("projectId").isIntegralNumber() || !proof.path("projectId").canConvertToLong()
                || proof.path("projectId").longValue() != target.projectId()
                || !target.projectCode().equals(proof.path("projectCode").textValue())
                || !proof.path("complete").isBoolean() || !proof.path("complete").booleanValue()
                || !proof.path("counts").isObject()) throw new IllegalStateException("无法完整核对运行引用");
        var counts = new TreeMap<String,Long>();
        proof.path("counts").fields().forEachRemaining(row -> {
            String key = row.getKey();
            JsonNode value = row.getValue();
            if (!key.matches("(AGENT|WORKFLOW)_(DRAFT|PUBLISHED|HISTORY|OWNED)|AUTOMATION_(ACTIVE|DISABLED|HISTORY)")
                    || !value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0)
                throw new IllegalStateException("运行引用统计异常");
            if (value.longValue() > 0) counts.put(key, value.longValue());
        });
        return counts;
    }

    private void add(Map<String,Long> counts, String key, String fixedSql, Object... params) {
        Long count = db.queryForObject("select count(*) from " + fixedSql, Long.class, params);
        if (count == null || count < 0) throw new IllegalStateException("无法核实授权范围");
        if (count > 0) counts.merge(key, count, Math::addExact);
    }
}
