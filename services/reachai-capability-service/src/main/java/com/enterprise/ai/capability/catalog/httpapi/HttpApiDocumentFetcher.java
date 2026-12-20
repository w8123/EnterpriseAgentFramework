package com.enterprise.ai.capability.catalog.httpapi;

import com.enterprise.ai.common.net.EgressIpPolicy;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Downloads an API document (e.g. {@code https://erp.example.com/v3/api-docs}) for batch import.
 *
 * <p>Resolves DNS once per hop and pins the validated IP address into Apache HttpClient 5 to eliminate
 * DNS rebinding (TOCTOU). Cloud metadata, CGNAT 100.64.0.0/10, link-local, multicast, unspecified, and
 * loopback ReachAI service ports are unconditionally blocked. Loopback and RFC1918 private addresses
 * require explicit administrator approval in the intranet allowlist (or test opt-in).</p>
 */
@Component
public class HttpApiDocumentFetcher {
    private static final int MAX_REDIRECTS = 3;
    private static final long ALLOWLIST_CACHE_MS = 5_000;
    private static final int CONNECT_TIMEOUT_MS = 6_000;
    private static final int READ_TIMEOUT_MS = 15_000;

    private final boolean allowLoopback;
    private final boolean allowPrivateNetworks;
    private final Supplier<List<String>> consoleAllowlist;
    private volatile List<EgressIpPolicy.EgressAllowRule> allowedRules = List.of();
    private volatile long allowedHostsAt;

    @Autowired
    public HttpApiDocumentFetcher(
            @Value("${reachai.http-api-import.allow-loopback:false}") boolean allowLoopback,
            @Value("${reachai.http-api-import.allow-private-networks:false}") boolean allowPrivateNetworks,
            ObjectProvider<CapabilityHttpEgressHostClient> egressHosts) {
        this(allowLoopback, allowPrivateNetworks, () -> {
            CapabilityHttpEgressHostClient client = egressHosts.getIfAvailable();
            return client == null ? List.of() : client.allowedHosts();
        });
    }

    public HttpApiDocumentFetcher(boolean allowLoopback) {
        this(allowLoopback, false, List::of);
    }

    HttpApiDocumentFetcher(boolean allowLoopback, Supplier<List<String>> consoleAllowlist) {
        this(allowLoopback, false, consoleAllowlist);
    }

    HttpApiDocumentFetcher(boolean allowLoopback, boolean allowPrivateNetworks, Supplier<List<String>> consoleAllowlist) {
        this.allowLoopback = allowLoopback;
        this.allowPrivateNetworks = allowPrivateNetworks;
        this.consoleAllowlist = consoleAllowlist == null ? List::of : consoleAllowlist;
    }

    public Fetched fetch(String rawUrl, String authorization) {
        return fetch(rawUrl, authorization, null);
    }

    public Fetched fetch(String rawUrl, String authorization, String projectCode) {
        URI first = parse(rawUrl);
        try {
            return download(first, authorization, projectCode);
        } catch (HtmlPage page) {
            // People paste the Swagger UI / Knife4j page itself; try the document endpoints next to it.
            for (URI guess : guesses(first)) {
                try { return download(guess, authorization, projectCode); }
                catch (IllegalArgumentException | HtmlPage ignored) { /* try the next guess */ }
            }
            throw new IllegalArgumentException("这个地址返回的是网页，不是接口文档。Swagger 页面请改用 /v3/api-docs 或 /v2/api-docs 地址");
        }
    }

    /**
     * Reads a JSON API response (Dify app info, n8n workflow list) with the given headers. Same host checks as
     * documents; the headers are only sent to the host the person typed.
     */
    public Fetched fetchJson(String rawUrl, Map<String, String> headers) {
        return fetchJson(rawUrl, headers, null);
    }

    public Fetched fetchJson(String rawUrl, Map<String, String> headers, String projectCode) {
        try {
            return download(parse(rawUrl), headers, projectCode);
        } catch (HtmlPage page) {
            throw new IllegalArgumentException("这个地址返回的是网页，不是接口。请确认填的是 API 地址");
        }
    }

    private Fetched download(URI start, String authorization, String projectCode) {
        return download(start, StringUtils.hasText(authorization) ? Map.of("Authorization", authorization) : Map.of(), projectCode);
    }

    private Fetched download(URI start, Map<String, String> headers, String projectCode) {
        URI current = start;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            InetAddress pinned = checkHost(current, projectCode);
            PinnedResponse response = executePinnedGet(current, pinned, sameOrigin(start, current) ? headers : Map.of());
            int status = response.status();
            if (status >= 300 && status < 400) {
                String location = response.location();
                if (location == null) throw new IllegalArgumentException("文档地址返回了跳转，但没有目标地址");
                current = parse(current.resolve(location).toString());
                continue;
            }
            if (status == 401 || status == 403) {
                throw new IllegalArgumentException("文档地址需要登录（HTTP " + status + "）。可以填写 Authorization，或在浏览器里打开地址另存为文件后上传");
            }
            if (status != 200) {
                throw new IllegalArgumentException("文档地址返回 HTTP " + status);
            }
            String content = response.body();
            String type = response.contentType().toLowerCase(Locale.ROOT);
            if (type.contains("text/html") || content.stripLeading().startsWith("<")) throw new HtmlPage();
            return new Fetched(current.toString(), content);
        }
        throw new IllegalArgumentException("文档地址跳转次数过多");
    }

    private PinnedResponse executePinnedGet(URI uri, InetAddress pinnedAddress, Map<String, String> headers) {
        Timeout connectTimeout = Timeout.ofMilliseconds(CONNECT_TIMEOUT_MS);
        Timeout readTimeout = Timeout.ofMilliseconds(READ_TIMEOUT_MS);
        ConnectionConfig connConfig = ConnectionConfig.custom()
                .setConnectTimeout(connectTimeout)
                .setSocketTimeout(readTimeout)
                .build();
        RequestConfig requestConfig = RequestConfig.custom()
                .setConnectionRequestTimeout(connectTimeout)
                .setResponseTimeout(readTimeout)
                .build();
        String expectedHost = normalizeHost(uri.getHost());
        DnsResolver pinnedResolver = new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                if (expectedHost.equals(normalizeHost(host))) {
                    return new InetAddress[]{pinnedAddress};
                }
                throw new UnknownHostException("Unexpected host resolution: " + host);
            }

            @Override
            public String resolveCanonicalHostname(String host) {
                return expectedHost;
            }
        };
        var connectionManager = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(pinnedResolver)
                .setDefaultConnectionConfig(connConfig)
                .build();
        try (CloseableHttpClient client = HttpClients.custom()
                .setConnectionManager(connectionManager)
                .disableAutomaticRetries()
                .disableCookieManagement()
                .disableRedirectHandling()
                .build()) {
            HttpGet request = new HttpGet(uri);
            request.setConfig(requestConfig);
            request.setHeader("Accept", "application/json, application/yaml, text/yaml, */*;q=0.5");
            request.setHeader("User-Agent", "ReachAI-API-Import");
            for (Map.Entry<String, String> header : headers.entrySet()) {
                if (!StringUtils.hasText(header.getValue())) continue;
                String value = header.getValue().trim();
                if (value.length() > 4096 || value.chars().anyMatch(ch -> ch < 32 || ch == 127)) {
                    throw new IllegalArgumentException(header.getKey() + " 取值无效");
                }
                request.setHeader(header.getKey(), value);
            }
            return client.execute(request, response -> {
                int status = response.getCode();
                Header locationHeader = response.getFirstHeader("Location");
                String location = locationHeader == null ? null : locationHeader.getValue();
                HttpEntity entity = response.getEntity();
                String contentType = entity == null || entity.getContentType() == null ? "" : entity.getContentType();
                String body = (status == 200 && entity != null) ? read(entity.getContent()) : "";
                return new PinnedResponse(status, location, contentType, body);
            });
        } catch (IOException failed) {
            throw new IllegalArgumentException("无法访问文档地址："
                    + (failed.getMessage() == null ? failed.getClass().getSimpleName() : failed.getMessage()));
        }
    }

    static URI parse(String raw) {
        if (!StringUtils.hasText(raw) || raw.length() > 2048) throw new IllegalArgumentException("请填写文档地址");
        URI uri;
        try { uri = URI.create(raw.trim()); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("文档地址无法解析"); }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!Set.of("http", "https").contains(scheme) || !StringUtils.hasText(uri.getHost())) {
            throw new IllegalArgumentException("文档地址需要以 http:// 或 https:// 开头");
        }
        if (uri.getRawUserInfo() != null) throw new IllegalArgumentException("文档地址里不要带账号密码");
        return uri;
    }

    private InetAddress checkHost(URI uri, String projectCode) {
        String host = normalizeHost(uri.getHost());
        if (EgressIpPolicy.isMetadataHost(host)) {
            throw new IllegalArgumentException("不能从云平台内部地址下载文档，请把文档另存为文件后上传");
        }
        InetAddress[] addresses;
        try { addresses = InetAddress.getAllByName(host); }
        catch (UnknownHostException unknown) { throw new IllegalArgumentException("找不到文档地址的主机：" + host); }
        if (addresses == null || addresses.length == 0) {
            throw new IllegalArgumentException("找不到文档地址的主机：" + host);
        }
        int targetPort = EgressIpPolicy.effectivePort(uri);
        boolean allowlisted = allowlisted(host, targetPort, projectCode);
        for (InetAddress address : addresses) {
            if (EgressIpPolicy.isAlwaysDeniedAddress(address)) {
                throw new IllegalArgumentException("不能从云平台内部地址下载文档，请把文档另存为文件后上传");
            }
            if (EgressIpPolicy.isDeniedLoopbackPlatformPort(uri, address)) {
                throw new IllegalArgumentException("不能访问 ReachAI 平台自身内部端口");
            }
            if (!blocked(address)) continue;
            if (allowlisted) continue;
            String suggested = uri.getPort() > 0 ? host + ":" + uri.getPort() : host;
            throw new IllegalArgumentException(EgressIpPolicy.isLoopbackAddress(address)
                    ? "不能从本机地址下载文档。业务系统和 ReachAI 装在同一台机器上时，请平台管理员在「接口鉴权 · 内网地址白名单」里加上 "
                            + suggested + "，加完 5 秒内生效；也可以把文档另存为文件后上传"
                    : "不能从内网地址下载文档。请平台管理员在「接口鉴权 · 内网地址白名单」里加上 "
                            + suggested + "，也可以把文档另存为文件后上传");
        }
        return addresses[0];
    }

    /** The console allowlist, refreshed every 5 seconds; when Runtime cannot be asked nothing extra is allowed. */
    private boolean allowlisted(String host, int port, String projectCode) {
        long now = System.currentTimeMillis();
        if (now - allowedHostsAt > ALLOWLIST_CACHE_MS) {
            try {
                List<String> hosts = consoleAllowlist.get();
                List<EgressIpPolicy.EgressAllowRule> fresh = new ArrayList<>();
                if (hosts != null) {
                    for (String item : hosts) {
                        EgressIpPolicy.EgressAllowRule rule = EgressIpPolicy.EgressAllowRule.parse(item);
                        if (rule != null) fresh.add(rule);
                    }
                }
                allowedRules = List.copyOf(fresh);
            } catch (RuntimeException unavailable) {
                allowedRules = List.of();
            }
            allowedHostsAt = now;
        }
        for (EgressIpPolicy.EgressAllowRule rule : allowedRules) {
            if (rule.matches(host, port, projectCode)) {
                return true;
            }
        }
        return false;
    }

    boolean blocked(InetAddress address) {
        if (EgressIpPolicy.isAlwaysDeniedAddress(address)) return true;
        if (EgressIpPolicy.isLoopbackAddress(address)) return !allowLoopback;
        return !allowPrivateNetworks && EgressIpPolicy.isPrivateOrLoopback(address);
    }

    static List<URI> guesses(URI page) {
        String path = page.getPath() == null ? "" : page.getPath();
        String base = path;
        for (String marker : List.of("/swagger-ui", "/doc.html", "/swagger-resources")) {
            int index = path.indexOf(marker);
            if (index >= 0) { base = path.substring(0, index); break; }
        }
        if (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        List<URI> result = new ArrayList<>();
        for (String suffix : List.of("/v3/api-docs", "/v2/api-docs")) {
            try { result.add(new URI(page.getScheme(), null, page.getHost(), page.getPort(), base + suffix, null, null)); }
            catch (Exception ignored) { }
        }
        return result;
    }

    private static String normalizeHost(String raw) {
        String host = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            host = host.substring(1, host.length() - 1);
        }
        return host;
    }

    private static boolean sameOrigin(URI a, URI b) {
        return a.getScheme().equalsIgnoreCase(b.getScheme()) && a.getHost().equalsIgnoreCase(b.getHost())
                && port(a) == port(b);
    }

    private static int port(URI uri) {
        return EgressIpPolicy.effectivePort(uri);
    }

    private static String read(InputStream in) {
        try (in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int total = 0, n;
            while ((n = in.read(buffer)) >= 0) {
                total += n;
                if (total > HttpApiDocumentImportService.MAX_CHARS) {
                    throw new IllegalArgumentException("接口文档超过 5MB，请只导入需要的分组");
                }
                out.write(buffer, 0, n);
            }
            return out.toString(StandardCharsets.UTF_8);
        } catch (IOException failed) {
            throw new IllegalArgumentException("读取接口文档失败：" + failed.getMessage());
        }
    }

    private record PinnedResponse(int status, String location, String contentType, String body) { }

    private static final class HtmlPage extends RuntimeException { }

    public record Fetched(String url, String content) { }
}
