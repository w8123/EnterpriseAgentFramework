package com.enterprise.ai.database;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;

/** A release is an ordered, immutable prefix of receipts. Never infer data migrations from DDL. */
public final class SchemaManager {
    public static final String LOCK = "reachai.schema.bootstrap";
    private static final String LEDGER = "control_schema_history";
    private static final String ROOT = "/reachai/schema/";
    public enum State { EMPTY, LEGACY, INCOMPLETE, DRIFT, CONFLICT, PENDING, READY }
    public record Receipt(String version, String kind, String appliedAt) {}
    public record Report(String vendor, String productVersion, String currentVersion, String targetVersion,
                         State state, List<String> pending, List<Receipt> history, List<String> missing) {}
    record Step(String version, String sql, String hash) {}
    private final DatabaseVendor vendor;
    private final List<Step> steps;

    public SchemaManager(DatabaseVendor vendor) {
        this.vendor = vendor;
        this.steps = new ArrayList<>();
        for (String line : resource("database/versions.txt").lines().toList()) {
            if (line.isBlank() || line.startsWith("#")) continue;
            String version = line.strip();
            if (!version.matches("[0-9]{8}\\.[0-9]{2}") ||
                    (!steps.isEmpty() && version.compareTo(target()) <= 0))
                throw new IllegalStateException("Invalid migration order");
            String local = "database/" + vendor.id + "/" + version + ".sql";
            String sql = resource(SchemaManager.class.getResource(ROOT + local) == null
                    ? "database/" + version + ".sql" : local);
            steps.add(new Step(version, sql, sha256(sql)));
        }
        if (steps.isEmpty()) throw new IllegalStateException("No migrations packaged");
    }

