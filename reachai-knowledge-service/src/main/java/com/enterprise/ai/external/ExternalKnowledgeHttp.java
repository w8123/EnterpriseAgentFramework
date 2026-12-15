package com.enterprise.ai.external;

import com.enterprise.ai.common.net.EgressIpPolicy;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.Dns;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Outbound JSON calls to external knowledge bases. Self-hosted RAGFlow / Dify usually live on the same intranet,
 * so private addresses are allowed by default ({@code reachai.knowledge.external.allow-private-network}); link-local,
 * cloud metadata addresses and ReachAI platform ports never are. DNS is resolved once and pinned per request,
 * redirects are not followed, error bodies are never echoed, and responses are capped.
 */
@Component
public class ExternalKnowledgeHttp {

    @FunctionalInterface
    interface DnsLookup {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private record PinnedTarget(URI uri, List<InetAddress> addresses) {
    }

    private static final int MAX_RESPONSE_BYTES = 4 * 1024 * 1024;
    private static final MediaType JSON_MEDIA_TYPE = MediaType.get("application/json; charset=utf-8");
    private static final Set<Integer> PLATFORM_INTERNAL_PORTS = Set.of(
            18601, 18602, 18603, 18604, 18605, 18608);

    private final ObjectMapper mapper = new ObjectMapper();
    private final OkHttpClient baseClient;
    private final Duration requestTimeout;
    private final boolean allowPrivateNetwork;
    private final DnsLookup dnsLookup;

    @Autowired
    public ExternalKnowledgeHttp(
            @Value("${reachai.knowledge.external.request-timeout-seconds:20}") long timeoutSeconds,
            @Value("${reachai.knowledge.external.allow-private-network:true}") boolean allowPrivateNetwork) {
        this(timeoutSeconds, allowPrivateNetwork, InetAddress::getAllByName);
    }

    ExternalKnowledgeHttp(long timeoutSeconds, boolean allowPrivateNetwork, DnsLookup dnsLookup) {
        this.requestTimeout = Duration.ofSeconds(Math.max(3, Math.min(120, timeoutSeconds)));
        this.allowPrivateNetwork = allowPrivateNetwork;
        this.dnsLookup = dnsLookup == null ? InetAddress::getAllByName : dnsLookup;
        this.baseClient = new OkHttpClient.Builder()
                .connectTimeout(Duration.ofSeconds(6))
                .readTimeout(this.requestTimeout)
                .writeTimeout(this.requestTimeout)
                .callTimeout(this.requestTimeout)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .build();
    }

    public JsonNode get(String url, Map<String, String> headers) {
        return send(url, "GET", null, headers);
    }

    public JsonNode post(String url, Object body, Map<String, String> headers) {
        return send(url, "POST", body, headers);
    }

