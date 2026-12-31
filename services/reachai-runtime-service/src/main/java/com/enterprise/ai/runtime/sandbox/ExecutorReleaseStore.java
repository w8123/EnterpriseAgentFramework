package com.enterprise.ai.runtime.sandbox;

import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.*;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

public final class ExecutorReleaseStore {
    public record Release(String provider, String version, String sha256) {}
    public record Pin(Release release, String environmentId, int environmentVersion, String image) {}
    public record Track(Pin active, Pin previous, boolean enabled) {}
    public record State(long revision, Map<String, Track> tracks, List<Pin> verified,
            String actor, String action, String changedAt) {}
    private interface TempWriter { void write(Path temp) throws IOException; }

    private static final Set<String> PROVIDERS = Set.of("CODEX", "OPENCODE", "DEEPSEEK_HARNESS", "ANTIGRAVITY");
    private static final Pattern SEMVER = Pattern.compile(
            "(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)"
                    + "(?:-[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?(?:\\+[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final HexFormat HEX = HexFormat.of();
    private static final int MAX_CATALOG = 256, MAX_VERSION_LEN = 64, MAX_META_BYTES = 2 * 1024 * 1024;
    private static final long MAX_BINARY_BYTES = 512L * 1024 * 1024;

    private final Path root;
    private final ObjectMapper mapper;
    private final ObjectReader catalogReader, stateReader;

    public ExecutorReleaseStore(Path root, ObjectMapper mapper) {
        this.root = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.catalogReader = mapper.readerFor(Release[].class)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).without(DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY);
        this.stateReader = mapper.readerFor(State.class)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
    }

    public List<Release> catalog() {
        Release[] parsed = readJson(root.resolve("releases.json"), catalogReader, "发布清单文件异常");
        if (parsed == null) return List.of();
        if (parsed.length > MAX_CATALOG) throw SandboxAdminException.corrupted("发布清单条目数量超限");
        Set<String> seen = new HashSet<>();
        List<Release> releases = new ArrayList<>(parsed.length);
        for (Release r : parsed) {
            validateRelease(r, false);
            if (!seen.add(r.provider() + '\0' + r.version())) throw SandboxAdminException.corrupted("发布清单存在重复版本");
            releases.add(r);
        }
        return List.copyOf(releases);
    }

    public State state() {
        State raw = readJson(root.resolve("state.json"), stateReader, "状态文件异常");
        if (raw == null) return new State(1L, Map.of(), List.of(), null, null, null);
        if (raw.revision() < 1L || raw.tracks() == null || raw.verified() == null) throw SandboxAdminException.corrupted("状态文件内容无效");
        return new State(raw.revision(), copyTracks(raw.tracks(), false),
                copyVerified(raw.verified(), false), raw.actor(), raw.action(), raw.changedAt());
    }

    public boolean installed(Release r) { validateRelease(r, true); return regularFileIn("blobs", r.sha256()); }
    public boolean available(Release r) { validateRelease(r, true); return regularFileIn("blobs", r.sha256()) || regularFileIn("inbox", r.sha256()); }

    public Path verifiedBinary(Release r) {
        validateRelease(r, true);
        if (!catalog().contains(r)) throw SandboxAdminException.badRequest("目标版本未在发布清单中批准");
        Path binary = childDir("blobs", false, "执行器二进制文件未安装").resolve(r.sha256());
        requireBinary(binary, "执行器二进制文件未安装", "执行器二进制文件异常");
        if (!streamSha256(binary, null, "执行器二进制文件未安装").equals(r.sha256())) throw SandboxAdminException.corrupted("执行器二进制文件校验失败");
        return binary;
    }

    public void install(Release r, String uploadId) {
        validateRelease(r, true);
        if (uploadId != null && !UUID_PATTERN.matcher(uploadId).matches()) throw SandboxAdminException.badRequest("上传标识格式无效");
        Path source = childDir("inbox", false, "待安装文件不存在").resolve(uploadId == null ? r.sha256() : uploadId + ".upload");
        requireBinary(source, "待安装文件不存在", "待安装文件无效或大小超限");
        Path blobsDir = childDir("blobs", true, null);
        atomicReplace(blobsDir, blobsDir.resolve(r.sha256()), ".install-", "目标二进制路径异常", temp -> {
            if (!streamSha256(source, temp, "待安装文件不存在").equals(r.sha256())) throw SandboxAdminException.badRequest("安装包校验和不匹配");
        });
    }

