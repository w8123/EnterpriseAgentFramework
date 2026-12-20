package com.enterprise.ai.runtime.sandbox;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Configuration properties for executing {@code SANDBOX_REVIEWED} Agent Skill scripts
 * across disabled, lightweight Sidecar HTTP, or Alibaba OpenSandbox backends.
 */
@Component
public class SkillSandboxProperties {

    public static final String DEFAULT_OPENSANDBOX_IMAGE = "ghcr.io/w8123/reachai-sandbox-full:dev";

    private final String backend;
    private final String url;
    private final String sharedSecret;
    private final int defaultTimeoutMs;
    private final int maxTimeoutMs;
    private final int maxOutputBytes;
    private final int maxCallsPerTurn;
    private final Set<String> allowedRuntimes;
    @Value("${REACHAI_OPENSANDBOX_CA_FILE:}")
    private String openSandboxCaFile;

    private final String openSandboxUrl;
    private final String openSandboxApiKey;
    private final String openSandboxImage;
    private final int openSandboxTtlSeconds;
    private final String openSandboxCpu;
    private final String openSandboxMemory;
    private final String openSandboxNetworkDefaultAction;
    private final int openSandboxMaxConcurrency;
    private final boolean openSandboxDynamicCode;
    private final List<String> openSandboxAllowedImagePrefixes;

    public SkillSandboxProperties(
            String backend,
            String url,
            String sharedSecret,
            int defaultTimeoutMs,
            int maxTimeoutMs,
            int maxOutputBytes,
            int maxCallsPerTurn,
            String allowedRuntimes,
            String openSandboxUrl,
            String openSandboxApiKey,
            String openSandboxImage,
            int openSandboxTtlSeconds) {
        this(
                backend,
                url,
                sharedSecret,
                defaultTimeoutMs,
                maxTimeoutMs,
                maxOutputBytes,
                maxCallsPerTurn,
                allowedRuntimes,
                openSandboxUrl,
                openSandboxApiKey,
                openSandboxImage,
                openSandboxTtlSeconds,
                "1000m",
                "1024Mi",
                "deny",
                16,
                false,
                "");
    }

    @Autowired
    public SkillSandboxProperties(
            @Value("${reachai.runtime.skill-sandbox.backend:disabled}") String backend,
            @Value("${reachai.runtime.skill-sandbox.url:http://localhost:18608}") String url,
            @Value("${reachai.runtime.skill-sandbox.shared-secret:}") String sharedSecret,
            @Value("${reachai.runtime.skill-sandbox.default-timeout-ms:15000}") int defaultTimeoutMs,
            @Value("${reachai.runtime.skill-sandbox.max-timeout-ms:60000}") int maxTimeoutMs,
            @Value("${reachai.runtime.skill-sandbox.max-output-bytes:262144}") int maxOutputBytes,
            @Value("${reachai.runtime.skill-sandbox.max-calls-per-turn:6}") int maxCallsPerTurn,
            @Value("${reachai.runtime.skill-sandbox.allowed-runtimes:python,node,shell}") String allowedRuntimes,
            @Value("${reachai.runtime.skill-sandbox.opensandbox.url:}") String openSandboxUrl,
            @Value("${reachai.runtime.skill-sandbox.opensandbox.api-key:}") String openSandboxApiKey,
            @Value("${reachai.runtime.skill-sandbox.opensandbox.image:" + DEFAULT_OPENSANDBOX_IMAGE + "}") String openSandboxImage,
            @Value("${reachai.runtime.skill-sandbox.opensandbox.ttl-seconds:120}") int openSandboxTtlSeconds,
            @Value("${reachai.runtime.skill-sandbox.opensandbox.cpu:1000m}") String openSandboxCpu,
            @Value("${reachai.runtime.skill-sandbox.opensandbox.memory:1024Mi}") String openSandboxMemory,
            @Value("${reachai.runtime.skill-sandbox.opensandbox.network-default-action:deny}") String openSandboxNetworkDefaultAction,
            @Value("${reachai.runtime.skill-sandbox.opensandbox.max-concurrency:16}") int openSandboxMaxConcurrency,
            @Value("${reachai.runtime.skill-sandbox.opensandbox.dynamic-code:false}") boolean openSandboxDynamicCode,
            @Value("${reachai.runtime.skill-sandbox.opensandbox.allowed-image-prefixes:}") String openSandboxAllowedImagePrefixes) {
        this.backend = normalizeBackend(backend);
        this.url = trimTrailingSlash(url);
        this.sharedSecret = sharedSecret == null ? "" : sharedSecret.trim();
        this.maxTimeoutMs = bounded(maxTimeoutMs, 1_000, 300_000, 60_000);
        this.defaultTimeoutMs = bounded(defaultTimeoutMs, 100, this.maxTimeoutMs, Math.min(15_000, this.maxTimeoutMs));
        this.maxOutputBytes = bounded(maxOutputBytes, 4_096, 1_048_576, 262_144);
        this.maxCallsPerTurn = bounded(maxCallsPerTurn, 1, 20, 6);
        this.allowedRuntimes = parseRuntimes(allowedRuntimes);
        this.openSandboxUrl = trimTrailingSlash(StringUtils.hasText(openSandboxUrl) ? openSandboxUrl : url);
        this.openSandboxApiKey = openSandboxApiKey == null ? "" : openSandboxApiKey.trim();
        this.openSandboxImage = StringUtils.hasText(openSandboxImage) ? openSandboxImage.trim() : DEFAULT_OPENSANDBOX_IMAGE;
        this.openSandboxTtlSeconds = bounded(openSandboxTtlSeconds, 60, 3_600, 120);
        this.openSandboxCpu = StringUtils.hasText(openSandboxCpu) ? openSandboxCpu.trim() : "1000m";
        this.openSandboxMemory = StringUtils.hasText(openSandboxMemory) ? openSandboxMemory.trim() : "1024Mi";
        this.openSandboxNetworkDefaultAction = "allow".equalsIgnoreCase(
                openSandboxNetworkDefaultAction == null ? "" : openSandboxNetworkDefaultAction.trim())
                ? "allow"
                : "deny";
        this.openSandboxMaxConcurrency = bounded(openSandboxMaxConcurrency, 1, 256, 16);
        this.openSandboxDynamicCode = openSandboxDynamicCode;
        this.openSandboxAllowedImagePrefixes = parseAllowedImagePrefixes(
                openSandboxAllowedImagePrefixes, this.openSandboxImage);
    }

