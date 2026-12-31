package com.enterprise.ai.document;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * JDBC persistence access for {@code document_workspace_doc} and {@code document_workspace_version}.
 * Document reads bind the scope hash and owner columns and compare exact Java strings.
 * Version reads use the document ID only after the service verifies that document's owner.
 */
final class DocumentWorkspaceRepository {

    private static final String LIST_SUMMARIES_SQL =
            "SELECT id, tenant_id, identity_source, user_id, project_code, "
                    + "title, current_revision, label, external_ref, updated_at "
                    + "FROM document_workspace_doc "
                    + "WHERE scope_hash = ? AND tenant_id = ? AND identity_source = ? AND user_id = ? AND project_code = ? "
                    + "ORDER BY updated_at DESC, current_revision DESC, id ASC";

    private static final String FIND_BY_ID_SQL =
            "SELECT id, tenant_id, identity_source, user_id, project_code, "
                    + "title, current_revision, label, external_ref, content_json, updated_at "
                    + "FROM document_workspace_doc "
                    + "WHERE id = ? AND scope_hash = ? AND tenant_id = ? AND identity_source = ? AND user_id = ? AND project_code = ?";

    private static final String FIND_META_BY_ID_SQL =
            "SELECT id, tenant_id, identity_source, user_id, project_code, "
                    + "title, current_revision, label, external_ref, updated_at "
                    + "FROM document_workspace_doc "
                    + "WHERE id = ? AND scope_hash = ? AND tenant_id = ? AND identity_source = ? AND user_id = ? AND project_code = ?";

    private static final String FIND_BY_EXTERNAL_REF_SQL =
            "SELECT id, tenant_id, identity_source, user_id, project_code, "
                    + "title, current_revision, label, external_ref, content_json, updated_at "
                    + "FROM document_workspace_doc "
                    + "WHERE scope_hash = ? AND external_ref_hash = ? "
                    + "AND tenant_id = ? AND identity_source = ? AND user_id = ? AND project_code = ? AND external_ref = ?";

    private static final String INSERT_DOC_SQL =
            "INSERT INTO document_workspace_doc "
                    + "(id, tenant_id, identity_source, user_id, project_code, scope_hash, "
                    + "external_ref, external_ref_hash, title, current_revision, label, "
                    + "content_json, content_bytes, content_sha256, created_at, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1, NULL, ?, ?, ?, ?, ?)";

    private static final String UPDATE_DOC_OPTIMISTIC_SQL =
            "UPDATE document_workspace_doc "
                    + "SET title = ?, current_revision = ?, label = ?, "
                    + "content_json = ?, content_bytes = ?, content_sha256 = ?, updated_at = ? "
                    + "WHERE id = ? AND scope_hash = ? AND current_revision = ?";

    private static final String INSERT_VERSION_SQL =
            "INSERT INTO document_workspace_version "
                    + "(doc_id, revision, title, label, content_json, content_bytes, content_sha256, created_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String LIST_VERSIONS_SQL =
            "SELECT revision, title, label, created_at "
                    + "FROM document_workspace_version "
                    + "WHERE doc_id = ? "
                    + "ORDER BY revision DESC";

    private static final String FIND_VERSION_SQL =
            "SELECT revision, title, label, content_json, created_at "
                    + "FROM document_workspace_version "
                    + "WHERE doc_id = ? AND revision = ?";

    private final JdbcTemplate jdbcTemplate;

    DocumentWorkspaceRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    List<DocMetaRow> listSummaries(IdentityScope scope) {
        List<DocMetaRow> rows = jdbcTemplate.query(
                LIST_SUMMARIES_SQL,
                DocMetaRowMapper.INSTANCE,
                scope.scopeHash(),
                scope.tenantId(),
                scope.source(),
                scope.userId(),
                scope.projectCode());
        List<DocMetaRow> matched = new ArrayList<>(rows.size());
        for (DocMetaRow row : rows) {
            if (row.matchesScope(scope)) {
                matched.add(row);
            }
        }
        return matched;
    }

