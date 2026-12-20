package com.enterprise.ai.model.instance;

import com.enterprise.ai.common.net.EgressIpPolicy;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 规范化模型连接配置：只保留规范字段，脱敏敏感值，合并编辑时的掩码占位，校验 baseUrl authority。
 */
public final class ConnectionConfigSupport {

    public static final String BASE_URL = "baseUrl";
    public static final String CHAT_PATH = "chatPath";
    public static final String EMBEDDING_PATH = "embeddingPath";
    public static final String RERANK_PATH = "rerankPath";
    public static final String API_KEY = "apiKey";
    public static final String AUTH_HEADER = "authHeader";
    public static final String AUTH_PREFIX = "authPrefix";

    private static final Set<String> CANONICAL_KEYS = Set.of(
            BASE_URL, CHAT_PATH, EMBEDDING_PATH, RERANK_PATH, "mediaPath", API_KEY, AUTH_HEADER, AUTH_PREFIX);

    /** 厂商账号持有的连接字段：地址与鉴权；请求路径仍由各模型实例决定。 */
    public static final Set<String> ACCOUNT_KEYS = Set.of(BASE_URL, API_KEY, AUTH_HEADER, AUTH_PREFIX);

    /** ReachAI 平台自身内部服务端口（含 18601..18605 与沙箱 18608），任何目标 IP 上均禁止作为模型上游。 */
    public static final Set<Integer> PLATFORM_INTERNAL_PORTS = Set.of(
            18601, 18602, 18603, 18604, 18605, 18608);

    private static final Pattern SK_KEY = Pattern.compile("sk-[A-Za-z0-9_\\-]{8,}");
    private static final Pattern BEARER_TOKEN = Pattern.compile("(?i)Bearer\\s+[A-Za-z0-9._\\-+=/]{8,}");
    private static final int ERROR_MAX_LEN = 500;

    private ConnectionConfigSupport() {
    }

