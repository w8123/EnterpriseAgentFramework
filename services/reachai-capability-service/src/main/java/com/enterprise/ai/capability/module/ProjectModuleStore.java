package com.enterprise.ai.capability.module;

import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodDefinition;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiAssetEntity;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiContractCanonicalizer;
import com.enterprise.ai.common.capability.ProjectModuleCatalog.Entry;
import com.enterprise.ai.common.capability.ProjectModuleCatalog.Member;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Project-scoped primary ownership and module references. */
@Repository
@RequiredArgsConstructor
class ProjectModuleStore {
    static final String BUSINESS_METHOD = "BUSINESS_METHOD";
    static final String HTTP_API = "HTTP_API";

    private final JdbcTemplate jdbc;
    private final HttpApiContractCanonicalizer contracts;

    record Subject(String type, long id) {}
    record Asset(Subject subject, String qualifiedName, String title, String status, String risk,
                 @JsonIgnore Boolean methodEnabled, @JsonIgnore String methodDescription,
                 @JsonIgnore String sourceAvailability, @JsonIgnore String projectCode) {}
    record Project(long id, String code) {}
    record CardKey(String kind, String qualifiedName) {}
    record Domain(String key, String name) {}
    record Ownership(String primary, boolean manual, long revision, List<String> references) {}

    /** The first query in every mutation is a current locking read, including first-ever writes. */
    Project requireProject(Long projectId, boolean writing) {
        if (projectId == null || projectId <= 0) throw new IllegalArgumentException("项目不存在");
        return jdbc.query("SELECT project_code FROM capability_scan_project WHERE id=?"
                        + (writing ? " FOR UPDATE" : ""),
                (rs, i) -> new Project(projectId, rs.getString(1)), projectId)
                .stream().findFirst().orElseThrow(() -> new IllegalArgumentException("项目不存在"));
    }

    Map<CardKey, Domain> cardDomains(Project project) {
        Map<CardKey, Domain> result = new LinkedHashMap<>();
        jdbc.query("""
                SELECT project_code,asset_kind,qualified_name,domain_key,domain_name
                FROM capability_semantic_card WHERE project_id=? AND project_code=?
                  AND (domain_key IS NOT NULL OR domain_name IS NOT NULL)
                """, rs -> {
            if (project.code().equals(rs.getString("project_code"))) {
                var key = new CardKey(rs.getString("asset_kind"), rs.getString("qualified_name"));
                result.put(key, new Domain(rs.getString("domain_key"), rs.getString("domain_name")));
            }
        }, project.id(), project.code());
        return result;
    }

    String projectDomains(Project project) {
        return jdbc.query("""
                SELECT project_code,domains_json FROM capability_project_semantics
                WHERE project_id=? AND project_code=?
                """, rs -> rs.next() && project.code().equals(rs.getString("project_code"))
                ? rs.getString("domains_json") : null, project.id(), project.code());
    }

    List<Entry> modules(long projectId) {
        return jdbc.query("""
                SELECT module_key,module_name,description,status,revision
                FROM capability_project_module WHERE project_id=? ORDER BY module_key
                """, (rs, i) -> new Entry(rs.getString("module_key"), rs.getString("module_name"),
                rs.getString("description"), rs.getString("status"), rs.getLong("revision")), projectId);
    }

    /** Selection reads only stable owner names and primary links. Eligibility is checked by the caller. */
    List<Member> members(long projectId) {
        return jdbc.query("""
                SELECT b.qualified_name,a.primary_module_key FROM capability_module_assignment a
                JOIN capability_business_method_asset b ON a.project_id=b.project_id AND a.subject_id=b.id
                WHERE a.project_id=? AND a.subject_type='BUSINESS_METHOD' AND a.primary_module_key IS NOT NULL
                  AND b.accepted_revision_id IS NOT NULL AND b.status NOT IN ('UNACCEPTED','REMOVED')
                UNION ALL
                SELECT h.qualified_name,a.primary_module_key FROM capability_module_assignment a
                JOIN capability_http_api_asset h ON a.project_id=h.project_id AND a.subject_id=h.id
                WHERE a.project_id=? AND a.subject_type='HTTP_API' AND a.primary_module_key IS NOT NULL
                ORDER BY 1
                """, (rs, i) -> new Member(rs.getString(1), rs.getString(2)), projectId, projectId);
    }

