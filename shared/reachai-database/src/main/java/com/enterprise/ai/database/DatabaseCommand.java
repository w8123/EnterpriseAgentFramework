package com.enterprise.ai.database;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;

/** Uses the same built-in release resources as service bootstrap. No arbitrary file execution. */
public final class DatabaseCommand {
    private DatabaseCommand() {}

    public static void main(String[] args) {
        try {
            run(args);
        } catch (PlanProblem failure) {
            System.err.println(failure.getMessage());
            System.exit(2);
        } catch (SQLException failure) {
            System.err.printf("数据库操作未完成，SQLState=%s，错误码=%d。核对实例、权限、已执行语句和备份后再继续。%n",
                    failure.getSQLState(), failure.getErrorCode());
            System.exit(2);
        } catch (Exception failure) {
            System.err.println("无法执行，请检查配置、版本和输出路径。" + usage());
            System.exit(2);
        }
    }

    /** Only messages chosen by this command may be printed verbatim. */
    private static final class PlanProblem extends Exception {
        PlanProblem(String description) { super(description); }
    }

    private static String usage() {
        return "用法：plan | export <file> | apply <plan-sha256> --backup-confirmed [--adopt-legacy]";
    }

    static void run(String[] args) throws Exception {
        if (args.length == 0 || !Set.of("plan","export","apply").contains(args[0])) {
            throw new IllegalArgumentException(usage());
        }
        String filename = System.getenv("REACHAI_CONFIG_FILE");
        Map<String, Object> file = filename == null ? Map.of() : EnvFile.read(Path.of(filename));
        DatabaseSettings config = DatabaseSettings.from(key -> {
            String value = System.getenv(key);
            return value != null ? value : (String) file.get(key);
        });
        boolean toStdout = Arrays.equals(args, new String[]{"export", "-"});
        var out = toStdout ? System.err : System.out;
        var manager = new SchemaManager(config.vendor());
        boolean apply = "apply".equals(args[0]);
        try (var c = DriverManager.getConnection(config.url(), config.username(), config.password())) {
            if (apply && !SessionLock.acquire(c, config.vendor(), SchemaManager.LOCK, 0))
                throw new PlanProblem("数据库安装或升级正在进行，请稍后重新检查。");
            try {
                var report = manager.inspect(c);
                out.printf("%s %s  %s  %s -> %s  pending=%s%n", report.vendor(), report.productVersion(),
                        report.state(), report.currentVersion(), report.targetVersion(), report.pending());
                report.missing().forEach(m -> out.println("缺失 " + m));
                report.history().forEach(h -> out.println(h.version() + " " + h.kind() + " " + h.appliedAt()));
                if (report.state() == SchemaManager.State.DRIFT || report.state() == SchemaManager.State.INCOMPLETE
                        || report.state() == SchemaManager.State.CONFLICT) {
                    throw new PlanProblem("结构或升级历史异常。请核对目标、已执行的脚本与备份，禁止直接重放。");
                }
                String plan = manager.export(report);
                if (plan.isBlank()) return;
                String digest = manager.digest(c, plan);
                out.println("plan-sha256 " + digest);
                if (toStdout) {
                    System.out.write(plan.getBytes(StandardCharsets.UTF_8));
                } else if ("export".equals(args[0]) && args.length == 2) {
                    Files.writeString(Path.of(args[1]), plan, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
                } else if (apply) {
                    boolean legacy = report.state() == SchemaManager.State.LEGACY;
                    String[] expected = legacy ? new String[]{"apply",digest,"--backup-confirmed","--adopt-legacy"}
                            : new String[]{"apply",digest,"--backup-confirmed"};
                    if (!Arrays.equals(args, expected))
                        throw new PlanProblem("请重新核对目标、计划摘要和备份确认参数。" + usage());
                    out.println(manager.execute(c, report, digest).state());
                } else if (args.length != 1 || !"plan".equals(args[0])) throw new IllegalArgumentException(usage());
            } finally {
                if (apply) SessionLock.release(c, config.vendor(), SchemaManager.LOCK);
            }
        }
    }
}
