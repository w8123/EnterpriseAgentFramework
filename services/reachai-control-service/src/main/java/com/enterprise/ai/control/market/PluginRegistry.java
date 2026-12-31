package com.enterprise.ai.control.market;

import com.enterprise.ai.control.agentskill.AgentSkillPackageInspector;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** One installation per deployment. Only the small state pointer changes on activation. */
@Service
public class PluginRegistry {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path root;
    private final PlatformAuthAuditService audit;
    private final AgentSkillPackageInspector skillInspector;

    PluginRegistry(@Value("${reachai.plugins.directory}") String directory, PlatformAuthAuditService audit,
                   AgentSkillPackageInspector skillInspector) {
        this.root = Path.of(directory).toAbsolutePath().normalize();
        this.audit = audit;
        this.skillInspector = skillInspector;
    }

    record Installation(PluginPackage.Summary manifest, String revision, boolean enabled, String previousVersion) {}
    record Preview(PluginPackage.Summary manifest, Installation current) {}
    private record Release(String version, String sha256) {}
    private record State(String revision, boolean enabled, Release active, Release previous) {}

    List<Installation> list(boolean admin) throws IOException {
        if (Files.notExists(root)) return List.of();
        List<Installation> result = new ArrayList<>();
        try (var entries = Files.newDirectoryStream(root, "p-*")) {
            for (Path dir : entries) {
                String id = dir.getFileName().toString().substring(2);
                if (!PluginPackage.PLUGIN_ID.matcher(id).matches()) continue;
                State state = readState(id);
                if (state != null && (admin || state.enabled())) result.add(view(id, state));
            }
        }
        result.sort(Comparator.comparing(item -> item.manifest().id()));
        return result;
    }

    PluginPackage inspectPackage(byte[] data) throws IOException {
        PluginPackage parsed = PluginPackage.parse(data);
        parsed.inspectSkills(skillInspector);
        return parsed;
    }

    Preview preview(byte[] data) throws IOException {
        PluginPackage.Summary pkg = inspectPackage(data).summary();
        verifyImmutable(pkg);
        return new Preview(pkg, view(pkg.id(), readState(pkg.id())));
    }

    PluginPackage.Contribution contribution(String id, String revision, String key) throws IOException {
        State state = readState(id);
        if (state == null || !state.enabled()) throw missing();
        requireRevision(state, revision);
        return load(id, state.active()).contributions().stream()
                .filter(item -> item.extension().id().equals(key)).findFirst().orElseThrow(PluginRegistry::missing);
    }

    PluginPackage pinned(String id, String version, String sha256) throws IOException {
        State state = readState(id);
        if (state == null || !state.enabled() || !state.active().version().equals(version)
                || !state.active().sha256().equals(sha256)) return null;
        return load(id, state.active());
    }

    Installation install(byte[] data, String digest, String revision, PlatformAuthenticatedSession actor) throws IOException {
        PluginPackage.Summary pkg = inspectPackage(data).summary();
        if (!pkg.sha256().equals(digest)) throw conflict("文件与预检摘要不一致，请重新检查");
        return change(pkg.id(), revision, actor, "INSTALL", current -> {
            verifyImmutable(pkg);
            if (current != null && current.active().sha256().equals(digest)) return current;
            Path path = packageFile(pkg.id(), pkg.version());
            if (Files.notExists(path)) atomicWrite(path, data);
            Release next = new Release(pkg.version(), digest);
            return new State(token(), false, next, current == null ? null : current.active());
        });
    }

    Installation update(String id, String revision, String action, PlatformAuthenticatedSession actor) throws IOException {
        PluginPackage.check(action != null && List.of("ENABLE", "DISABLE", "ROLLBACK", "UNINSTALL").contains(action),
                "未知的插件操作");
        return change(id, revision, actor, action, current -> {
            if (current == null) throw missing();
            return switch (action) {
                case "UNINSTALL" -> null;
                case "ROLLBACK" -> {
                    if (current.previous() == null) throw conflict("没有可以回退的版本");
                    yield new State(token(), false, current.previous(), current.active());
                }
                default -> new State(token(), "ENABLE".equals(action), current.active(), current.previous());
            };
        });
    }