    Map<Subject, Ownership> ownerships(long projectId) {
        Map<Subject, Ownership> owners = new LinkedHashMap<>();
        jdbc.query("""
                SELECT a.subject_type,a.subject_id,a.primary_module_key,a.manual,a.revision,r.module_key
                FROM capability_module_assignment a LEFT JOIN capability_module_reference r
                  ON a.project_id=r.project_id AND a.subject_type=r.subject_type AND a.subject_id=r.subject_id
                WHERE a.project_id=? ORDER BY r.module_key
                """, rs -> {
            Subject owner = subject(rs);
            Ownership row = owners.get(owner);
            if (row == null) {
                row = new Ownership(rs.getString("primary_module_key"), rs.getBoolean("manual"),
                        rs.getLong("revision"), new ArrayList<>());
                owners.put(owner, row);
            }
            String reference = rs.getString("module_key");
            if (reference != null) row.references().add(reference);
        }, projectId);
        return owners;
    }

    private static Subject subject(ResultSet rs) throws SQLException {
        return new Subject(rs.getString("subject_type"), rs.getLong("subject_id"));
    }

    /** Only formal project assets are resources. */
    List<Asset> assets(long projectId) {
        List<Asset> result = new ArrayList<>();
        jdbc.query("""
                SELECT b.id,b.qualified_name,b.title,b.status,b.side_effect,b.enabled,b.description,b.project_code,
                       p.project_code AS owner_code,r.invocation_hash,s.qualified_name AS source_name,
                       s.project_id AS source_project_id,s.project_code AS source_project_code,
                       s.source_contract_hash,s.accepted_contract_hash,s.availability
                FROM capability_business_method_asset b
                JOIN capability_scan_project p ON p.id=b.project_id
                LEFT JOIN capability_business_method_revision r ON r.id=b.accepted_revision_id AND r.asset_id=b.id
                LEFT JOIN capability_source_state s ON s.qualified_name=b.qualified_name
                WHERE b.project_id=? AND b.accepted_revision_id IS NOT NULL AND b.status NOT IN ('UNACCEPTED','REMOVED') ORDER BY b.id
                """, rs -> {
            String status = rs.getString("status");
            String name = rs.getString("qualified_name");
            var source = !name.equals(rs.getString("source_name")) ? null : new BusinessMethodDefinition.Observation(
                    rs.getLong("source_project_id"), rs.getString("source_project_code"),
                    rs.getString("source_contract_hash"), rs.getString("accepted_contract_hash"), rs.getString("availability"));
            String availability = BusinessMethodDefinition.sourceAvailability(projectId, rs.getString("owner_code"),
                    rs.getString("project_code"), status, rs.getString("invocation_hash"), source);
            result.add(new Asset(new Subject(BUSINESS_METHOD, rs.getLong("id")), name,
                    rs.getString("title"), status, "ACCEPTED".equals(status) ? risk(rs.getString("side_effect")) : "UNKNOWN",
                    rs.getBoolean("enabled"), rs.getString("description"), availability, rs.getString("project_code")));
        }, projectId);
        jdbc.query("""
                SELECT id,qualified_name,http_method,route_template,status,project_code,environment,identity_hash,
                       mapping_conditions_json,accepted_contract_hash,accepted_contract_json
                FROM capability_http_api_asset WHERE project_id=? AND status <> 'REMOVED' ORDER BY id
                """, rs -> {
            String status = rs.getString("status");
            String title = rs.getString("http_method") + " " + rs.getString("route_template");
            result.add(new Asset(new Subject(HTTP_API, rs.getLong("id")), rs.getString("qualified_name"),
                    title, status, "ACCEPTED".equals(status) ? acceptedRisk(projectId, rs) : "UNKNOWN", null, null, null,
                    rs.getString("project_code")));
        }, projectId);
        return result;
    }