    /**
     * 仅保留规范连接字段；丢弃 apiBase/endpoint/apiKeyEnv/token 等别名与未知键。
     */
    public static Map<String, Object> normalize(Map<String, Object> source) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (source == null) {
            return out;
        }
        for (String key : CANONICAL_KEYS) {
            if (source.containsKey(key)) {
                out.put(key, source.get(key));
            }
        }
        return out;
    }

    /** 只保留厂商账号字段。 */
    public static Map<String, Object> accountOnly(Map<String, Object> source) {
        Map<String, Object> out = new LinkedHashMap<>();
        normalize(source).forEach((key, value) -> {
            if (ACCOUNT_KEYS.contains(key)) out.put(key, value);
        });
        return out;
    }

    /** 去掉厂商账号字段，只保留实例自己的请求路径。 */
    public static Map<String, Object> withoutAccountKeys(Map<String, Object> source) {
        Map<String, Object> out = new LinkedHashMap<>();
        normalize(source).forEach((key, value) -> {
            if (!ACCOUNT_KEYS.contains(key)) out.put(key, value);
        });
        return out;
    }

    /** 实例有效连接 = 实例路径 + 厂商账号的地址与鉴权（账号字段整体覆盖，账号未配置的鉴权字段不沿用实例旧值）。 */
    public static Map<String, Object> overlayAccount(Map<String, Object> instanceConnection,
                                                     Map<String, Object> accountConnection) {
        Map<String, Object> out = withoutAccountKeys(instanceConnection);
        out.putAll(accountOnly(accountConnection));
        return out;
    }

    public static boolean isSensitive(String key) {
        if (key == null) {
            return false;
        }
        String k = key.toLowerCase();
        return k.contains("key") || k.contains("secret") || k.contains("token") || k.contains("password");
    }

    /** 查询响应不携带密钥，也不暴露密钥的前后缀。 */
    public static Map<String, Object> publicConnection(Map<String, Object> source) {
        Map<String, Object> result = normalize(source);
        stripSecrets(result);
        return result;
    }

    public static boolean hasApiKey(Map<String, Object> source) {
        return source != null && source.get(API_KEY) instanceof String key && !key.isBlank();
    }

    /** 只报告字段名；请求头校验的底层异常可能包含完整凭据，禁止透传。 */
    public static void validateAuthentication(Map<String, Object> connection) {
        if (connection == null) return;
        for (String field : Set.of(API_KEY, AUTH_HEADER, AUTH_PREFIX)) {
            Object value = connection.get(field);
            if (value == null) continue;
            if (!(value instanceof String text)
                    || text.chars().anyMatch(c -> c < 32 || c > 126)) {
                throw new IllegalArgumentException("connection." + field + " must be printable ASCII text");
            }
        }
        Object header = connection.get(AUTH_HEADER);
        if (header instanceof String name && !name.isBlank()
                && !name.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+")) {
            throw new IllegalArgumentException("connection.authHeader must be a valid HTTP header name");
        }
    }

    /**
     * 合并编辑提交：敏感字段若为 ****** 掩码则保留原值。
     */
    public static Map<String, Object> mergeMasked(Map<String, Object> original, Map<String, Object> incoming) {
        if (incoming == null) {
            return original == null ? new LinkedHashMap<>() : new LinkedHashMap<>(original);
        }
        Map<String, Object> merged = new LinkedHashMap<>();
        if (original != null) {
            merged.putAll(original);
        }
        Map<String, Object> normalizedIncoming = normalize(incoming);
        normalizedIncoming.forEach((key, value) -> {
            if (value instanceof String s && isSensitive(key) && isMaskedValue(s)
                    && original != null && original.containsKey(key)) {
                merged.put(key, original.get(key));
            } else {
                merged.put(key, value);
            }
        });
        return normalize(merged);
    }

    /**
     * 编辑合并：同 authority 走 {@link #mergeMasked}；authority 变更时禁止复用原密钥。
     */
    public static Map<String, Object> mergeForEdit(Map<String, Object> original, Map<String, Object> incoming) {
        Map<String, Object> orig = normalize(original);
        Map<String, Object> in = normalize(incoming);

        String newBaseUrl = resolveBaseUrlValue(in, orig);
        validateBaseUrl(newBaseUrl);

        String originalBaseUrl = stringValue(orig.get(BASE_URL));
        if (originalBaseUrl == null || originalBaseUrl.isBlank()) {
            Map<String, Object> merged = mergeMasked(orig, incoming == null ? in : incoming);
            merged.put(BASE_URL, newBaseUrl);
            return normalize(merged);
        }

        if (sameAuthority(originalBaseUrl, newBaseUrl)) {
            Map<String, Object> merged = mergeMasked(orig, incoming == null ? in : incoming);
            merged.put(BASE_URL, newBaseUrl);
            return normalize(merged);
        }

        assertCredentialsReenteredOnAuthorityChange(orig, in);

        Map<String, Object> merged = new LinkedHashMap<>();
        orig.forEach((key, value) -> {
            if (!isSensitive(key)) {
                merged.put(key, value);
            }
        });
        merged.put(BASE_URL, newBaseUrl);
        in.forEach((key, value) -> {
            if (value instanceof String s && isSensitive(key) && isMaskedValue(s)) {
                return;
            }
            merged.put(key, value);
        });
        merged.put(BASE_URL, newBaseUrl);
        return normalize(merged);
    }

    public static void stripSecrets(Map<String, Object> map) {
        if (map == null || map.isEmpty()) {
            return;
        }
        map.entrySet().removeIf(entry -> isSensitive(entry.getKey()));
    }

    public static boolean isDeniedPlatformPort(int port) {
        return PLATFORM_INTERNAL_PORTS.contains(port) || EgressIpPolicy.isReachAiInternalPort(port);
    }

    public static void validateBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("connection.baseUrl is required");
        }
        String trimmed = baseUrl.trim();
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("connection.baseUrl is invalid");
        }
        String scheme = uri.getScheme();
        if (scheme == null
                || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException("connection.baseUrl must use http or https");
        }
        if (uri.getRawUserInfo() != null || uri.getUserInfo() != null) {
            throw new IllegalArgumentException("connection.baseUrl must not contain userInfo");
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null
                || trimmed.indexOf('?') >= 0 || trimmed.indexOf('#') >= 0) {
            throw new IllegalArgumentException("connection.baseUrl must not contain query or fragment");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException("connection.baseUrl host is required");
        }
        if (EgressIpPolicy.isMetadataHost(uri.getHost())
                || EgressIpPolicy.isAlwaysDeniedHostLiteral(uri.getHost())) {
            throw new IllegalArgumentException("connection.baseUrl host is denied by security policy");
        }
        if (isDeniedPlatformPort(EgressIpPolicy.effectivePort(uri))) {
            throw new IllegalArgumentException("connection.baseUrl port is denied by security policy");
        }
    }

    /**
     * 小写 scheme + host + 规范化端口（http/80、https/443）。
     */
    public static String authorityKey(String baseUrl) {
        validateBaseUrl(baseUrl);
        URI uri = URI.create(baseUrl.trim());
        String scheme = uri.getScheme().toLowerCase();
        String host = uri.getHost().toLowerCase();
        int port = uri.getPort();
        if (port < 0) {
            port = "https".equals(scheme) ? 443 : 80;
        }
        return scheme + "://" + host + ":" + port;
    }

    public static boolean sameAuthority(String a, String b) {
        return authorityKey(a).equals(authorityKey(b));
    }

    public static String sanitizeError(String message) {
        if (message == null || message.isBlank()) {
            return "";
        }
        String redacted = SK_KEY.matcher(message).replaceAll("sk-******");
        redacted = BEARER_TOKEN.matcher(redacted).replaceAll("Bearer ******");
        if (redacted.length() > ERROR_MAX_LEN) {
            return redacted.substring(0, ERROR_MAX_LEN) + "...";
        }
        return redacted;
    }

    public static boolean isMaskedValue(String value) {
        return value != null && value.contains("******");
    }

    public static String requireBaseUrl(Map<String, Object> connection) {
        Object value = connection == null ? null : connection.get(BASE_URL);
        String baseUrl = value == null ? null : String.valueOf(value).trim();
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("connection.baseUrl is required");
        }
        validateBaseUrl(baseUrl);
        validateAuthentication(connection);
        return baseUrl;
    }

    private static String resolveBaseUrlValue(Map<String, Object> incoming, Map<String, Object> original) {
        String fromIncoming = stringValue(incoming.get(BASE_URL));
        if (fromIncoming != null && !fromIncoming.isBlank()) {
            return fromIncoming.trim();
        }
        String fromOriginal = stringValue(original.get(BASE_URL));
        if (fromOriginal != null && !fromOriginal.isBlank()) {
            return fromOriginal.trim();
        }
        throw new IllegalArgumentException("connection.baseUrl is required");
    }

    private static void assertCredentialsReenteredOnAuthorityChange(Map<String, Object> original,
                                                                    Map<String, Object> incoming) {
        for (Map.Entry<String, Object> entry : original.entrySet()) {
            String key = entry.getKey();
            if (!isSensitive(key)) {
                continue;
            }
            if (!hasSecretValue(entry.getValue())) {
                continue;
            }
            Object incomingValue = incoming.get(key);
            if (!hasSecretValue(incomingValue)
                    || (incomingValue instanceof String s && isMaskedValue(s))) {
                throw new IllegalArgumentException(
                        "BaseURL authority changed; re-enter credentials (apiKey)");
            }
        }
    }

    private static boolean hasSecretValue(Object value) {
        if (value == null) {
            return false;
        }
        String text = String.valueOf(value).trim();
        return !text.isEmpty();
    }

    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