    private interface Mutation {
        State apply(State current) throws IOException;
    }

    interface LockedOperation<T> { T apply(Path directory) throws IOException; }

    synchronized <T> T locked(String id, LockedOperation<T> operation) throws IOException {
        Path dir = dir(id);
        Files.createDirectories(dir);
        try (var channel = FileChannel.open(dir.resolve(".lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS); var lock = channel.lock()) {
            return operation.apply(dir);
        }
    }

    private Installation change(String id, String revision, PlatformAuthenticatedSession actor,
                                String action, Mutation mutation) throws IOException {
        return locked(id, dir -> {
            State current = readState(id);
            requireRevision(current, revision);
            State next = mutation.apply(current);
            Installation result = view(id, next);
            if (current == next) return result;
            Release release = next == null ? current.active() : next.active();
            // Audit the intent before writing the pointer. No package data or environment secrets in the event.
            audit.record(actor, "PLUGIN_" + action + "_REQUESTED", "PLUGIN", id,
                    Map.of("version", release.version(), "sha256", release.sha256(), "revision", revision));
            Path pointer = dir.resolve("state.json");
            if (next == null) Files.delete(pointer);
            else atomicWrite(pointer, JSON.writeValueAsBytes(next));
            return result;
        });
    }

    private Installation view(String id, State state) throws IOException {
        if (state == null) return null;
        return new Installation(load(id, state.active()).summary(), state.revision(), state.enabled(),
                state.previous() == null ? null : state.previous().version());
    }

    private State readState(String id) throws IOException {
        Path pointer = dir(id).resolve("state.json");
        if (Files.notExists(pointer, LinkOption.NOFOLLOW_LINKS)) return null;
        return JSON.readValue(readFile(pointer), State.class);
    }

    void verifyImmutable(PluginPackage.Summary pkg) throws IOException {
        Path path = packageFile(pkg.id(), pkg.version());
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)
                && !pkg.sha256().equals(PluginPackage.digest(readFile(path)))) {
            throw conflict("该版本已有不同内容，请更新版本号后重新打包");
        }
    }

    private PluginPackage load(String id, Release release) throws IOException {
        byte[] data = readFile(packageFile(id, release.version()));
        if (!PluginPackage.digest(data).equals(release.sha256())) throw conflict("插件文件摘要校验失败");
        PluginPackage pkg = PluginPackage.parse(data);
        if (!id.equals(pkg.summary().id()) || !release.version().equals(pkg.summary().version())) {
            throw conflict("插件内容与安装记录不一致");
        }
        return pkg;
    }

    Path root() { return root; }

    Path dir(String id) {
        PluginPackage.check(id != null && PluginPackage.PLUGIN_ID.matcher(id).matches(), "插件标识不合法");
        Path dir = root.resolve("p-" + id);
        if (Files.isSymbolicLink(dir)) throw conflict("插件目录不可为符号链接");
        return dir;
    }

    Path packageFile(String id, String version) {
        PluginPackage.check(version != null && PluginPackage.VERSION.matcher(version).matches(), "插件版本不合法");
        return dir(id).resolve("v-" + version + ".json");
    }

    static byte[] readFile(Path file) throws IOException {
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] data = input.readNBytes(PluginPackage.MAX_BYTES + 1);
            if (data.length > PluginPackage.MAX_BYTES) throw conflict("插件文件大小异常");
            return data;
        }
    }

    static void atomicWrite(Path target, byte[] data) throws IOException {
        Path tmp = Files.createTempFile(target.getParent(), ".upload-", ".tmp");
        try {
            Files.write(tmp, data);
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static String token() { return UUID.randomUUID().toString(); }

    private static void requireRevision(State state, String revision) {
        if (!Objects.equals(state == null ? "new" : state.revision(), revision)) {
            throw conflict("插件状态已变化，请刷新后再操作");
        }
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "未找到已启用的插件或扩展项");
    }
}
