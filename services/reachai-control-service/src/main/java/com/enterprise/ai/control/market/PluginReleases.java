package com.enterprise.ai.control.market;

import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.enterprise.ai.control.market.PluginPackage.*;
import static com.enterprise.ai.control.market.PluginRegistry.atomicWrite;
import static com.enterprise.ai.control.market.PluginRegistry.readFile;

/** Local review queue and enterprise releases. Publication never changes state.json or grants execution. */
@Service
@RequiredArgsConstructor
public class PluginReleases {
    private final PluginRegistry registry;
    private final PlatformAuthAuditService audit;

    enum Status { PENDING, REJECTED, PUBLISHED, WITHDRAWN }
    record Entry(String id, String name, String version, String sha256, String revision, Status status,
                 long authorId, Long reviewerId, String updatedAt, String note) {}
    record Decision(String revision, String sha256, String action, boolean reviewed, String note) {}

    List<Entry> visible(PlatformAuthenticatedSession actor) throws IOException {
        var items = new ArrayList<Entry>();
        if (Files.notExists(registry.root())) return items;
        try (var dirs = Files.newDirectoryStream(registry.root(), "p-*")) {
            for (Path path : dirs) {
                String id = path.getFileName().toString().substring(2);
                if (!PLUGIN_ID.matcher(id).matches() || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) continue;
                try (var files = Files.newDirectoryStream(registry.dir(id), "review-*.json")) {
                    for (Path file : files) {
                        String name = file.getFileName().toString();
                        String version = name.substring(7, name.length() - 5);
                        if (!VERSION.matcher(version).matches()) continue;
                        Entry entry = read(id, version);
                        if (entry != null && allowed(actor, entry)) items.add(entry);
                    }
                }
            }
        }
        items.sort(Comparator.comparing((Entry item) -> Instant.parse(item.updatedAt())).reversed());
        return List.copyOf(items);
    }

    Entry submit(PlatformAuthenticatedSession actor, byte[] bytes, String sha) throws IOException {
        var pkg = registry.inspectPackage(bytes).summary();
        check(pkg.sha256().equals(sha), "草稿与校验摘要不一致，请重新校验");
        return registry.locked(pkg.id(), dir -> {
            registry.verifyImmutable(pkg);
            var old = read(pkg.id(), pkg.version());
            if (old != null) {
                if (old.status() == Status.PENDING && old.authorId() == actor.user().getId()
                        && old.sha256().equals(sha)) return old;
                if (old.status() != Status.REJECTED || old.authorId() != actor.user().getId()) {
                    throw conflict("该版本已提交或发布，请检查发布记录并更新版本号");
                }
            }
            var entry = new Entry(pkg.id(), pkg.name(), pkg.version(), sha, token(), Status.PENDING,
                    actor.user().getId(), null, now(), "");
            log(actor, entry, "SUBMIT");
            atomicWrite(candidate(entry), bytes);
            atomicWrite(pointer(entry.id(), entry.version()), JSON.writeValueAsBytes(entry));
            if (old != null && !old.sha256().equals(sha)) Files.deleteIfExists(candidate(old));
            return entry;
        });
    }

    byte[] source(PlatformAuthenticatedSession actor, String id, String version, String revision) throws IOException {
        Entry entry = require(actor, id, version, revision);
        return bytes(entry);
    }

    Entry review(PlatformAuthenticatedSession actor, String id, String version, Decision decision) throws IOException {
        if (!actor.hasGlobalPermission(PlatformPermissions.PLATFORM_ADMIN)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "发布插件需要平台管理权限");
        }
        return registry.locked(id, dir -> {
            Entry current = require(actor, id, version, decision.revision());
            if (!current.sha256().equals(decision.sha256())) throw conflict("审核摘要已变化，请重新查看原文");
            String note = decision.note() == null ? "" : decision.note().strip();
            check(note.length() <= 240 && note.chars().noneMatch(Character::isISOControl), "审核说明请使用 240 字以内的单行文本");
            Status next;
            if (current.status() == Status.PENDING && "PUBLISH".equals(decision.action())) {
                check(decision.reviewed(), "请先审阅本次提交的完整原文");
                next = Status.PUBLISHED;
            } else if (current.status() == Status.PENDING && "REJECT".equals(decision.action())) {
                check(!note.isBlank(), "请填写退回原因");
                next = Status.REJECTED;
            } else if (current.status() == Status.PUBLISHED && "WITHDRAW".equals(decision.action())) {
                check(!note.isBlank(), "请填写下架原因");
                next = Status.WITHDRAWN;
            } else throw conflict("当前发布状态不支持该操作，请刷新列表");
            Entry updated = new Entry(id, current.name(), version, current.sha256(), token(), next,
                    current.authorId(), actor.user().getId(), now(), note);
            if (next == Status.PUBLISHED) {
                byte[] data = bytes(current);
                var summary = registry.inspectPackage(data).summary();
                registry.verifyImmutable(summary);
                log(actor, updated, decision.action());
                Path file = registry.packageFile(id, version);
                if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) atomicWrite(file, data);
            } else {
                log(actor, updated, decision.action());
            }
            atomicWrite(pointer(id, version), JSON.writeValueAsBytes(updated));
            if (next == Status.PUBLISHED) Files.deleteIfExists(candidate(current));
            return updated;
        });
    }

    private void log(PlatformAuthenticatedSession actor, Entry entry, String action) {
        audit.record(actor, "PLUGIN_" + action + "_REQUESTED", "PLUGIN", entry.id(),
                Map.of("version", entry.version(), "sha256", entry.sha256(), "revision", entry.revision()));
    }

    private boolean allowed(PlatformAuthenticatedSession actor, Entry entry) {
        return actor.hasGlobalPermission(PlatformPermissions.PLATFORM_ADMIN)
                || actor.user().getId() == entry.authorId() || entry.status() == Status.PUBLISHED;
    }

    private Entry require(PlatformAuthenticatedSession actor, String id, String version, String revision) throws IOException {
        Entry entry = read(id, version);
        if (entry == null || !allowed(actor, entry)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到可访问的发布记录");
        }
        if (!entry.revision().equals(revision)) throw conflict("发布记录已变化，请刷新后重新查看");
        return entry;
    }

    private Path pointer(String id, String version) {
        check(version != null && VERSION.matcher(version).matches(), "插件版本不合法");
        return registry.dir(id).resolve("review-" + version + ".json");
    }

    private Entry read(String id, String version) throws IOException {
        Path path = pointer(id, version);
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return null;
        Entry entry = JSON.readValue(readFile(path), Entry.class);
        check(entry != null && id.equals(entry.id()) && version.equals(entry.version()) && entry.status() != null
                && entry.sha256() != null && entry.sha256().matches("[a-f0-9]{64}"), "发布记录异常");
        return entry;
    }

    private Path candidate(Entry entry) {
        return registry.dir(entry.id()).resolve("candidate-" + entry.sha256() + ".json");
    }

    private byte[] bytes(Entry entry) throws IOException {
        byte[] data = readFile(entry.status() == Status.PENDING || entry.status() == Status.REJECTED
                ? candidate(entry) : registry.packageFile(entry.id(), entry.version()));
        if (!entry.sha256().equals(digest(data))) throw conflict("发布文件摘要不匹配，已阻止读取");
        var pkg = parse(data).summary();
        if (!entry.id().equals(pkg.id()) || !entry.version().equals(pkg.version())) throw conflict("发布文件与记录不匹配");
        return data;
    }

    private static String now() { return Instant.now().toString(); }
    private static String token() { return UUID.randomUUID().toString(); }
    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
}