    public String backend() { return backend; }
    public String url() { return url; }
    public String sharedSecret() { return sharedSecret; }
    public int defaultTimeoutMs() { return defaultTimeoutMs; }
    public int maxTimeoutMs() { return maxTimeoutMs; }
    public int maxOutputBytes() { return maxOutputBytes; }
    public int maxCallsPerTurn() { return maxCallsPerTurn; }
    public Set<String> allowedRuntimes() { return allowedRuntimes; }
    String openSandboxCaFile() { return openSandboxCaFile; }
    public String openSandboxUrl() { return openSandboxUrl; }
    public String openSandboxApiKey() { return openSandboxApiKey; }
    public String openSandboxImage() { return openSandboxImage; }
    public int openSandboxTtlSeconds() { return openSandboxTtlSeconds; }
    public String openSandboxCpu() { return openSandboxCpu; }
    public String openSandboxMemory() { return openSandboxMemory; }
    public String openSandboxNetworkDefaultAction() { return openSandboxNetworkDefaultAction; }
    public int openSandboxMaxConcurrency() { return openSandboxMaxConcurrency; }
    public boolean openSandboxDynamicCode() { return openSandboxDynamicCode; }
    public List<String> openSandboxAllowedImagePrefixes() { return openSandboxAllowedImagePrefixes; }

    public boolean allowsRuntime(String runtime) {
        return StringUtils.hasText(runtime)
                && allowedRuntimes.contains(runtime.trim().toLowerCase(Locale.ROOT));
    }

    public boolean allowsOpenSandboxImage(String candidateImage) {
        if (!StringUtils.hasText(candidateImage)) {
            return false;
        }
        String trimmed = candidateImage.trim();
        if (trimmed.equals(openSandboxImage)) {
            return true;
        }
        for (String prefix : openSandboxAllowedImagePrefixes) {
            if (trimmed.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> parseAllowedImagePrefixes(String rawCsv, String baseImage) {
        Set<String> prefixes = new LinkedHashSet<>();
        if (StringUtils.hasText(rawCsv)) {
            for (String item : rawCsv.split(",")) {
                if (StringUtils.hasText(item)) {
                    prefixes.add(item.trim());
                }
            }
        }
        if (prefixes.isEmpty() && StringUtils.hasText(baseImage)) {
            String derived = deriveDefaultImagePrefix(baseImage.trim());
            if (StringUtils.hasText(derived)) {
                prefixes.add(derived);
            }
        }
        return List.copyOf(prefixes);
    }

    static String deriveDefaultImagePrefix(String image) {
        int digestIdx = image.indexOf('@');
        String withoutDigest = digestIdx > 0 ? image.substring(0, digestIdx) : image;
        int lastSlash = withoutDigest.lastIndexOf('/');
        int tagColon = withoutDigest.indexOf(':', Math.max(0, lastSlash));
        String repo = tagColon > 0 ? withoutDigest.substring(0, tagColon) : withoutDigest;
        for (String suffix : List.of("-full", "-office", "-lite")) {
            if (repo.endsWith(suffix) && repo.length() > suffix.length()) {
                return repo.substring(0, repo.length() - suffix.length());
            }
        }
        return repo;
    }

    private static String normalizeBackend(String raw) {
        if (!StringUtils.hasText(raw)) return "disabled";
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if ("http".equals(normalized) || "sidecar-http".equals(normalized)) {
            return "sidecar";
        }
        if ("disabled".equals(normalized) || "sidecar".equals(normalized) || "opensandbox".equals(normalized)) {
            return normalized;
        }
        throw new IllegalArgumentException(
                "Unsupported reachai.runtime.skill-sandbox.backend: " + raw + " (expected disabled, sidecar, or opensandbox)");
    }

    private static Set<String> parseRuntimes(String csv) {
        if (!StringUtils.hasText(csv)) return Set.of();
        return Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .map(value -> value.toLowerCase(Locale.ROOT))
                .filter(value -> Set.of("python", "node", "shell").contains(value))
                .collect(Collectors.toUnmodifiableSet());
    }

    private static String trimTrailingSlash(String value) {
        if (!StringUtils.hasText(value)) return "";
        String trimmed = value.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static int bounded(int value, int min, int max, int fallback) {
        if (value <= 0) return fallback;
        return Math.max(min, Math.min(max, value));
    }
}
