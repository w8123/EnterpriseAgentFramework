package com.enterprise.ai.control.aiassist;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;

/**
 * Versioned Java SDK artifacts that can be consumed without a ReachAI source checkout.
 */
public final class ControlJavaSdkArtifactSupport {

    public static final String GROUP_ID = "com.enterprise.ai";
    public static final String VERSION = SdkReleaseCatalog.current("java").version();
    public static final String CAPABILITY_SDK = "reachai-capability-sdk";
    public static final String WORKFLOW_JVM = "reachai-workflow-jvm";
    public static final String SPRING_BOOT2_STARTER = "reachai-spring-boot2-starter";
    public static final String CLASS_PATH_DIR = "ai-assist/artifacts/java-sdk/";
    public static final String SKILL_INSTALLER_RELATIVE_PATH = "scripts/install-java-sdk.mjs";
    public static final String SOURCE_POLICY = "platform-artifact-download";
    public static final String INSTALL_WORKING_DIRECTORY =
            "business-backend-maven-module-or-reactor-root";

    private static final Map<String, String> NOTES = Map.of(
            CAPABILITY_SDK,
            "Download the JAR and standalone consumer POM from ReachAI, verify both SHA-256 values, then install them into the business system's Maven local repository.",
            WORKFLOW_JVM,
            "Optional embedded runner for read-only Java workflow steps. Requires JDK 17 or later and reachai-capability-sdk.",
            SPRING_BOOT2_STARTER,
            "Install after reachai-capability-sdk. The Starter keeps Java 8-compatible bytecode and supports Spring Boot 2.7+ and Spring Boot 3 auto-configuration; a Spring Boot 3 application must still use the Java version required by its Boot release. No ReachAI source checkout or shared repository is required.");

    private ControlJavaSdkArtifactSupport() {
    }

    public static List<ControlAiAssistProjectController.SdkArtifact> mavenArtifacts(
            String baseUrl) {
        return List.of(
                mavenArtifact(CAPABILITY_SDK, baseUrl),
                mavenArtifact(SPRING_BOOT2_STARTER, baseUrl));
    }

    static ControlAiAssistProjectController.SdkArtifact mavenArtifact(
            String artifactId,
            String baseUrl) {
        String jarUrl = artifactUrl(baseUrl, artifactId, "jar");
        String pomUrl = artifactUrl(baseUrl, artifactId, "pom");
        String jarSha256 = integritySha256(artifactId, "jar");
        String pomSha256 = integritySha256(artifactId, "pom");
        String installCommand = installCommand(
                artifactId,
                jarUrl,
                jarSha256,
                pomUrl,
                pomSha256);
        return new ControlAiAssistProjectController.SdkArtifact(
                "maven",
                "java",
                GROUP_ID + ":" + artifactId + ":" + VERSION,
                GROUP_ID,
                artifactId,
                null,
                VERSION,
                SOURCE_POLICY,
                List.of(),
                installCommand,
                NOTES.get(artifactId),
                "maven-jar",
                jarUrl,
                jarSha256,
                installCommand,
                "fail-closed",
                List.of(
                        artifactId + "-" + VERSION + ".jar",
                        artifactId + "-" + VERSION + ".pom"),
                null,
                INSTALL_WORKING_DIRECTORY,
                installCommand,
                pomUrl,
                pomSha256);
    }

    private static String installCommand(
            String artifactId,
            String jarUrl,
            String jarSha256,
            String pomUrl,
            String pomSha256) {
        requireShellSafeUrl(jarUrl);
        requireShellSafeUrl(pomUrl);
        return "node "
                + "\"{skillExtractDir}/reachai-onboarding/"
                + SKILL_INSTALLER_RELATIVE_PATH
                + "\" --group-id \"" + GROUP_ID
                + "\" --artifact-id \"" + artifactId
                + "\" --version \"" + VERSION
                + "\" --jar-url \"" + jarUrl
                + "\" --jar-sha256 \"" + nullToEmpty(jarSha256)
                + "\" --pom-url \"" + pomUrl
                + "\" --pom-sha256 \"" + nullToEmpty(pomSha256) + "\"";
    }

