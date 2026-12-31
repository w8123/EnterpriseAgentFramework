package com.enterprise.ai.control.agentskill;

import com.enterprise.ai.control.agentskill.AgentSkillContracts.AuthorSkillCommand;
import com.enterprise.ai.control.agentskill.AgentSkillContracts.EditFileCommand;
import com.enterprise.ai.control.agentskill.AgentSkillContracts.ImportCommand;
import com.enterprise.ai.control.agentskill.AgentSkillContracts.ImportResult;
import com.enterprise.ai.control.agentskill.AgentSkillContracts.ReviewCommand;
import com.enterprise.ai.control.agentskill.AgentSkillContracts.SkillDetail;
import com.enterprise.ai.control.agentskill.AgentSkillContracts.SkillSummary;
import com.enterprise.ai.control.agentskill.AgentSkillContracts.VersionView;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Supports creating Skills online and authoring immutable new versions by editing or adding text files
 * inside an existing Skill package, while preserving built-in read-only protection and review/publish rules.
 */
@Service
public class AgentSkillAuthoringService {

    private static final Pattern SEMVER = Pattern.compile("^(\\d+)\\.(\\d+)\\.(\\d+)$");
    private static final Pattern FRONTMATTER_NAME = Pattern.compile("(?m)^name\\s*:\\s*(.+)$");
    private static final LocalDateTime FIXED_ZIP_TIME = LocalDateTime.of(1980, 1, 1, 0, 0);

    private final AgentSkillCatalogService catalogService;
    private final AgentSkillAccessPolicy accessPolicy;
    private final AgentSkillPackageInspector packageInspector;

    public AgentSkillAuthoringService(AgentSkillCatalogService catalogService,
                                      AgentSkillAccessPolicy accessPolicy,
                                      AgentSkillPackageInspector packageInspector) {
        this.catalogService = catalogService;
        this.accessPolicy = accessPolicy;
        this.packageInspector = packageInspector;
    }

    @Transactional
    public ImportResult authorNewSkill(AuthorSkillCommand command, PlatformAuthenticatedSession actor) {
        if (command == null) {
            throw new AgentSkillException("SKILL_REQUEST_INVALID", HttpStatus.BAD_REQUEST, "请填写新建 Skill 信息");
        }
        String name = requiredStandardName(command.name());
        String displayName = requiredText(command.displayName(), 128, "显示名称");
        String description = command.description() == null ? "" : command.description().trim();
        if (description.length() > 1024) {
            throw new AgentSkillException("SKILL_REQUEST_INVALID", HttpStatus.BAD_REQUEST, "简介长度不能超过 1024 个字符");
        }
        String visibility = StringUtils.hasText(command.visibility())
                ? command.visibility().trim().toUpperCase(Locale.ROOT)
                : "PRIVATE";
        String projectCode = "PROJECT".equals(visibility) ? trimToNull(command.projectCode(), 128) : null;
        String publisher = resolvePublisher(command.publisher(), visibility, projectCode);
        String version = StringUtils.hasText(command.version()) ? command.version().trim() : "1.0.0";

        String effectiveDesc = StringUtils.hasText(description) ? description : displayName;
        String skillMd = ensureSkillFrontmatter(command.skillMd(), name, effectiveDesc);
        byte[] archive = packFiles(name, Map.of("SKILL.md", skillMd.getBytes(StandardCharsets.UTF_8)));

        ImportCommand input = new ImportCommand(
                publisher,
                version,
                displayName,
                visibility,
                "UPLOAD",
                "online-author:SKILL.md",
                command.operator(),
                command.ownerUserId(),
                projectCode);
        ImportResult imported = "INDEPENDENT".equals(visibility)
                ? catalogService.importIndependent(archive, input, actor, null, true)
                : catalogService.importPackage(archive, input);

        if (command.publishImmediately()
                && accessPolicy.canDirectPublish(actor, imported.skill(), imported.version().hasScripts())) {
            VersionView published = approveAndPublish(
                    imported.skill().id(),
                    imported.version().id(),
                    "在线创建无脚本 Skill，核验后自动发布。",
                    true,
                    command.operator());
            SkillDetail refreshed = catalogService.detail(imported.skill().id());
            return new ImportResult(refreshed.skill(), published, imported.created());
        }
        return imported;
    }

