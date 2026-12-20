package com.enterprise.ai.control.aiassist;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;

/** Published coordinates are independent of the server build. Newest release first. */
final class SdkReleaseCatalog {
    private static final Map<String, List<Release>> PRODUCTS = load();

    private SdkReleaseCatalog() {}

    record Release(String version, int protocol, String runtime, String dependencies,
                   String notes, String upgrade, Map<String, String> requirements, Map<String, String> sha256) {
        Release {
            requirements = Collections.unmodifiableMap(new LinkedHashMap<>(requirements));
            sha256 = Collections.unmodifiableMap(new LinkedHashMap<>(sha256));
        }
    }

    private static Map<String, List<Release>> load() {
        try (var input = new ClassPathResource("ai-assist/sdk-releases.json").getInputStream()) {
            Map<String, List<Release>> products = new ObjectMapper().readValue(input, new TypeReference<>() {});
            if (!products.keySet().equals(Set.of("java", "csharp", "python", "node", "go", "php"))) {
                throw new IllegalStateException("Unexpected SDK product list");
            }
            products.replaceAll((language, releases) -> {
                if (releases.isEmpty() || !releases.get(0).version().matches("[0-9]+[.][0-9]+[.][0-9]+")) {
                    throw new IllegalStateException("Invalid SDK version for " + language);
                }
                return List.copyOf(releases);
            });
            return Map.copyOf(products);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load SDK release catalog", e);
        }
    }

    static Release current(String language) {
        return PRODUCTS.get(language).get(0);
    }

    // A stored onboarding snapshot must never acquire a newer package's installation advice.
    static List<Release> history(String language, String version) {
        if (language == null || version == null) return List.of();
        var releases = PRODUCTS.getOrDefault(language, List.of());
        for (int i = 0; i < releases.size(); i++) {
            if (releases.get(i).version().equals(version)) return releases.subList(i, releases.size());
        }
        return List.of();
    }

    static boolean matches(String language, String file, byte[] bytes) {
        return matches(current(language), file, bytes);
    }

    static boolean matches(Release release, String file, byte[] bytes) {
        if (bytes == null) return false;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return HexFormat.of().formatHex(digest).equals(release.sha256().get(file));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