    // This value is copied into a shell command, not just used as an HTTP URL.
    private static void requireShellSafeUrl(String value) {
        try {
            // Creation snapshots use a relative placeholder and are hydrated with the request origin on read.
            if (value != null && value.startsWith("/") && !value.startsWith("//")
                    && value.matches("/[A-Za-z0-9/._~\\-]+")) {
                return;
            }
            URI uri = URI.create(value);
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null
                    || uri.getFragment() != null || !value.matches("[A-Za-z0-9:/._~\\-\\[\\]]+")) {
                throw new IllegalArgumentException("Unsafe Java SDK artifact URL");
            }
        } catch (NullPointerException exception) {
            throw new IllegalArgumentException("Unsafe Java SDK artifact URL", exception);
        }
    }

    public static String artifactUrl(
            String baseUrl,
            String artifactId,
            String extension) {
        String root = StringUtils.hasText(baseUrl)
                ? baseUrl.replaceAll("/+$", "")
                : "";
        return root + "/api/ai-assist/artifacts/java-sdk/"
                + artifactId + "/" + VERSION + "." + extension;
    }

    public static String integritySha256(String artifactId, String extension) {
        if (!isKnownArtifact(artifactId) || !isKnownExtension(extension)) {
            return null;
        }
        try {
            String name = fileName(artifactId, VERSION, extension);
            var release = SdkReleaseCatalog.current("java");
            return verified(release, name) == null ? null : release.sha256().get(name);
        } catch (IOException ex) {
            return null;
        }
    }

    private static byte[] verified(SdkReleaseCatalog.Release release, String name) throws IOException {
        String expected = release.sha256().get(name);
        if (expected == null) return null;
        var artifact = new ClassPathResource(CLASS_PATH_DIR + name);
        var digest = new ClassPathResource(CLASS_PATH_DIR + name + ".sha256");
        if (!artifact.exists() || !digest.exists()) return null;
        try (var data = artifact.getInputStream(); var hash = digest.getInputStream()) {
            if (!expected.equals(new String(hash.readAllBytes(), StandardCharsets.US_ASCII).trim())) return null;
            byte[] bytes = data.readAllBytes();
            return SdkReleaseCatalog.matches(release, name, bytes) ? bytes : null;
        }
    }

    public static ResponseEntity<byte[]> artifactResponse(String artifactId, String version, String extension)
            throws IOException {
        return response(artifactId, version, extension, false);
    }

    public static ResponseEntity<byte[]> sha256Response(String artifactId, String version, String extension)
            throws IOException {
        return response(artifactId, version, extension, true);
    }

    private static ResponseEntity<byte[]> response(String artifactId, String version, String extension, boolean hash)
            throws IOException {
        if (!isSafePathSegment(artifactId) || !isSafePathSegment(version) || !isSafePathSegment(extension)) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
        }
        var releases = SdkReleaseCatalog.history("java", version);
        if (!isKnownArtifact(artifactId) || releases.isEmpty() || !isKnownExtension(extension)) {
            return ResponseEntity.notFound().build();
        }
        String name = fileName(artifactId, version, extension);
        var release = releases.get(0);
        byte[] body = verified(release, name);
        if (body == null) return ResponseEntity.notFound().build();
        if (hash) {
            byte[] digest = (release.sha256().get(name) + "\n").getBytes(StandardCharsets.US_ASCII);
            return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).contentLength(digest.length).body(digest);
        }
        MediaType type = "jar".equals(extension)
                ? MediaType.parseMediaType("application/java-archive") : MediaType.APPLICATION_XML;
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(name, StandardCharsets.UTF_8).build().toString())
                .contentType(type).contentLength(body.length).body(body);
    }

    private static boolean isKnownArtifact(String artifactId) {
        return WORKFLOW_JVM.equals(artifactId) || CAPABILITY_SDK.equals(artifactId)
                || SPRING_BOOT2_STARTER.equals(artifactId);
    }

    private static boolean isKnownExtension(String extension) {
        return "jar".equals(extension) || "pom".equals(extension);
    }

    private static boolean isSafePathSegment(String value) {
        return StringUtils.hasText(value) && value.matches("^[A-Za-z0-9._-]+$");
    }

    private static String fileName(String artifactId, String version, String extension) {
        return artifactId + "-" + version + "." + extension;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