    @Transactional
    public ImportResult editVersionFile(Long skillId,
                                        Long baseVersionId,
                                        EditFileCommand command,
                                        PlatformAuthenticatedSession actor) {
        if (command == null) {
            throw new AgentSkillException("SKILL_REQUEST_INVALID", HttpStatus.BAD_REQUEST, "请提供待保存的文件内容");
        }
        SkillDetail detail = catalogService.detail(skillId);
        SkillSummary skill = detail.skill();
        accessPolicy.requireAuthorVersion(actor, skill);
        VersionView baseVersion = catalogService.version(skillId, baseVersionId);

        String targetPath = normalizeEditablePath(command.path());
        String rawContent = command.content() == null ? "" : command.content().replace("\r\n", "\n");
        if ("SKILL.md".equals(targetPath)) {
            String fallbackDesc = StringUtils.hasText(skill.description()) ? skill.description() : skill.displayName();
            rawContent = ensureSkillFrontmatter(rawContent, skill.name(), fallbackDesc);
        }
        byte[] newFileBytes = rawContent.getBytes(StandardCharsets.UTF_8);
        AgentSkillPackageInspector.PackageLimits limits = packageInspector.limits();
        long maxBytes = "SKILL.md".equals(targetPath) ? limits.maxInstructionBytes() : limits.maxSingleFileBytes();
        if (newFileBytes.length > maxBytes) {
            throw AgentSkillException.invalidPackage("文件内容超过单文件大小上限");
        }

        byte[] baseArchive = catalogService.packageBytes(skillId, baseVersion.id());
        Map<String, byte[]> files = extractNormalizedFiles(baseArchive);
        files.put(targetPath, newFileBytes);

        byte[] nextArchive = packFiles(skill.name(), files);
        String nextVersion = StringUtils.hasText(command.version())
                ? command.version().trim()
                : nextPatchVersion(detail.versions());
        String sourceRef = buildEditSourceRef(targetPath, command.releaseNote());

        ImportCommand input = new ImportCommand(
                skill.publisher(),
                nextVersion,
                skill.displayName(),
                skill.visibility(),
                "UPLOAD",
                sourceRef,
                command.operator(),
                skill.ownerUserId() != null ? skill.ownerUserId() : command.ownerUserId(),
                skill.projectCode());
        ImportResult imported = accessPolicy.independent(skill)
                ? catalogService.importIndependent(nextArchive, input, actor, skillId, true)
                : catalogService.importPackage(nextArchive, input);

        if (command.publishImmediately()
                && accessPolicy.canDirectPublish(actor, imported.skill(), imported.version().hasScripts())) {
            String reviewComment = StringUtils.hasText(command.releaseNote())
                    ? "在线编辑并发布：" + command.releaseNote().trim()
                    : "在线编辑 " + targetPath + " 并发布（无脚本变更）。";
            VersionView published = approveAndPublish(
                    skill.id(),
                    imported.version().id(),
                    reviewComment,
                    true,
                    command.operator());
            // Keep existing Chinese displayName/description if the user edited a companion file rather than description.
            SkillDetail refreshed = catalogService.detail(skill.id());
            return new ImportResult(refreshed.skill(), published, imported.created());
        }
        return imported;
    }

    @Transactional
    public VersionView approveAndPublish(Long skillId,
                                         Long versionId,
                                         String comment,
                                         boolean setDefault,
                                         String operator) {
        VersionView current = catalogService.version(skillId, versionId);
        if (AgentSkillCatalogService.STATUS_REVIEW_PENDING.equals(current.status())
                || AgentSkillCatalogService.STATUS_REJECTED.equals(current.status())) {
            String reviewNote = StringUtils.hasText(comment) ? comment.trim() : "审核通过并发布。";
            current = catalogService.review(skillId, versionId,
                    new ReviewCommand("APPROVE", reviewNote, null, operator));
        }
        if (AgentSkillCatalogService.STATUS_APPROVED.equals(current.status())) {
            current = catalogService.publish(skillId, versionId, operator);
        }
        if (!AgentSkillCatalogService.STATUS_PUBLISHED.equals(current.status())) {
            throw AgentSkillException.invalidState("当前版本状态不允许直接发布：" + current.status());
        }
        if (setDefault) {
            current = catalogService.setDefault(skillId, versionId, operator);
        }
        return current;
    }

