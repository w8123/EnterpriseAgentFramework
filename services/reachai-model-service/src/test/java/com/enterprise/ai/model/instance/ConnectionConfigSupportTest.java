package com.enterprise.ai.model.instance;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConnectionConfigSupportTest {

    @Test
    void responseNeverIncludesAnyPartOfApiKey() {
        Map<String, Object> original = Map.of("baseUrl", "https://example.com", "apiKey", "private-key-value-12345678");
        assertFalse(ConnectionConfigSupport.publicConnection(original).containsKey("apiKey"));
        assertTrue(ConnectionConfigSupport.hasApiKey(original));
        assertEquals("private-key-value-12345678", original.get("apiKey"));
        assertFalse(ConnectionConfigSupport.publicConnection(Map.of("apiKey", Map.of("secret", "nested"))).containsKey("apiKey"));
    }

    @Test
    void rejectsMalformedAuthenticationWithoutEchoingValues() {
        for (String field : new String[]{"apiKey", "authHeader", "authPrefix"}) {
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> ConnectionConfigSupport.validateAuthentication(Map.of(field, "PRIVATE_MARKER\r\n")));
            assertFalse(failure.getMessage().contains("PRIVATE_MARKER"));
        }
        assertThrows(IllegalArgumentException.class,
                () -> ConnectionConfigSupport.validateAuthentication(Map.of("authHeader", "Bad:Header")));
        assertThrows(IllegalArgumentException.class,
                () -> ConnectionConfigSupport.validateAuthentication(Map.of("apiKey", java.util.List.of("key"))));
        ConnectionConfigSupport.validateAuthentication(Map.of("apiKey", "synthetic-key", "authHeader", "X-Api-Key", "authPrefix", "Bearer "));
    }

    @Test
    void authorityChangeWithMaskedApiKeyThrows() {
        Map<String, Object> original = Map.of(
                "baseUrl", "https://api.openai.com/v1",
                "apiKey", "sk-live-abcdefgh");
        Map<String, Object> incoming = Map.of(
                "baseUrl", "https://api.deepseek.com",
                "apiKey", "sk-li******efgh");

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ConnectionConfigSupport.mergeForEdit(original, incoming));
        assertTrue(ex.getMessage().contains("BaseURL authority changed"));
        assertTrue(ex.getMessage().contains("apiKey"));
    }

    @Test
    void sameHostPathChangeKeepsApiKeyViaMergeForEdit() {
        Map<String, Object> original = Map.of(
                "baseUrl", "https://api.openai.com/v1",
                "apiKey", "sk-live-abcdefgh",
                "chatPath", "/chat/completions");
        Map<String, Object> incoming = new LinkedHashMap<>();
        incoming.put("baseUrl", "https://api.openai.com/v1/openai");
        incoming.put("chatPath", "/v1/chat/completions");

        Map<String, Object> merged = ConnectionConfigSupport.mergeForEdit(original, incoming);
        assertEquals("sk-live-abcdefgh", merged.get("apiKey"));
        assertEquals("https://api.openai.com/v1/openai", merged.get("baseUrl"));
        assertEquals("/v1/chat/completions", merged.get("chatPath"));
        incoming.put("apiKey", "sk-li******efgh");
        assertThrows(IllegalArgumentException.class, () -> ConnectionConfigSupport.mergeForEdit(original, incoming));
        assertEquals("sk-live-abcdefgh", original.get("apiKey"));
    }

    @Test
    void rejectUserInfoUrl() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ConnectionConfigSupport.validateBaseUrl("https://user:pass@api.openai.com/v1"));
        assertTrue(ex.getMessage().toLowerCase().contains("userinfo"));
    }

    @Test
    void rejectFtp() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ConnectionConfigSupport.validateBaseUrl("ftp://files.example.com/models"));
        assertTrue(ex.getMessage().contains("http"));
    }

    @Test
    void invalidUrlDoesNotEchoInput() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ConnectionConfigSupport.validateBaseUrl("https://example.invalid/PRIVATE_URL_MARKER with space"));
        assertTrue(ex.getMessage().contains("baseUrl is invalid"));
        assertFalse(ex.getMessage().contains("PRIVATE_URL_MARKER"));
    }

    @Test
    void authorityKeyNormalizesDefaultPorts() {
        assertEquals(
                ConnectionConfigSupport.authorityKey("https://api.openai.com/v1"),
                ConnectionConfigSupport.authorityKey("https://api.openai.com:443/v1"));
        assertEquals(
                ConnectionConfigSupport.authorityKey("http://localhost/v1"),
                ConnectionConfigSupport.authorityKey("http://localhost:80/v1"));
        assertTrue(ConnectionConfigSupport.sameAuthority(
                "https://API.OpenAI.com/v1",
                "https://api.openai.com:443/v1"));
    }

    @Test
    void stripSecretsRemovesSensitiveKeys() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("baseUrl", "https://api.openai.com/v1");
        map.put("apiKey", "sk-x");
        ConnectionConfigSupport.stripSecrets(map);
        assertFalse(map.containsKey("apiKey"));
        assertEquals("https://api.openai.com/v1", map.get("baseUrl"));
    }

    @Test
    void requireBaseUrlValidatesScheme() {
        assertThrows(IllegalArgumentException.class,
                () -> ConnectionConfigSupport.requireBaseUrl(Map.of("baseUrl", "ftp://x")));
    }

    @Test
    void rejectQueryAndFragmentInBaseUrlWithoutEchoingInput() {
        for (String badUrl : new String[]{
                "https://api.openai.com/v1?truncate=SECRET_QUERY_MARKER",
                "https://api.openai.com/v1?",
                "https://api.openai.com/v1#SECRET_FRAGMENT_MARKER",
                "https://api.openai.com/v1#"
        }) {
            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> ConnectionConfigSupport.validateBaseUrl(badUrl));
            assertFalse(ex.getMessage().contains("SECRET_"));
        }
    }

    @Test
    void rejectCloudMetadataLiteralsAndPlatformInternalPortsWhileAllowingLocalModelPorts() {
        for (String deniedUrl : new String[]{
                "http://169.254.169.254/latest/meta-data",
                "http://100.100.100.200/latest/meta-data",
                "http://100.64.0.1:8000/v1",
                "http://[fd00:ec2::254]/latest",
                "http://[::ffff:169.254.169.254]/v1",
                "http://metadata.google.internal/computeMetadata/v1",
                "http://127.0.0.1:18601/v1",
                "http://127.0.0.1:18602/v1",
                "http://127.0.0.1:18603/v1",
                "http://127.0.0.1:18604/v1",
                "http://127.0.0.1:18605/internal/capability",
                "http://127.0.0.1:18608/v1",
                "http://192.168.1.20:18605/v1",
                "http://10.0.0.12:18608/v1"
        }) {
            assertThrows(IllegalArgumentException.class,
                    () -> ConnectionConfigSupport.validateBaseUrl(deniedUrl),
                    "Expected denied baseUrl: " + deniedUrl);
        }

        // Local Ollama (11434) and high ephemeral ports must remain allowed
        ConnectionConfigSupport.validateBaseUrl("http://127.0.0.1:11434/v1");
        ConnectionConfigSupport.validateBaseUrl("http://192.168.1.20:11434/v1");
        ConnectionConfigSupport.validateBaseUrl("http://127.0.0.1:54321/v1");
    }
}
