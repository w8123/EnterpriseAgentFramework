package com.enterprise.ai.runtime.sandbox;

import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.ChangeRecord;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.EnvironmentConfig;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.PolicyConfig;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.SandboxConfigSnapshot;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * Single-instance atomic file configuration store for Runtime sandbox policy, environments,
 * and bounded revision change history.
 *
 * <p>Supports legacy/unenabled deployments when no file exists yet, and fails closed with
 * {@link SandboxAdminException} if the persisted configuration file is corrupted, symlinked,
 * or unexpectedly removed after creation.</p>
 */
@Component
public class SandboxAdminConfigStore {

    public static final String CONFIG_FILE_NAME = "sandbox-admin-config.json";
    public static final int CURRENT_SCHEMA_VERSION = 1;
    public static final int MAX_CHANGES = 50;
    public static final int MAX_ENVIRONMENTS = 64;
    private static final int MAX_CONFIG_BYTES = 1_048_576;

    private static final Pattern ENV_ID_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,47}$");
    private static final Pattern WORKER_ID_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,31}$");
    private static final Pattern SKILL_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$");
    private static final Pattern COMPONENT_ID_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9._+-]{0,63}$");
    public static final Pattern OCI_IMAGE_PATTERN = Pattern.compile(
            "^(?=.{1,270}$)(?:[A-Za-z0-9][A-Za-z0-9.-]*:[1-9][0-9]{0,4}/)?"
                    + "[A-Za-z0-9][A-Za-z0-9._/-]{0,190}(:[A-Za-z0-9._-]{1,64}|@sha256:[0-9a-fA-F]{64})?$");

    private final SkillSandboxProperties baseProperties;
    private final ObjectMapper objectMapper;
    private final ObjectReader documentReader;
    private final Clock clock;
    private final Path adminDirectory;
    private final Path configFile;
    private final boolean directoryPathInvalid;

    private final Object lock = new Object();
    private SandboxConfigSnapshot cachedSnapshot;
    private long cachedLastModifiedNanos = -1L;
    private long cachedSize = -1L;
    private boolean everPersisted;

    @Autowired
    public SandboxAdminConfigStore(SkillSandboxProperties baseProperties,
                                   SkillSandboxAdminProperties adminProperties,
                                   ObjectMapper objectMapper) {
        this(baseProperties,
                adminProperties == null ? null : adminProperties.getAdminDirectory(),
                objectMapper,
                Clock.systemUTC());
    }

    public SandboxAdminConfigStore(SkillSandboxProperties baseProperties,
                                   String rawAdminDirectory,
                                   ObjectMapper objectMapper,
                                   Clock clock) {
        this.baseProperties = Objects.requireNonNull(baseProperties, "baseProperties");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper").copy();
        this.documentReader = this.objectMapper.readerFor(PersistedDocument.class)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.clock = Objects.requireNonNull(clock, "clock");

        Path resolvedDir = null;
        boolean invalidPath = false;
        if (StringUtils.hasText(rawAdminDirectory)) {
            try {
                resolvedDir = Path.of(rawAdminDirectory.trim()).toAbsolutePath().normalize();
            } catch (InvalidPathException ex) {
                invalidPath = true;
            }
        }
        this.directoryPathInvalid = invalidPath;
        this.adminDirectory = resolvedDir;
        this.configFile = resolvedDir == null ? null : resolvedDir.resolve(CONFIG_FILE_NAME);
    }

    public Clock clock() {
        return clock;
    }

    public Path configFile() {
        return configFile;
    }

    /**
     * Returns the latest validated immutable configuration snapshot, or throws
     * {@link SandboxAdminException} ({@code SANDBOX_CONFIG_CORRUPTED}) if the persisted file is corrupted.
     */
    public SandboxConfigSnapshot currentSnapshot() {
        if (directoryPathInvalid) {
            throw SandboxAdminException.corrupted("沙箱持久配置目录路径非法，拒绝执行");
        }
        synchronized (lock) {
            return loadOrRefreshLocked();
        }
    }

    /**
     * Atomically applies a validated revision-checked mutation and persists the resulting document.
     */
    public SandboxConfigSnapshot mutate(int expectedRevision, UnaryOperator<SandboxConfigSnapshot> mutator) {
        if (directoryPathInvalid) {
            throw SandboxAdminException.corrupted("沙箱持久配置目录路径非法，拒绝执行");
        }
        if (configFile == null || adminDirectory == null) {
            throw SandboxAdminException.unavailable("未配置沙箱持久目录，无法保存沙箱配置变更");
        }
        synchronized (lock) {
            SandboxConfigSnapshot current = loadOrRefreshLocked();
            if (expectedRevision != current.revision()) {
                throw SandboxAdminException.conflict("沙箱配置版本已变更，请刷新后重试");
            }
            SandboxConfigSnapshot candidate = Objects.requireNonNull(mutator.apply(current), "nextSnapshot");
            List<ChangeRecord> boundedChanges = candidate.changes().size() <= MAX_CHANGES
                    ? candidate.changes()
                    : candidate.changes().subList(0, MAX_CHANGES);
            PersistedDocument document = new PersistedDocument(
                    CURRENT_SCHEMA_VERSION,
                    candidate.revision(),
                    candidate.policy(),
                    orderEnvironments(candidate.environments()),
                    boundedChanges);
            SandboxConfigSnapshot validated = validateDocument(document, true);
            writeAtomicallyLocked(document);
            BasicFileAttributes attrs = readRegularAttributesOrCorrupted(configFile);
            this.cachedSnapshot = validated;
            this.cachedLastModifiedNanos = toNanos(attrs);
            this.cachedSize = attrs.size();
            this.everPersisted = true;
            return validated;
        }
    }

    private SandboxConfigSnapshot loadOrRefreshLocked() {
        if (configFile == null) {
            if (cachedSnapshot == null) {
                cachedSnapshot = buildDefaultSnapshot();
            }
            return cachedSnapshot;
        }
        if (Files.exists(adminDirectory, LinkOption.NOFOLLOW_LINKS)
                && !Files.isDirectory(adminDirectory, LinkOption.NOFOLLOW_LINKS)) {
            throw SandboxAdminException.corrupted("沙箱持久配置路径不是目录，拒绝执行");
        }
        if (Files.notExists(configFile, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(configFile)) {
                throw SandboxAdminException.corrupted("沙箱持久配置文件检测到非法符号链接，拒绝执行");
            }
            if (everPersisted) {
                throw SandboxAdminException.corrupted("沙箱持久配置文件异常丢失，拒绝执行");
            }
            if (cachedSnapshot == null || cachedSnapshot.persistedOnDisk()) {
                cachedSnapshot = buildDefaultSnapshot();
                cachedLastModifiedNanos = -1L;
                cachedSize = -1L;
            }
            return cachedSnapshot;
        }

        BasicFileAttributes attrs = readRegularAttributesOrCorrupted(configFile);
        long mtimeNanos = toNanos(attrs);
        long size = attrs.size();
        if (cachedSnapshot != null
                && cachedSnapshot.persistedOnDisk()
                && cachedLastModifiedNanos == mtimeNanos
                && cachedSize == size) {
            return cachedSnapshot;
        }

        byte[] bytes = readBoundedBytesOrCorrupted(configFile, size);
        PersistedDocument doc;
        try {
            doc = documentReader.readValue(bytes);
        } catch (IOException ex) {
            throw SandboxAdminException.corrupted("沙箱持久配置文件损坏，JSON 解析失败，拒绝执行", ex);
        }
        SandboxConfigSnapshot validated = validateDocument(doc, true);
        this.cachedSnapshot = validated;
        this.cachedLastModifiedNanos = mtimeNanos;
        this.cachedSize = size;
        this.everPersisted = true;
        return validated;
    }

    private SandboxConfigSnapshot buildDefaultSnapshot() {
        int defaultCalls = Math.max(1, Math.min(50, baseProperties.maxCallsPerTurn()));
        PolicyConfig defaultPolicy = new PolicyConfig(2, true, 15, defaultCalls);

        int defaultTimeoutSec = Math.max(1, Math.min(300, baseProperties.defaultTimeoutMs() / 1000));
        int defaultOutKb = Math.max(1, Math.min(4096, baseProperties.maxOutputBytes() / 1024));
        List<String> defaultLangs = SandboxAdminModels.CANONICAL_LANGUAGES.stream()
                .filter(baseProperties::allowsRuntime)
                .toList();
        if (defaultLangs.isEmpty()) {
            throw SandboxAdminException.corrupted("部署未允许任何沙箱脚本语言");
        }

        EnvironmentConfig defaultEnv = new EnvironmentConfig(
                SandboxAdminModels.DEFAULT_ENV_ID,
                "默认沙箱环境",
                SandboxAdminModels.DEFAULT_WORKER_ID,
                1,
                4,
                defaultTimeoutSec,
                defaultOutKb,
                defaultLangs,
                List.of(),
                List.of());
        return new SandboxConfigSnapshot(1, defaultPolicy, List.of(defaultEnv), List.of(), false);
    }

    private static SandboxConfigSnapshot validateDocument(PersistedDocument doc, boolean persistedOnDisk) {
        if (doc == null || doc.schemaVersion() == null || doc.schemaVersion() != CURRENT_SCHEMA_VERSION) {
            throw SandboxAdminException.corrupted("沙箱持久配置文件版本头损坏或不受支持，拒绝执行");
        }
        if (doc.revision() == null || doc.revision() < 1) {
            throw SandboxAdminException.corrupted("沙箱持久配置文件 revision 非法，拒绝执行");
        }
        PolicyConfig policy = doc.policy();
        if (policy == null
                || policy.limit() < 1 || policy.limit() > 64
                || policy.waitSeconds() < 0 || policy.waitSeconds() > 300
                || (policy.queue() && policy.waitSeconds() < 1)
                || policy.calls() < 1 || policy.calls() > 50) {
            throw SandboxAdminException.corrupted("沙箱持久配置文件并发策略字段损坏，拒绝执行");
        }
        if (doc.environments() == null || doc.environments().isEmpty() || doc.environments().size() > MAX_ENVIRONMENTS) {
            throw SandboxAdminException.corrupted("沙箱持久配置文件环境列表损坏，拒绝执行");
        }

        List<EnvironmentConfig> normalizedEnvs = new ArrayList<>(doc.environments().size());
        Set<String> seenIds = new HashSet<>();
        Set<String> seenNamesLower = new HashSet<>();
        Set<String> seenSkillsLower = new HashSet<>();
        boolean hasDefault = false;

        for (EnvironmentConfig env : doc.environments()) {
            if (env == null || !StringUtils.hasText(env.id()) || !StringUtils.hasText(env.name())
                    || !StringUtils.hasText(env.worker())) {
                throw SandboxAdminException.corrupted("沙箱持久配置文件存在缺失必填项的环境记录，拒绝执行");
            }
            String id = env.id().trim();
            String name = env.name().trim();
            String worker = env.worker().trim();
            if (!ENV_ID_PATTERN.matcher(id).matches()
                    || name.length() > 64 || hasControlChars(name)
                    || !WORKER_ID_PATTERN.matcher(worker).matches()
                    || env.version() < 1
                    || env.max() < 1 || env.max() > 128
                    || env.timeout() < 1 || env.timeout() > 300
                    || env.out() < 1 || env.out() > 4096
                    || env.lang() == null || env.lang().isEmpty()) {
                throw SandboxAdminException.corrupted("沙箱持久配置文件环境参数越界或格式损坏，拒绝执行");
            }
            if (!seenIds.add(id) || !seenNamesLower.add(name.toLowerCase(Locale.ROOT))) {
                throw SandboxAdminException.corrupted("沙箱持久配置文件存在重复环境标识或名称，拒绝执行");
            }

            List<String> langs = new ArrayList<>();
            for (String rawLang : env.lang()) {
                if (!StringUtils.hasText(rawLang)) {
                    throw SandboxAdminException.corrupted("沙箱持久配置文件存在空白语言项，拒绝执行");
                }
                String lower = rawLang.trim().toLowerCase(Locale.ROOT);
                if (!SandboxAdminModels.CANONICAL_LANGUAGES.contains(lower)) {
                    throw SandboxAdminException.corrupted("沙箱持久配置文件包含非法脚本语言：" + lower);
                }
                if (!langs.contains(lower)) {
                    langs.add(lower);
                }
            }

            List<String> skills = new ArrayList<>();
            for (String rawSkill : env.skills()) {
                if (!StringUtils.hasText(rawSkill) || !SKILL_ID_PATTERN.matcher(rawSkill.trim()).matches()) {
                    throw SandboxAdminException.corrupted("沙箱持久配置文件包含非法 Skill 绑定项，拒绝执行");
                }
                String trimmedSkill = rawSkill.trim();
                String lowerSkill = trimmedSkill.toLowerCase(Locale.ROOT);
                if (!seenSkillsLower.add(lowerSkill)) {
                    throw SandboxAdminException.corrupted("沙箱持久配置文件存在重复绑定的 Skill，拒绝执行");
                }
                skills.add(trimmedSkill);
            }

            List<String> required = new ArrayList<>();
            for (String rawComp : env.required()) {
                if (!StringUtils.hasText(rawComp)) {
                    throw SandboxAdminException.corrupted("沙箱持久配置文件包含空白组件标识，拒绝执行");
                }
                String lowerComp = rawComp.trim().toLowerCase(Locale.ROOT);
                if (!COMPONENT_ID_PATTERN.matcher(lowerComp).matches()) {
                    throw SandboxAdminException.corrupted("沙箱持久配置文件包含非法组件标识：" + lowerComp);
                }
                if (!required.contains(lowerComp)) {
                    required.add(lowerComp);
                }
            }

            String image = env.image() == null ? "" : env.image().trim();
            if (!image.isEmpty()) {
                if (hasControlChars(image)
                        || image.contains("://")
                        || image.contains("..")
                        || image.contains("//")
                        || !OCI_IMAGE_PATTERN.matcher(image).matches()) {
                    throw SandboxAdminException.corrupted("沙箱持久配置文件包含非法容器镜像标识，拒绝执行");
                }
            }

            String verifiedImage = env.verifiedImage() == null ? "" : env.verifiedImage().trim();
            if (!verifiedImage.isEmpty()) {
                if (hasControlChars(verifiedImage)
                        || verifiedImage.contains("://")
                        || verifiedImage.contains("..")
                        || verifiedImage.contains("//")
                        || !OCI_IMAGE_PATTERN.matcher(verifiedImage).matches()) {
                    throw SandboxAdminException.corrupted("沙箱持久配置文件包含非法已验证镜像标识，拒绝执行");
                }
            }

            List<String> verifiedComponents = new ArrayList<>();
            if (env.verifiedComponents() != null) {
                for (String rawVerifiedComp : env.verifiedComponents()) {
                    if (!StringUtils.hasText(rawVerifiedComp)) {
                        throw SandboxAdminException.corrupted("沙箱持久配置文件包含空白已验证组件标识，拒绝执行");
                    }
                    String lowerComp = rawVerifiedComp.trim().toLowerCase(Locale.ROOT);
                    if (!COMPONENT_ID_PATTERN.matcher(lowerComp).matches()) {
                        throw SandboxAdminException.corrupted("沙箱持久配置文件包含非法已验证组件标识：" + lowerComp);
                    }
                    if (!verifiedComponents.contains(lowerComp)) {
                        verifiedComponents.add(lowerComp);
                    }
                }
            }

            if (SandboxAdminModels.DEFAULT_ENV_ID.equals(id)) {
                hasDefault = true;
                if (!SandboxAdminModels.DEFAULT_WORKER_ID.equals(worker) || !skills.isEmpty() || !image.isEmpty()) {
                    throw SandboxAdminException.corrupted("沙箱持久配置文件默认环境约束损坏，拒绝执行");
                }
            }

            normalizedEnvs.add(new EnvironmentConfig(
                    id, name, worker, env.version(), env.max(), env.timeout(), env.out(),
                    langs, skills, required, image, verifiedImage, verifiedComponents));
        }

        if (!hasDefault) {
            throw SandboxAdminException.corrupted("沙箱持久配置文件缺少默认环境 default，拒绝执行");
        }

        if (doc.changes() == null || doc.changes().size() > MAX_CHANGES) {
            throw SandboxAdminException.corrupted("沙箱持久配置文件变更历史损坏，拒绝执行");
        }
        List<ChangeRecord> normalizedChanges = new ArrayList<>(doc.changes().size());
        for (int i = 0; i < doc.changes().size(); i++) {
            ChangeRecord record = doc.changes().get(i);
            if (record == null || record.at() <= 0L
                    || !StringUtils.hasText(record.actor())
                    || !StringUtils.hasText(record.message())
                    || hasControlChars(record.actor())
                    || hasControlChars(record.message())
                    || hasControlChars(record.actorName())
                    || (record.actorName() != null && record.actorName().length() > 64)) {
                throw SandboxAdminException.corrupted("沙箱持久配置文件变更记录项损坏，拒绝执行");
            }
            normalizedChanges.add(new ChangeRecord(
                    record.at(),
                    record.actor().trim(),
                    record.message().trim(),
                    record.actorName() == null ? "" : record.actorName().trim()));
        }

        return new SandboxConfigSnapshot(
                doc.revision(),
                policy,
                orderEnvironments(normalizedEnvs),
                normalizedChanges,
                persistedOnDisk);
    }

    private static List<EnvironmentConfig> orderEnvironments(List<EnvironmentConfig> environments) {
        List<EnvironmentConfig> ordered = new ArrayList<>(environments.size());
        for (EnvironmentConfig env : environments) {
            if (SandboxAdminModels.DEFAULT_ENV_ID.equals(env.id())) {
                ordered.add(env);
            }
        }
        for (EnvironmentConfig env : environments) {
            if (!SandboxAdminModels.DEFAULT_ENV_ID.equals(env.id())) {
                ordered.add(env);
            }
        }
        return List.copyOf(ordered);
    }

    private void writeAtomicallyLocked(PersistedDocument document) {
        Path tempFile = null;
        try {
            if (Files.isSymbolicLink(adminDirectory)) {
                throw SandboxAdminException.corrupted("沙箱持久配置目录为符号链接，拒绝写入");
            }
            Files.createDirectories(adminDirectory);
            if (Files.exists(configFile, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isRegularFile(configFile, LinkOption.NOFOLLOW_LINKS)) {
                throw SandboxAdminException.corrupted("沙箱持久配置目标文件非法，拒绝写入");
            }
            byte[] bytes = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(document);
            if (bytes.length > MAX_CONFIG_BYTES) {
                throw SandboxAdminException.badRequest("沙箱配置文件体积超过安全上限");
            }
            tempFile = Files.createTempFile(adminDirectory, "sandbox-admin-config-", ".tmp");
            try (FileChannel channel = FileChannel.open(
                    tempFile, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            try {
                Files.move(tempFile, configFile,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(tempFile, configFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (SandboxAdminException ex) {
            throw ex;
        } catch (IOException ex) {
            throw SandboxAdminException.unavailable("写入沙箱持久配置文件失败");
        } finally {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static BasicFileAttributes readRegularAttributesOrCorrupted(Path target) {
        try {
            BasicFileAttributes attrs = Files.readAttributes(
                    target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isRegularFile() || attrs.isSymbolicLink()) {
                throw SandboxAdminException.corrupted("沙箱持久配置文件不是普通文件，拒绝执行");
            }
            if (attrs.size() <= 0L || attrs.size() > MAX_CONFIG_BYTES) {
                throw SandboxAdminException.corrupted("沙箱持久配置文件大小损坏，拒绝执行");
            }
            return attrs;
        } catch (SandboxAdminException ex) {
            throw ex;
        } catch (IOException ex) {
            throw SandboxAdminException.corrupted("读取沙箱持久配置文件属性失败，拒绝执行", ex);
        }
    }

    private static byte[] readBoundedBytesOrCorrupted(Path target, long expectedSize) {
        try (InputStream stream = Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = stream.readNBytes(MAX_CONFIG_BYTES + 1);
            if (bytes.length == 0 || bytes.length > MAX_CONFIG_BYTES || (expectedSize > 0 && bytes.length != expectedSize)) {
                throw SandboxAdminException.corrupted("沙箱持久配置文件读取字节异常，拒绝执行");
            }
            return bytes;
        } catch (SandboxAdminException ex) {
            throw ex;
        } catch (IOException ex) {
            throw SandboxAdminException.corrupted("读取沙箱持久配置文件内容失败，拒绝执行", ex);
        }
    }

    private static long toNanos(BasicFileAttributes attrs) {
        var time = attrs.lastModifiedTime().toInstant();
        return time.getEpochSecond() * 1_000_000_000L + time.getNano();
    }

    static boolean hasControlChars(String value) {
        return value != null && value.chars().anyMatch(Character::isISOControl);
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record PersistedDocument(
            Integer schemaVersion,
            Integer revision,
            PolicyConfig policy,
            List<EnvironmentConfig> environments,
            List<ChangeRecord> changes) {
    }
}