    static String ensureSkillFrontmatter(String rawMarkdown, String standardName, String fallbackDescription) {
        String content = rawMarkdown == null ? "" : rawMarkdown.replace("\r\n", "\n");
        String trimmedStart = content.stripLeading();
        if (trimmedStart.startsWith("---\n")) {
            int closing = trimmedStart.indexOf("\n---", 4);
            if (closing > 0) {
                String fm = trimmedStart.substring(4, closing);
                Matcher nameMatcher = FRONTMATTER_NAME.matcher(fm);
                if (nameMatcher.find()) {
                    return trimmedStart;
                }
            }
        }
        String safeDesc = yamlQuoted(StringUtils.hasText(fallbackDescription) ? fallbackDescription : standardName);
        String body = trimmedStart.isEmpty() ? "# " + standardName + "\n" : trimmedStart;
        return "---\nname: " + standardName + "\ndescription: " + safeDesc + "\n---\n\n" + body;
    }

    static String nextPatchVersion(List<VersionView> versions) {
        int[] best = null;
        Set<String> existing = new java.util.HashSet<>();
        if (versions != null) {
            for (VersionView item : versions) {
                if (item == null || !StringUtils.hasText(item.version())) continue;
                existing.add(item.version().trim());
                Matcher matcher = SEMVER.matcher(item.version().trim());
                if (!matcher.matches()) continue;
                int[] parts = {
                        Integer.parseInt(matcher.group(1)),
                        Integer.parseInt(matcher.group(2)),
                        Integer.parseInt(matcher.group(3))
                };
                if (best == null || java.util.Arrays.compare(parts, best) > 0) {
                    best = parts;
                }
            }
        }
        if (best == null) {
            String candidate = "1.0.1";
            int suffix = 2;
            while (existing.contains(candidate)) {
                candidate = "1.0." + suffix++;
            }
            return candidate;
        }
        int patch = best[2] + 1;
        String candidate = best[0] + "." + best[1] + "." + patch;
        while (existing.contains(candidate)) {
            patch += 1;
            candidate = best[0] + "." + best[1] + "." + patch;
        }
        return candidate;
    }