    // Reuse the owner check for hash, scope and route. A GET verb alone says nothing about safety.
    private String acceptedRisk(long projectId, ResultSet rs) throws SQLException {
        var asset = new HttpApiAssetEntity();
        asset.setProjectId(projectId);
        asset.setQualifiedName(rs.getString("qualified_name"));
        asset.setProjectCode(rs.getString("project_code"));
        asset.setEnvironment(rs.getString("environment"));
        asset.setHttpMethod(rs.getString("http_method"));
        asset.setRouteTemplate(rs.getString("route_template"));
        asset.setIdentityHash(rs.getString("identity_hash"));
        asset.setMappingConditionsJson(rs.getString("mapping_conditions_json"));
        var contract = contracts.readStoredContract(asset, rs.getString("accepted_contract_hash"),
                rs.getString("accepted_contract_json"));
        return contract == null ? "UNKNOWN" : risk(contract.path("sideEffect").asText());
    }

    private static String risk(String effect) {
        return switch (effect == null ? "" : effect) {
            case "NONE", "READ_ONLY" -> "READ";
            case "WRITE", "IDEMPOTENT_WRITE" -> "WRITE";
            case "IRREVERSIBLE" -> "IRREVERSIBLE";
            default -> "UNKNOWN";
        };
    }

    void insertModules(long projectId, List<Entry> rows, Long actor) {
        long now = System.currentTimeMillis();
        if (!rows.isEmpty()) jdbc.batchUpdate("""
                INSERT INTO capability_project_module
                (project_id,module_key,module_name,description,status,revision,updated_by,updated_at_ms)
                VALUES (?,?,?,?,?,1,?,?)
                """, rows, 250, (ps, row) -> {
            ps.setLong(1, projectId);
            ps.setString(2, row.moduleKey());
            ps.setString(3, row.name());
            ps.setString(4, row.description());
            ps.setString(5, row.status());
            ps.setObject(6, actor, java.sql.Types.BIGINT);
            ps.setLong(7, now);
        });
    }

    boolean inUse(long projectId, String key) {
        // Include retained links whose original asset has since disappeared from the live catalog.
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM capability_module_assignment WHERE project_id=? AND primary_module_key=?
                """, Long.class, projectId, key) > 0 || jdbc.queryForObject("""
                SELECT COUNT(*) FROM capability_module_reference WHERE project_id=? AND module_key=?
                """, Long.class, projectId, key) > 0;
    }

    void update(long projectId, Entry row, Long actor) {
        int count = jdbc.update("""
                UPDATE capability_project_module SET module_name=?,description=?,status=?,revision=revision+1,
                    updated_by=?,updated_at_ms=? WHERE project_id=? AND module_key=? AND revision=?
                """, row.name(), row.description(), row.status(), actor, System.currentTimeMillis(),
                projectId, row.moduleKey(), row.revision());
        if (count != 1) throw new IllegalStateException("模块已变化，请刷新后核对");
    }

    void replace(long projectId, Subject owner, Ownership row, Long actor) {
        long now = System.currentTimeMillis();
        if (row.revision() == 0) {
            jdbc.update("""
                    INSERT INTO capability_module_assignment
                    (project_id,subject_type,subject_id,primary_module_key,manual,revision,updated_by,updated_at_ms)
                    VALUES (?,?,?,?,1,1,?,?)
                    """, projectId, owner.type(), owner.id(), row.primary(), actor, now);
        } else {
            int count = jdbc.update("""
                    UPDATE capability_module_assignment SET primary_module_key=?,manual=1,revision=revision+1,
                        updated_by=?,updated_at_ms=? WHERE project_id=? AND subject_type=? AND subject_id=? AND revision=?
                    """, row.primary(), actor, now, projectId, owner.type(), owner.id(), row.revision());
            if (count != 1) throw new IllegalStateException("资源归属已变化，请刷新后核对");
            jdbc.update("DELETE FROM capability_module_reference WHERE project_id=? AND subject_type=? AND subject_id=?",
                    projectId, owner.type(), owner.id());
        }
        if (!row.references().isEmpty()) jdbc.batchUpdate("""
                INSERT INTO capability_module_reference (project_id,subject_type,subject_id,module_key) VALUES (?,?,?,?)
                """, row.references(), 32, (ps, key) -> {
            ps.setLong(1, projectId);
            ps.setString(2, owner.type());
            ps.setLong(3, owner.id());
            ps.setString(4, key);
        });
    }
}