    public synchronized State save(long expected, Map<String, Track> tracks, List<Pin> verified, String actor, String action) {
        Map<String, Track> safeTracks = copyTracks(tracks, true);
        List<Pin> safeVerified = copyVerified(verified, true);
        State current = state();
        if (current.revision() != expected || current.revision() == Long.MAX_VALUE) throw SandboxAdminException.conflict("状态版本冲突，请刷新后重试");
        State next = new State(current.revision() + 1L, safeTracks, safeVerified, actor, action, Instant.now().toString());
        byte[] json;
        try { json = mapper.writeValueAsBytes(next); } catch (IOException e) { throw SandboxAdminException.badRequest("状态数据无法序列化"); }
        checkRoot(true);
        atomicReplace(root, root.resolve("state.json"), ".state-", "状态文件异常",
                temp -> Files.write(temp, json, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING));
        return next;
    }

    private static final long RESERVATION_TTL_MILLIS = 7L * 24 * 3600 * 1000;

    void reserve(String id, Pin pin) {
        validatePin(pin, true);
        Path file = reservation(id, true);
        sweepExpiredReservationsQuietly(file.getParent());
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) throw SandboxAdminException.conflict("执行器已锁定");
        atomicReplace(file.getParent(), file, ".reserve-", "执行器版本记录异常",
                temp -> Files.write(temp, mapper.writeValueAsBytes(pin), StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING));
    }

    void release(String id) {
        if (id == null || !id.matches("mex_[a-f0-9]{32}")) {
            return;
        }
        Path jobsDir = childDir("jobs", false, null);
        if (jobsDir == null) {
            return;
        }
        try {
            Files.deleteIfExists(jobsDir.resolve(id + ".json"));
        } catch (IOException ignored) {
        }
    }

    private void sweepExpiredReservationsQuietly(Path jobsDir) {
        if (jobsDir == null) return;
        long cutoff = System.currentTimeMillis() - RESERVATION_TTL_MILLIS;
        try (var stream = Files.newDirectoryStream(jobsDir, "mex_*.json")) {
            for (Path candidate : stream) {
                BasicFileAttributes attrs = readAttrs(candidate);
                if (attrs != null && attrs.isRegularFile() && !attrs.isSymbolicLink()
                        && attrs.lastModifiedTime().toMillis() < cutoff) {
                    Files.deleteIfExists(candidate);
                }
            }
        } catch (Exception ignored) {
        }
    }

    Pin reserved(String id) {
        Pin pin = readJson(reservation(id, false), mapper.readerFor(Pin.class), "无法读取执行器版本");
        validatePin(pin, false);
        return pin;
    }

    private Path reservation(String id, boolean create) {
        if (id == null || !id.matches("mex_[a-f0-9]{32}")) throw SandboxAdminException.badRequest("无效的执行编号");
        return childDir("jobs", create, "缺少任务版本记录").resolve(id + ".json");
    }

    private boolean regularFileIn(String dirName, String fileName) {
        Path dir = childDir(dirName, false, null);
        return dir != null && Files.isRegularFile(dir.resolve(fileName), LinkOption.NOFOLLOW_LINKS);
    }

    private Path childDir(String name, boolean create, String missingMsg) {
        checkRoot(create);
        Path dir = root.resolve(name);
        BasicFileAttributes a = readAttrs(dir);
        if (a == null) {
            if (!create) { if (missingMsg != null) throw SandboxAdminException.unavailable(missingMsg); return null; }
            try { Files.createDirectory(dir); } catch (FileAlreadyExistsException ignored) {}
            catch (IOException e) { throw SandboxAdminException.unavailable("无法创建存储目录"); }
            a = readAttrs(dir);
        }
        if (a == null || a.isSymbolicLink() || !a.isDirectory()) throw SandboxAdminException.corrupted("存储目录结构异常");
        return dir;
    }

    private void checkRoot(boolean create) {
        if (Files.exists(root, LinkOption.NOFOLLOW_LINKS)) { if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) throw SandboxAdminException.corrupted("存储目录结构异常"); }
        else if (create) { try { Files.createDirectories(root); } catch (IOException e) { throw SandboxAdminException.unavailable("无法创建存储根目录"); } }
    }

    private <T> T readJson(Path file, ObjectReader reader, String badMsg) {
        checkRoot(false);
        BasicFileAttributes a = readAttrs(file);
        if (a == null) return null;
        if (a.isSymbolicLink() || !a.isRegularFile() || a.size() > MAX_META_BYTES) throw SandboxAdminException.corrupted(badMsg);
        byte[] bytes;
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            bytes = in.readNBytes(MAX_META_BYTES + 1);
        } catch (IOException e) {
            throw Files.isSymbolicLink(file) ? SandboxAdminException.corrupted(badMsg) : SandboxAdminException.unavailable("读取存储文件失败");
        }
        if (bytes.length > MAX_META_BYTES) throw SandboxAdminException.corrupted(badMsg);
        try {
            T value = reader.readValue(bytes);
            if (value != null) return value;
        } catch (IOException ignored) {}
        throw SandboxAdminException.corrupted(badMsg);
    }

    private void requireBinary(Path file, String missingMsg, String badMsg) {
        BasicFileAttributes a = readAttrs(file);
        if (a == null) throw SandboxAdminException.unavailable(missingMsg);
        if (a.isSymbolicLink() || !a.isRegularFile() || a.size() <= 0L || a.size() > MAX_BINARY_BYTES) throw SandboxAdminException.corrupted(badMsg);
    }

    private String streamSha256(Path source, Path dest, String missingMsg) {
        MessageDigest md;
        try { md = MessageDigest.getInstance("SHA-256"); } catch (NoSuchAlgorithmException e) { throw SandboxAdminException.unavailable("校验算法不可用"); }
        long total = 0L;
        byte[] buf = new byte[65536];
        try (InputStream in = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS);
                OutputStream out = dest == null ? null : Files.newOutputStream(dest, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            for (int n; (n = in.read(buf)) >= 0; ) {
                if ((total += n) > MAX_BINARY_BYTES) throw SandboxAdminException.corrupted("文件大小超出允许范围");
                md.update(buf, 0, n);
                if (out != null) out.write(buf, 0, n);
            }
        } catch (NoSuchFileException e) { throw SandboxAdminException.unavailable(missingMsg); }
        catch (IOException e) {
            throw Files.isSymbolicLink(source) ? SandboxAdminException.corrupted("文件类型无效") : SandboxAdminException.unavailable("读写存储文件失败");
        }
        if (total <= 0L) throw SandboxAdminException.corrupted("文件内容为空");
        return HEX.formatHex(md.digest());
    }

    private void atomicReplace(Path dir, Path target, String prefix, String badMsg, TempWriter writer) {
        BasicFileAttributes a = readAttrs(target);
        if (a != null && (a.isSymbolicLink() || !a.isRegularFile())) throw SandboxAdminException.corrupted(badMsg);
        Path temp = null;
        boolean moved = false;
        try {
            temp = Files.createTempFile(dir, prefix, ".tmp");
            writer.write(temp);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } catch (IOException e) { throw SandboxAdminException.unavailable("原子写入存储文件失败"); }
        finally { if (!moved && temp != null) { try { Files.deleteIfExists(temp); } catch (IOException ignored) {} } }
    }

    private Map<String, Track> copyTracks(Map<String, Track> tracks, boolean input) {
        if (tracks == null) throw invalid(input, "状态轨道配置无效");
        Map<String, Track> copy = new LinkedHashMap<>();
        for (var e : tracks.entrySet()) {
            Track t = e.getValue();
            if (e.getKey() == null || e.getKey().isBlank() || t == null) throw invalid(input, "状态轨道配置无效");
            if (t.active() != null) validatePin(t.active(), input);
            if (t.previous() != null) validatePin(t.previous(), input);
            copy.put(e.getKey(), t);
        }
        return Collections.unmodifiableMap(copy);
    }

    private List<Pin> copyVerified(List<Pin> verified, boolean input) {
        if (verified == null) throw invalid(input, "已验证版本列表无效");
        List<Pin> copy = new ArrayList<>(verified);
        for (Pin pin : copy) validatePin(pin, input);
        return List.copyOf(copy);
    }

    private void validatePin(Pin pin, boolean input) {
        if (pin == null || pin.environmentVersion() < 0) throw invalid(input, "版本固定信息无效");
        validateRelease(pin.release(), input);
    }

    private void validateRelease(Release r, boolean input) {
        if (r == null || r.provider() == null || !PROVIDERS.contains(r.provider())
                || r.version() == null || r.version().length() > MAX_VERSION_LEN || !SEMVER.matcher(r.version()).matches()
                || r.sha256() == null || !SHA256.matcher(r.sha256()).matches()) throw invalid(input, "发布版本信息无效");
    }

    private static BasicFileAttributes readAttrs(Path path) {
        try { return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS); }
        catch (NoSuchFileException e) { return null; }
        catch (IOException e) { throw SandboxAdminException.unavailable("访问存储文件失败"); }
    }

    private static SandboxAdminException invalid(boolean input, String msg) {
        return input ? SandboxAdminException.badRequest(msg) : SandboxAdminException.corrupted(msg);
    }
}