    static String normalizeEditablePath(String rawPath) {
        if (!StringUtils.hasText(rawPath)) {
            throw new AgentSkillException("SKILL_REQUEST_INVALID", HttpStatus.BAD_REQUEST, "文件路径不能为空");
        }
        String normalized = rawPath.trim().replace('\\', '/');
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        if (normalized.isEmpty() || normalized.endsWith("/") || normalized.length() > 240) {
            throw new AgentSkillException("SKILL_REQUEST_INVALID", HttpStatus.BAD_REQUEST, "文件路径格式不合法");
        }
        String[] segments = normalized.split("/");
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)
                    || ".git".equalsIgnoreCase(segment) || "__MACOSX".equalsIgnoreCase(segment)) {
                throw new AgentSkillException("SKILL_REQUEST_INVALID", HttpStatus.BAD_REQUEST,
                        "不允许使用的文件路径：" + normalized);
            }
        }
        if ("skill.md".equalsIgnoreCase(normalized)) {
            return "SKILL.md";
        }
        return normalized;
    }

    private Map<String, byte[]> extractNormalizedFiles(byte[] archive) {
        Map<String, byte[]> rawEntries = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                String path = entry.getName().replace('\\', '/');
                while (path.startsWith("/")) {
                    path = path.substring(1);
                }
                if (path.isEmpty() || path.startsWith("__MACOSX/")) {
                    continue;
                }
                rawEntries.put(path, zip.readAllBytes());
            }
        } catch (IOException ex) {
            throw AgentSkillException.invalidPackage("无法读取原有 Skill 包内容");
        }
        String commonPrefix = detectSingleTopFolder(rawEntries);
        Map<String, byte[]> normalized = new TreeMap<>();
        for (Map.Entry<String, byte[]> entry : rawEntries.entrySet()) {
            String key = commonPrefix != null ? entry.getKey().substring(commonPrefix.length()) : entry.getKey();
            if (StringUtils.hasText(key)) {
                normalized.put(key, entry.getValue());
            }
        }
        return normalized;
    }

    private static String detectSingleTopFolder(Map<String, byte[]> entries) {
        if (entries.isEmpty()) {
            return null;
        }
        String firstPrefix = null;
        for (String path : entries.keySet()) {
            int slash = path.indexOf('/');
            if (slash <= 0) {
                return null;
            }
            String prefix = path.substring(0, slash + 1);
            if (firstPrefix == null) {
                firstPrefix = prefix;
            } else if (!firstPrefix.equals(prefix)) {
                return null;
            }
        }
        return firstPrefix;
    }

    private static byte[] packFiles(String rootFolder, Map<String, byte[]> files) {
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            Map<String, byte[]> ordered = new TreeMap<>(files);
            try (ZipOutputStream zip = new ZipOutputStream(output, StandardCharsets.UTF_8)) {
                for (Map.Entry<String, byte[]> entry : ordered.entrySet()) {
                    ZipEntry zipEntry = new ZipEntry(rootFolder + "/" + entry.getKey());
                    zipEntry.setTimeLocal(FIXED_ZIP_TIME);
                    zip.putNextEntry(zipEntry);
                    zip.write(entry.getValue());
                    zip.closeEntry();
                }
            }
            return output.toByteArray();
        } catch (IOException ex) {
            throw AgentSkillException.artifactFailure("Skill 打包失败", ex);
        }
    }

    private static String requiredStandardName(String value) {
        String trimmed = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty() || trimmed.length() > 64 || !AgentSkillPackageInspector.STANDARD_NAME.matcher(trimmed).matches()) {
            throw new AgentSkillException("SKILL_REQUEST_INVALID", HttpStatus.BAD_REQUEST,
                    "Skill 标识只能包含小写字母、数字和单个连字符，且不超过 64 位");
        }
        return trimmed;
    }

    private static String requiredText(String value, int maxLength, String label) {
        String trimmed = trimToNull(value, maxLength);
        if (trimmed == null) {
            throw new AgentSkillException("SKILL_REQUEST_INVALID", HttpStatus.BAD_REQUEST, label + "不能为空");
        }
        return trimmed;
    }

    private static String trimToNull(String value, int maxLength) {
        if (!StringUtils.hasText(value)) return null;
        String trimmed = value.trim();
        if (trimmed.length() > maxLength) {
            throw new AgentSkillException("SKILL_REQUEST_INVALID", HttpStatus.BAD_REQUEST,
                    "内容长度不能超过 " + maxLength + " 个字符");
        }
        return trimmed;
    }

    private static String resolvePublisher(String requested, String visibility, String projectCode) {
        if (StringUtils.hasText(requested)) {
            return requested.trim().toLowerCase(Locale.ROOT);
        }
        if ("PROJECT".equals(visibility) && StringUtils.hasText(projectCode)) {
            String candidate = projectCode.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "-");
            if (!candidate.isEmpty() && !"reachai".equals(candidate) && Character.isLetterOrDigit(candidate.charAt(0))) {
                return candidate.length() > 64 ? candidate.substring(0, 64) : candidate;
            }
        }
        return "community";
    }

    private static String buildEditSourceRef(String targetPath, String releaseNote) {
        String base = "online-edit:" + targetPath;
        if (!StringUtils.hasText(releaseNote)) {
            return base;
        }
        String combined = base + " | " + releaseNote.trim().replaceAll("\\s+", " ");
        return combined.length() > 512 ? combined.substring(0, 512) : combined;
    }

    private static String yamlQuoted(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + "\"";
    }
}