    private JsonNode send(String url, String method, Object body, Map<String, String> headers) {
        PinnedTarget target = resolveTarget(url);
        URI uri = target.uri();
        Request.Builder builder;
        try {
            builder = new Request.Builder().url(uri.toString()).header("Accept", "application/json");
        } catch (IllegalArgumentException invalidUrl) {
            throw new ExternalKnowledgeException("服务地址格式不对");
        }
        if (headers != null) {
            headers.forEach((key, value) -> {
                if (key != null && value != null && !"host".equalsIgnoreCase(key.trim())) {
                    builder.header(key, value);
                }
            });
        }
        String expectedHost = normalizeHost(uri.getHost());
        Dns pinnedDns = hostname -> {
            if (expectedHost.equals(normalizeHost(hostname))) {
                return target.addresses();
            }
            throw new UnknownHostException("Unexpected host resolution: " + hostname);
        };
        OkHttpClient pinnedClient = baseClient.newBuilder().dns(pinnedDns).build();
        try {
            if ("POST".equals(method)) {
                byte[] payload = mapper.writeValueAsBytes(body);
                builder.header("Content-Type", "application/json; charset=utf-8")
                        .post(RequestBody.create(payload, JSON_MEDIA_TYPE));
            } else {
                builder.get();
            }
            byte[] bytes;
            int status;
            try (Response response = pinnedClient.newCall(builder.build()).execute()) {
                status = response.code();
                ResponseBody responseBody = response.body();
                if (responseBody == null) {
                    bytes = new byte[0];
                } else {
                    try (InputStream in = responseBody.byteStream()) {
                        bytes = in.readNBytes(MAX_RESPONSE_BYTES + 1);
                    }
                }
            }
            if (bytes.length > MAX_RESPONSE_BYTES) {
                throw new ExternalKnowledgeException("外部知识库返回内容过大");
            }
            if (status == 401 || status == 403) {
                throw new ExternalKnowledgeException("外部知识库拒绝访问（HTTP " + status + "），请检查密钥");
            }
            if (status == 404) {
                throw new ExternalKnowledgeException("外部知识库地址不对（HTTP 404），请检查服务地址");
            }
            if (status == 429) {
                throw new ExternalKnowledgeException("外部知识库请求过于频繁（HTTP 429），请稍后重试");
            }
            if (status >= 300 && status < 400) {
                throw new ExternalKnowledgeException("外部知识库地址发生了跳转（HTTP " + status + "），请填写最终地址");
            }
            if (status >= 500) {
                throw new ExternalKnowledgeException("外部知识库服务异常（HTTP " + status + "），请稍后重试");
            }
            if (status >= 400) {
                throw new ExternalKnowledgeException("外部知识库返回错误（HTTP " + status + "），请检查服务地址与请求参数");
            }
            if (bytes.length == 0) {
                return mapper.createObjectNode();
            }
            try {
                return mapper.readTree(bytes);
            } catch (IOException notJson) {
                throw new ExternalKnowledgeException("外部知识库返回的不是 JSON，请检查服务地址");
            }
        } catch (ExternalKnowledgeException refusal) {
            throw refusal;
        } catch (InterruptedIOException timeoutOrInterrupted) {
            if (Thread.currentThread().isInterrupted()) {
                throw new ExternalKnowledgeException("调用外部知识库被中断");
            }
            throw new ExternalKnowledgeException("外部知识库响应超时");
        } catch (IOException io) {
            throw new ExternalKnowledgeException("连不上外部知识库：" + uri.getHost());
        }
    }

    /** Validates scheme, port and host, and refuses link-local / metadata / platform internal targets. */
    URI checkedUri(String url) {
        return resolveTarget(url).uri();
    }

    private PinnedTarget resolveTarget(String url) {
        URI uri;
        try {
            uri = URI.create(url == null ? "" : url.trim());
        } catch (IllegalArgumentException invalid) {
            throw new ExternalKnowledgeException("服务地址格式不对");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if ((!scheme.equals("http") && !scheme.equals("https"))
                || uri.getHost() == null || uri.getHost().isBlank()
                || uri.getRawUserInfo() != null || uri.getUserInfo() != null) {
            throw new ExternalKnowledgeException("服务地址必须是 http:// 或 https:// 开头的完整地址");
        }
        int port = EgressIpPolicy.effectivePort(uri);
        if (PLATFORM_INTERNAL_PORTS.contains(port) || EgressIpPolicy.isReachAiInternalPort(port)) {
            throw new ExternalKnowledgeException("不允许访问平台内部服务端口：" + port);
        }
        if (EgressIpPolicy.isMetadataHost(uri.getHost()) || EgressIpPolicy.isAlwaysDeniedHostLiteral(uri.getHost())) {
            throw new ExternalKnowledgeException("不允许访问这个地址：" + uri.getHost());
        }
        String lookupHost = normalizeHost(uri.getHost());
        InetAddress[] addresses;
        try {
            addresses = dnsLookup.resolve(lookupHost);
        } catch (UnknownHostException unknown) {
            throw new ExternalKnowledgeException("找不到服务地址：" + uri.getHost());
        }
        if (addresses == null || addresses.length == 0) {
            throw new ExternalKnowledgeException("找不到服务地址：" + uri.getHost());
        }
        for (InetAddress address : addresses) {
            if (EgressIpPolicy.isAlwaysDeniedAddress(address)) {
                throw new ExternalKnowledgeException("不允许访问这个地址：" + uri.getHost());
            }
            if (!allowPrivateNetwork && EgressIpPolicy.isPrivateOrLoopback(address)) {
                throw new ExternalKnowledgeException("当前配置不允许访问内网地址：" + uri.getHost());
            }
        }
        return new PinnedTarget(uri, List.copyOf(Arrays.asList(addresses)));
    }

    private static String normalizeHost(String host) {
        if (host == null) {
            return "";
        }
        String trimmed = host.trim().toLowerCase(Locale.ROOT);
        if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length() > 2) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
    }

    /** Joins a configured base address and an API path without doubling or dropping slashes. */
    public static String join(String baseUrl, String path) {
        String base = baseUrl == null ? "" : baseUrl.trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        return base + (path.startsWith("/") ? path : "/" + path);
    }
}