    static String resource(String name) {
        try (var in = SchemaManager.class.getResourceAsStream(ROOT + name)) {
            if (in == null) throw new IllegalStateException("Missing database resource " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public String target() {
        return steps.get(steps.size() - 1).version;
    }

    public Report inspect(Connection c) throws SQLException {
        vendor.verify(c);
        Map<String, Set<String>> columns = new HashMap<>();
        String schema = vendor == DatabaseVendor.DM ? c.getSchema() : c.getCatalog();
        if (schema == null || schema.isBlank()) throw new SQLException("请指定应用数据库或模式");
        String sql = vendor == DatabaseVendor.MYSQL
                ? "SELECT table_name,column_name FROM information_schema.columns WHERE table_schema=DATABASE()"
                : "SELECT table_name,column_name FROM all_tab_columns WHERE owner=SYS_CONTEXT('USERENV','CURRENT_SCHEMA')";
        try (var s = c.createStatement(); var rows = s.executeQuery(sql)) {
            while (rows.next()) {
                String name = rows.getString(1).toLowerCase(Locale.ROOT);
                columns.computeIfAbsent(name, key -> new HashSet<>()).add(rows.getString(2).toLowerCase(Locale.ROOT));
            }
        }
        var history = new ArrayList<Receipt>();
        State state = columns.isEmpty() ? State.EMPTY : State.LEGACY;
        var missing = new ArrayList<String>();
        if (columns.containsKey(LEDGER)) {
            state = State.INCOMPLETE;
            try (var s = c.createStatement(); var r = s.executeQuery(
                    "SELECT version_id,script_hash,change_kind,applied_at FROM control_schema_history ORDER BY version_id")) {
                while (r.next()) {
                    int i = history.size();
                    String version = r.getString(1);
                    String kind = r.getString(3);
                    if ("STARTED".equals(kind)) {
                        state = State.INCOMPLETE;
                        break;
                    }
                    if (i >= steps.size() || !steps.get(i).version.equals(version)
                            || !steps.get(i).hash.equals(r.getString(2))
                            || !Set.of("BASELINE", "ADOPT", "UPGRADE").contains(kind)) {
                        state = State.CONFLICT;
                        break;
                    }
                    history.add(new Receipt(version, kind, r.getString(4)));
                    state = history.size() == steps.size() ? State.READY : State.PENDING;
                }
            }
        }
        if (state == State.READY || state == State.LEGACY || state == State.PENDING) {
            // For onboarding use the frozen pre-managed layout, never the newest release's columns.
            String spec = "database/" + (state == State.LEGACY ? steps.get(0).version : history.get(history.size() - 1).version) + ".schema";
            Map<String, Set<String>> unique = uniqueKeys(c);
            for (String line : resource(spec).lines().toList()) {
                if (line.startsWith("#") || line.isBlank()) continue;
                String[] parts = line.split("\\|", -1);
                if (state == State.LEGACY && LEDGER.equals(parts[0])) continue;
                Set<String> actual = columns.get(parts[0]);
                if (actual == null) missing.add(parts[0]);
                else {
                    for (String column : parts[1].split(",")) {
                        if (!actual.contains(column)) missing.add(parts[0] + "." + column);
                    }
                    String[] keys = vendor == DatabaseVendor.DM ? parts[3].split(",") : parts[2].split(";");
                    for (String key : keys) {
                        if (!key.isBlank() && !unique.getOrDefault(parts[0], Set.of()).contains(key))
                            missing.add(parts[0] + ".unique(" + key + ")");
                    }
                }
            }
            if (!missing.isEmpty()) state = State.DRIFT;
        }
        List<String> pending = switch (state) {
            case LEGACY, PENDING, EMPTY -> steps.subList(history.size(), steps.size()).stream().map(Step::version).toList();
            default -> List.of();
        };
        return new Report(vendor.id, c.getMetaData().getDatabaseProductVersion(),
                history.isEmpty() ? null : history.get(history.size() - 1).version,
                target(), state, pending, List.copyOf(history), List.copyOf(missing));
    }

    private Map<String, Set<String>> uniqueKeys(Connection c) throws SQLException {
        String query = vendor == DatabaseVendor.MYSQL
                ? "SELECT table_name, GROUP_CONCAT(column_name ORDER BY seq_in_index) "
                    + "FROM information_schema.statistics WHERE table_schema=DATABASE() AND non_unique=0 "
                    + "GROUP BY table_name,index_name"
                : "SELECT table_name,index_name FROM all_indexes "
                    + "WHERE owner=SYS_CONTEXT('USERENV','CURRENT_SCHEMA') AND uniqueness='UNIQUE'";
        Map<String, Set<String>> keys = new HashMap<>();
        try (var s = c.createStatement(); var r = s.executeQuery(query)) {
            while (r.next()) {
                String key = r.getString(2);
                if (key != null) keys.computeIfAbsent(r.getString(1).toLowerCase(Locale.ROOT),
                        ignored -> new HashSet<>()).add(key.toLowerCase(Locale.ROOT));
            }
        }
        return keys;
    }

    public String export(Report report) {
        if (!vendor.id.equals(report.vendor)) throw new IllegalArgumentException("目标引擎不一致");
        if (report.state == State.EMPTY) {
            String sql = resource(vendor.baseline);
            // A DBA's client must stay in the selected schema, as the JDBC executor does.
            if (vendor == DatabaseVendor.MYSQL) {
                sql = sql.replaceFirst("(?ims)^CREATE DATABASE IF NOT EXISTS [^;]+;\\s*USE \\x60reach_ai\\x60;", "");
                if (java.util.regex.Pattern.compile("(?im)^\\s*(CREATE DATABASE |USE )").matcher(sql).find())
                    throw new IllegalStateException("基线含未识别的数据库切换命令");
            }
            return sql;
        }
        if (report.state != State.LEGACY && report.state != State.PENDING && report.state != State.READY)
            throw new IllegalStateException("结构或历史异常，禁止生成执行计划");
        StringBuilder out = new StringBuilder();
        for (Step step : steps.subList(report.history.size(), steps.size())) {
            out.append("-- ReachAI ").append(step.version).append('\n');
            // Onboarding creates the ledger itself. All later DDL may commit implicitly,
            // so persist a marker first and never offer an interrupted step for blind replay.
            boolean adopt = step == steps.get(0);
            if (adopt) out.append(step.sql.strip()).append('\n');
            out.append("INSERT INTO control_schema_history(version_id, script_hash, change_kind) VALUES ('")
                    .append(step.version).append("', '").append(step.hash).append("', '")
                    .append(adopt ? "ADOPT" : "STARTED").append("');\n");
            if (!adopt) {
                out.append(step.sql.strip()).append('\n')
                        .append("UPDATE control_schema_history SET change_kind='UPGRADE', applied_at=CURRENT_TIMESTAMP ")
                        .append("WHERE version_id='").append(step.version).append("' AND change_kind='STARTED';\n");
            }
        }
        return out.toString();
    }

    /** Call only with the installation lock held. Upgrades require a separately reviewed plan digest. */
    public Report execute(Connection c, Report before, String expectedDigest) throws SQLException {
        String script = export(before);
        if (!digest(c, script).equals(expectedDigest)) throw new SQLException("目标或计划已变化，请重新核对");
        int number = 0;
        try (var s = c.createStatement()) {
            if (vendor == DatabaseVendor.MYSQL) s.execute("SET NAMES utf8mb4");
            for (String sql : SqlScriptSplitter.split(script, vendor == DatabaseVendor.MYSQL)) {
                String head = sql.toUpperCase(Locale.ROOT);
                if (head.startsWith("CREATE DATABASE") || head.startsWith("USE ")) continue;
                number++;
                s.execute(sql);
            }
        } catch (SQLException e) {
            throw new SQLException("数据库脚本在第 " + number + " 条中断，需核对已落库的 DDL 和备份",
                    e.getSQLState(), e.getErrorCode());
        }
        Report after = inspect(c);
        if (after.state != State.READY) throw new SQLException("执行后结构或升级记录校验失败");
        return after;
    }

    public String digest(Connection c, String script) throws SQLException {
        return sha256(vendor.id + "\n" + c.getMetaData().getURL() + "\n" + c.getCatalog() + "\n"
                + c.getSchema() + "\n" + c.getMetaData().getUserName() + "\n" + script);
    }
}