    DocFullRow findById(IdentityScope scope, String docId) {
        List<DocFullRow> rows = jdbcTemplate.query(
                FIND_BY_ID_SQL,
                DocFullRowMapper.INSTANCE,
                docId,
                scope.scopeHash(),
                scope.tenantId(),
                scope.source(),
                scope.userId(),
                scope.projectCode());
        for (DocFullRow row : rows) {
            if (docId.equals(row.id()) && row.matchesScope(scope)) {
                return row;
            }
        }
        return null;
    }

    DocMetaRow findMetaById(IdentityScope scope, String docId) {
        List<DocMetaRow> rows = jdbcTemplate.query(
                FIND_META_BY_ID_SQL,
                DocMetaRowMapper.INSTANCE,
                docId,
                scope.scopeHash(),
                scope.tenantId(),
                scope.source(),
                scope.userId(),
                scope.projectCode());
        for (DocMetaRow row : rows) {
            if (docId.equals(row.id()) && row.matchesScope(scope)) {
                return row;
            }
        }
        return null;
    }

    DocFullRow findByExternalRef(IdentityScope scope, String externalRef, String externalRefHash) {
        List<DocFullRow> rows = jdbcTemplate.query(
                FIND_BY_EXTERNAL_REF_SQL,
                DocFullRowMapper.INSTANCE,
                scope.scopeHash(),
                externalRefHash,
                scope.tenantId(),
                scope.source(),
                scope.userId(),
                scope.projectCode(),
                externalRef);
        for (DocFullRow row : rows) {
            if (row.matchesScope(scope) && externalRef.equals(row.externalRef())) {
                return row;
            }
        }
        return null;
    }

    void insertDocumentAndInitialVersion(
            IdentityScope scope,
            String docId,
            String externalRef,
            String externalRefHash,
            String title,
            DocumentContentValidator.ValidatedContent content,
            Instant createdAt) {
        Timestamp ts = Timestamp.from(createdAt);
        jdbcTemplate.update(
                INSERT_DOC_SQL,
                docId,
                scope.tenantId(),
                scope.source(),
                scope.userId(),
                scope.projectCode(),
                scope.scopeHash(),
                externalRef,
                externalRefHash,
                title,
                content.json(),
                content.byteLength(),
                content.sha256(),
                ts,
                ts);
        jdbcTemplate.update(
                INSERT_VERSION_SQL,
                docId,
                1,
                title,
                null,
                content.json(),
                content.byteLength(),
                content.sha256(),
                ts);
    }

    boolean updateDocumentAndInsertVersion(
            IdentityScope scope,
            String docId,
            int baseRevision,
            int newRevision,
            String title,
            String label,
            DocumentContentValidator.ValidatedContent content,
            Instant updatedAt) {
        Timestamp ts = Timestamp.from(updatedAt);
        int updated = jdbcTemplate.update(
                UPDATE_DOC_OPTIMISTIC_SQL,
                title,
                newRevision,
                label,
                content.json(),
                content.byteLength(),
                content.sha256(),
                ts,
                docId,
                scope.scopeHash(),
                baseRevision);
        if (updated != 1) {
            return false;
        }
        jdbcTemplate.update(
                INSERT_VERSION_SQL,
                docId,
                newRevision,
                title,
                label,
                content.json(),
                content.byteLength(),
                content.sha256(),
                ts);
        return true;
    }

    List<VersionSummaryRow> listVersions(String docId) {
        return jdbcTemplate.query(LIST_VERSIONS_SQL, VersionSummaryRowMapper.INSTANCE, docId);
    }

