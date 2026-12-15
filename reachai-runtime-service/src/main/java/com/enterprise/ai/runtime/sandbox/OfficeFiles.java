package com.enterprise.ai.runtime.sandbox;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class OfficeFiles {

    static final int MAX_NAME_LENGTH = 120;
    static final int MAX_FILES_PER_DIRECTION = 8;
    static final int MAX_SINGLE_FILE_BYTES = 4 * 1024 * 1024;
    static final int MAX_COMBINED_BYTES = 8 * 1024 * 1024;
    private static final int MAX_BASE64_LENGTH = ((MAX_SINGLE_FILE_BYTES + 2) / 3) * 4;

    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(
            "xlsx", "docx", "pptx", "csv", "txt", "json", "png", "pdf");

    private static final Set<String> WINDOWS_RESERVED_NAMES = Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    private OfficeFiles() {
    }

    public static void validate(
            List<SkillSandboxExecutor.WorkspaceFile> files,
            List<SkillSandboxExecutor.WorkspaceFile> work) {
        if (files == null || work == null) {
            throw new IllegalArgumentException("Workspace file lists must not be null");
        }
        if (files.size() + work.size() > MAX_FILES_PER_DIRECTION) {
            throw new IllegalArgumentException("Workspace exceeds maximum file count of " + MAX_FILES_PER_DIRECTION);
        }
        long combinedBytes = validateGroup(files, true, 0L);
        validateGroup(work, false, combinedBytes);
    }

    public static SkillSandboxExecutor.WorkspaceFile upload(String name, String base64) {
        validateName(name, true);
        byte[] decoded = decodeBase64(name, base64);
        String canonicalBase64 = Base64.getEncoder().encodeToString(decoded);
        String digestHex = sha256Hex(decoded);
        return new SkillSandboxExecutor.WorkspaceFile(name, canonicalBase64, digestHex);
    }

    private static long validateGroup(
            List<SkillSandboxExecutor.WorkspaceFile> group,
            boolean requireAllowedExtension,
            long runningBytes) {
        Set<String> seenNames = new HashSet<>();
        long totalBytes = runningBytes;
        for (SkillSandboxExecutor.WorkspaceFile file : group) {
            if (file == null) {
                throw new IllegalArgumentException("Workspace file entry must not be null");
            }
            String name = file.name();
            validateName(name, requireAllowedExtension);
            String lowerName = name.toLowerCase(Locale.ROOT);
            if (!seenNames.add(lowerName)) {
                throw new IllegalArgumentException("Duplicate filename: " + name);
            }
            byte[] decoded = decodeBase64(name, file.contentBase64());
            String expectedSha256 = sha256Hex(decoded);
            if (file.sha256() == null || !expectedSha256.equals(file.sha256())) {
                throw new IllegalArgumentException("Invalid SHA-256 for file: " + name);
            }
            totalBytes += decoded.length;
            if (totalBytes > MAX_COMBINED_BYTES) {
                throw new IllegalArgumentException("Workspace exceeds combined size limit");
            }
        }
        return totalBytes;
    }

    private static void validateName(String name, boolean requireAllowedExtension) {
        if (name == null || name.isEmpty() || name.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("Invalid filename length");
        }
        if (!java.text.Normalizer.isNormalized(name, java.text.Normalizer.Form.NFC) || name.startsWith(".") || name.endsWith(".")) {
            throw new IllegalArgumentException("Filename must not start or end with a dot: " + name);
        }
        if (Character.isWhitespace(name.charAt(0)) || Character.isWhitespace(name.charAt(name.length() - 1))) {
            throw new IllegalArgumentException("Filename must not have leading or trailing whitespace");
        }
        int index = 0;
        while (index < name.length()) {
            int codePoint = name.codePointAt(index);
            if (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE) {
                throw new IllegalArgumentException("Filename contains unpaired surrogate");
            }
            if (codePoint <= 0x1F || codePoint == 0x7F || Character.isISOControl(codePoint)) {
                throw new IllegalArgumentException("Filename contains control character");
            }
            if (isForbiddenCharacter(codePoint)) {
                throw new IllegalArgumentException("Filename contains forbidden character: " + name);
            }
            index += Character.charCount(codePoint);
        }
        int firstDot = name.indexOf('.');
        String stem = (firstDot >= 0 ? name.substring(0, firstDot) : name)
                .stripTrailing()
                .toUpperCase(Locale.ROOT);
        if (WINDOWS_RESERVED_NAMES.contains(stem)) {
            throw new IllegalArgumentException("Filename uses reserved device name: " + name);
        }
        if (requireAllowedExtension) {
            int lastDot = name.lastIndexOf('.');
            if (lastDot <= 0 || lastDot == name.length() - 1) {
                throw new IllegalArgumentException("Missing file extension: " + name);
            }
            String extension = name.substring(lastDot + 1).toLowerCase(Locale.ROOT);
            if (!ALLOWED_EXTENSIONS.contains(extension)) {
                throw new IllegalArgumentException("Unsupported file extension: " + name);
            }
        }
    }

    private static boolean isForbiddenCharacter(int codePoint) {
        return codePoint == '/'
                || codePoint == '\\'
                || codePoint == ':'
                || codePoint == '*'
                || codePoint == '?'
                || codePoint == '"'
                || codePoint == '<'
                || codePoint == '>'
                || codePoint == '|'
                || codePoint == '~';
    }

    private static byte[] decodeBase64(String name, String base64) {
        if (base64 == null) {
            throw new IllegalArgumentException("Missing contentBase64 for file: " + name);
        }
        if (base64.length() > MAX_BASE64_LENGTH) {
            throw new IllegalArgumentException("File exceeds maximum size: " + name);
        }
        byte[] decoded = Base64.getDecoder().decode(base64);
        if (decoded.length > MAX_SINGLE_FILE_BYTES) {
            throw new IllegalArgumentException("File exceeds maximum size: " + name);
        }
        if (!Base64.getEncoder().encodeToString(decoded).equals(base64)) {
            throw new IllegalArgumentException("Non-canonical base64");
        }
        return decoded;
    }

    private static String sha256Hex(byte[] content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", exception);
        }
    }
}
