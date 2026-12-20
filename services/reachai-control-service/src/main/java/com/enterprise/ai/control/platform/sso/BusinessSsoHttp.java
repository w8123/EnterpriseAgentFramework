package com.enterprise.ai.control.platform.sso;

import com.enterprise.ai.common.net.EgressIpPolicy;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.util.Timeout;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Outbound server-to-server HTTP calls for business SSO and password verification.
 * Validates egress against always-denied addresses (cloud metadata, CGNAT, link-local,
 * ReachAI internal ports), pins DNS per request, disables redirects, and bounds response size.
 */
@Component
public class BusinessSsoHttp {

    private static final int TIMEOUT_MS = 10_000;
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;

    private final ObjectMapper objectMapper;

    public BusinessSsoHttp(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public Map<String, Object> postForm(String url, Map<String, String> form, Map<String, String> headers) {
        String body = form.entrySet().stream().filter(entry -> entry.getValue() != null)
                .map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue()))
                .collect(Collectors.joining("&"));
        return postBody(url, "application/x-www-form-urlencoded", body, headers);
    }

    /** Posts a body already rendered by the caller; the body may hold a password and is never logged. */
    public Map<String, Object> postBody(String url, String contentType, String body, Map<String, String> headers) {
        URI uri = parseAndValidate(url);
        HttpPost request = new HttpPost(uri);
        request.setHeader("Accept", "application/json");
        if (headers != null) headers.forEach(request::setHeader);
        ContentType ct = StringUtils.hasText(contentType)
                ? ContentType.create(contentType, StandardCharsets.UTF_8)
                : ContentType.APPLICATION_JSON;
        request.setEntity(new StringEntity(body == null ? "" : body, ct));
        return send(uri, request);
    }

    public Map<String, Object> getJson(String url, Map<String, String> headers) {
        URI uri = parseAndValidate(url);
        HttpGet request = new HttpGet(uri);
        request.setHeader("Accept", "application/json");
        if (headers != null) headers.forEach(request::setHeader);
        return send(uri, request);
    }

    private URI parseAndValidate(String rawUrl) {
        if (!StringUtils.hasText(rawUrl)) {
            throw new BusinessSsoException("认证源地址不能为空");
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException invalid) {
            throw new BusinessSsoException("认证源地址格式无效");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!("http".equals(scheme) || "https".equals(scheme)) || !StringUtils.hasText(uri.getHost())) {
            throw new BusinessSsoException("认证源地址只支持 http 或 https");
        }
        if (EgressIpPolicy.isMetadataHost(uri.getHost())) {
            throw new BusinessSsoException("认证源地址被安全策略拒绝");
        }
        return uri;
    }

    private InetAddress resolveAndValidate(URI uri) {
        String host = uri.getHost().trim().toLowerCase(Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            host = host.substring(1, host.length() - 1);
        }
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException unknown) {
            throw new BusinessSsoException("连不上业务系统（" + uri.getHost() + "）");
        }
        if (addresses == null || addresses.length == 0) {
            throw new BusinessSsoException("连不上业务系统（" + uri.getHost() + "）");
        }
        for (InetAddress address : addresses) {
            if (EgressIpPolicy.isAlwaysDeniedAddress(address)
                    || EgressIpPolicy.isDeniedLoopbackPlatformPort(uri, address)) {
                throw new BusinessSsoException("认证源地址被安全策略拒绝");
            }
        }
        return addresses[0];
    }

    private Map<String, Object> send(URI uri, HttpUriRequestBase request) {
        InetAddress pinned = resolveAndValidate(uri);
        Timeout timeout = Timeout.ofMilliseconds(TIMEOUT_MS);
        ConnectionConfig connConfig = ConnectionConfig.custom()
                .setConnectTimeout(timeout)
                .setSocketTimeout(timeout)
                .build();
        RequestConfig requestConfig = RequestConfig.custom()
                .setConnectionRequestTimeout(timeout)
                .setResponseTimeout(timeout)
                .build();
        request.setConfig(requestConfig);
        String expectedHost = uri.getHost().trim().toLowerCase(Locale.ROOT);
        DnsResolver resolver = new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                if (expectedHost.equals(host == null ? "" : host.trim().toLowerCase(Locale.ROOT))) {
                    return new InetAddress[]{pinned};
                }
                throw new UnknownHostException("Unexpected host resolution: " + host);
            }

            @Override
            public String resolveCanonicalHostname(String host) {
                return expectedHost;
            }
        };
        var connectionManager = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(resolver)
                .setDefaultConnectionConfig(connConfig)
                .build();
        ResponsePayload response;
        try (CloseableHttpClient client = HttpClients.custom()
                .setConnectionManager(connectionManager)
                .disableAutomaticRetries()
                .disableCookieManagement()
                .disableRedirectHandling()
                .build()) {
            response = client.execute(request, res -> {
                int status = res.getCode();
                HttpEntity entity = res.getEntity();
                String body = entity == null ? "" : readBounded(entity.getContent());
                return new ResponsePayload(status, body);
            });
        } catch (BusinessSsoException refusal) {
            throw refusal;
        } catch (IOException failure) {
            throw new BusinessSsoException("连不上业务系统（" + uri.getHost() + "）");
        }
        if (response.status() >= 400) {
            throw new BusinessSsoException("业务系统拒绝了登录请求（HTTP " + response.status() + "）");
        }
        if (response.status() >= 300) {
            throw new BusinessSsoException("业务系统登录接口返回了跳转（HTTP " + response.status() + "），请填写最终接口地址");
        }
        try {
            return objectMapper.readValue(response.body(), new TypeReference<>() { });
        } catch (IOException failure) {
            throw new BusinessSsoException("业务系统返回的不是 JSON，请检查认证源里的地址");
        }
    }

    private static String readBounded(InputStream in) throws IOException {
        try (in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int total = 0, read;
            while ((read = in.read(buffer)) >= 0) {
                total += read;
                if (total > MAX_RESPONSE_BYTES) {
                    throw new BusinessSsoException("业务系统登录返回内容过大，请检查认证源地址");
                }
                out.write(buffer, 0, read);
            }
            return out.toString(StandardCharsets.UTF_8);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private record ResponsePayload(int status, String body) { }
}