    VersionFullRow findVersion(String docId, int revision) {
        List<VersionFullRow> rows = jdbcTemplate.query(
                FIND_VERSION_SQL,
                VersionFullRowMapper.INSTANCE,
                docId,
                revision);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static Instant readInstant(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        if (ts == null) throw new SQLException("Missing required document timestamp: " + column);
        return ts.toInstant().truncatedTo(ChronoUnit.MILLIS);
    }

    record IdentityScope(
            String source,
            String tenantId,
            String userId,
            String projectCode,
            String scopeHash) {

        boolean matches(String tenant, String identitySource, String user, String project) {
            return tenantId.equals(tenant) && source.equals(identitySource)
                    && userId.equals(user) && projectCode.equals(project);
        }

        static IdentityScope of(String source, String tenantId, String userId, String projectCode) {
            String canonical = tenantId.length() + ":" + tenantId
                    + "|" + source.length() + ":" + source
                    + "|" + userId.length() + ":" + userId
                    + "|" + projectCode.length() + ":" + projectCode;
            return new IdentityScope(
                    source,
                    tenantId,
                    userId,
                    projectCode,
                    DocumentContentValidator.sha256Hex(canonical));
        }
    }

    record DocMetaRow(
            String id,
            String tenantId,
            String source,
            String userId,
            String projectCode,
            String title,
            int currentRevision,
            String label,
            String externalRef,
            Instant updatedAt) {

        boolean matchesScope(IdentityScope scope) {
            return scope.matches(tenantId, source, userId, projectCode);
        }
    }

    record DocFullRow(
            String id,
            String tenantId,
            String source,
            String userId,
            String projectCode,
            String title,
            int currentRevision,
            String label,
            String externalRef,
            String contentJson,
            Instant updatedAt) {

        boolean matchesScope(IdentityScope scope) {
            return scope.matches(tenantId, source, userId, projectCode);
        }
    }

    record VersionSummaryRow(
            int revision,
            String title,
            String label,
            Instant createdAt) {
    }

    record VersionFullRow(
            int revision,
            String title,
            String label,
            String contentJson,
            Instant createdAt) {
    }

    private enum DocMetaRowMapper implements RowMapper<DocMetaRow> {
        INSTANCE;

        @Override
        public DocMetaRow mapRow(ResultSet rs, int rowNum) throws SQLException {
            return new DocMetaRow(
                    rs.getString("id"),
                    rs.getString("tenant_id"),
                    rs.getString("identity_source"),
                    rs.getString("user_id"),
                    rs.getString("project_code"),
                    rs.getString("title"),
                    rs.getInt("current_revision"),
                    rs.getString("label"),
                    rs.getString("external_ref"),
                    readInstant(rs, "updated_at"));
        }
    }

    private enum DocFullRowMapper implements RowMapper<DocFullRow> {
        INSTANCE;

        @Override
        public DocFullRow mapRow(ResultSet rs, int rowNum) throws SQLException {
            return new DocFullRow(
                    rs.getString("id"),
                    rs.getString("tenant_id"),
                    rs.getString("identity_source"),
                    rs.getString("user_id"),
                    rs.getString("project_code"),
                    rs.getString("title"),
                    rs.getInt("current_revision"),
                    rs.getString("label"),
                    rs.getString("external_ref"),
                    rs.getString("content_json"),
                    readInstant(rs, "updated_at"));
        }
    }

    private enum VersionSummaryRowMapper implements RowMapper<VersionSummaryRow> {
        INSTANCE;

        @Override
        public VersionSummaryRow mapRow(ResultSet rs, int rowNum) throws SQLException {
            return new VersionSummaryRow(
                    rs.getInt("revision"),
                    rs.getString("title"),
                    rs.getString("label"),
                    readInstant(rs, "created_at"));
        }
    }

    private enum VersionFullRowMapper implements RowMapper<VersionFullRow> {
        INSTANCE;

        @Override
        public VersionFullRow mapRow(ResultSet rs, int rowNum) throws SQLException {
            return new VersionFullRow(
                    rs.getInt("revision"),
                    rs.getString("title"),
                    rs.getString("label"),
                    rs.getString("content_json"),
                    readInstant(rs, "created_at"));
        }
    }
}
