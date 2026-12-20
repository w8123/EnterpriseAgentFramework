package com.enterprise.ai.control.market;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.enterprise.ai.control.market.PluginPackage.*;

/** Downloads only from an operator-configured directory. Neither clients nor catalog entries can supply URLs. */
@Service
public class PluginMarketplace {
    record Entry(String id, String name, String description, String version, String sha256) {}
    record Catalog(boolean configured, String source, String expiresAt, List<Entry> items) {}
    record Download(PluginRegistry.Preview preview, String source) {}
    record Selection(String id, String sha256, String revision) {}

    interface Fetcher { byte[] get(URI address, int limit) throws IOException; }
    private final String base;
    private final String publicKey;
    private final Fetcher fetcher;

    @Autowired
    PluginMarketplace(@Value("${reachai.plugins.market-url:}") String base,
                      @Value("${reachai.plugins.market-public-key:}") String publicKey) {
        this(base, publicKey, new HttpsFetcher());
    }

    PluginMarketplace(String base, String publicKey, Fetcher fetcher) {
        this.base = base.strip();
        this.publicKey = publicKey.strip();
        this.fetcher = fetcher;
    }

    private URI root() {
        try {
            URI uri = URI.create(base.endsWith("/") ? base : base + "/");
            if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null
                    && uri.getQuery() == null && uri.getFragment() == null && !publicKey.isBlank()) return uri;
        } catch (IllegalArgumentException ignored) {
            // Do not echo operator configuration to the browser.
        }
        throw unavailable("请配置插件市场的 HTTPS 目录地址和签名公钥");
    }

    Catalog list() {
        if (base.isEmpty() && publicKey.isEmpty()) return new Catalog(false, "", "", List.of());
        URI root = root();
        byte[] envelope = fetch(root.resolve("catalog.json"), 512 * 1024);
        try {
            var signed = JSON.readTree(envelope);
            fields(signed, "payload", "signature");
            var decoder = Base64.getDecoder();
            byte[] payload = decoder.decode(signed.path("payload").asText(""));
            var verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(KeyFactory.getInstance("Ed25519").generatePublic(
                    new X509EncodedKeySpec(decoder.decode(publicKey))));
            verifier.update(payload);
            if (!verifier.verify(decoder.decode(signed.path("signature").asText("")))) {
                throw unavailable("插件市场目录签名无效，请核对市场公钥和发布来源");
            }
            var document = JSON.readTree(payload);
            fields(document, "format", "expiresAt", "items");
            var items = document.path("items");
            check("reachai-market-v1".equals(document.path("format").textValue())
                    && items.isArray() && items.size() <= 256, "市场目录格式错误");
            Instant expires = Instant.parse(text(document, "expiresAt", 40));
            if (!expires.isAfter(Instant.now())) throw unavailable("插件市场目录已过期，请联系维护者重新签发");
            var entries = new ArrayList<Entry>();
            var ids = new HashSet<String>();
            for (var item : items) {
                fields(item, "id", "name", "description", "version", "sha256");
                var entry = new Entry(text(item, "id", 81), text(item, "name", 96), text(item, "description", 400),
                        text(item, "version", 26), text(item, "sha256", 64));
                check(PLUGIN_ID.matcher(entry.id()).matches() && ids.add(entry.id())
                        && VERSION.matcher(entry.version()).matches() && entry.sha256().matches("[0-9a-f]{64}"),
                        "市场条目格式错误");
                entries.add(entry);
            }
            return new Catalog(true, root.getAuthority(), expires.toString(), entries);
        } catch (ResponseStatusException ex) {
            if (ex.getStatusCode() == HttpStatus.BAD_GATEWAY) throw ex;
            throw unavailable("插件市场目录格式无效");
        } catch (GeneralSecurityException | IOException | IllegalArgumentException | java.time.DateTimeException ex) {
            throw unavailable("无法验证插件市场目录，请核对格式、公钥和签名");
        }
    }

    Download download(Selection request, PluginRegistry registry) throws IOException {
        var entry = list().items().stream().filter(e -> e.id().equals(request.id()) && e.sha256().equals(request.sha256()))
                .findFirst().orElseThrow(() -> conflict("市场版本已变更，请刷新后再选择"));
        byte[] bytes = fetch(root().resolve(entry.sha256() + ".json"), MAX_BYTES);
        if (!entry.sha256().equals(digest(bytes))) throw unavailable("下载内容与市场摘要不一致，已阻止安装");
        var preview = registry.preview(bytes);
        var actual = preview.manifest();
        if (!entry.id().equals(actual.id()) || !entry.version().equals(actual.version())
                || !entry.name().equals(actual.name()) || !entry.description().equals(actual.description())) {
            throw unavailable("插件信息与签名目录不一致");
        }
        var current = preview.current();
        if (current != null && compareVersions(entry.version(), current.manifest().version()) <= 0) {
            throw conflict("已安装相同或更高版本，请刷新后查看");
        }
        return new Download(preview, new String(bytes, StandardCharsets.UTF_8));
    }

    private static int compareVersions(String a, String b) {
        String[] lhs = a.split("\\."), rhs = b.split("\\.");
        for (int i = 0; i < 3; i++) {
            int cmp = Integer.compare(Integer.parseInt(lhs[i]), Integer.parseInt(rhs[i]));
            if (cmp != 0) return cmp;
        }
        return 0;
    }

    private byte[] fetch(URI address, int limit) {
        try {
            byte[] bytes = fetcher.get(address, limit);
            if (bytes.length < 1 || bytes.length > limit) throw new IOException();
            return bytes;
        } catch (IOException ex) {
            throw unavailable("无法下载插件市场文件，请检查地址、网络、文件大小和 HTTPS 证书");
        }
    }

    private static ResponseStatusException unavailable(String message) {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, message);
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private static final class HttpsFetcher implements Fetcher {
        private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER).build();

        public byte[] get(URI address, int limit) throws IOException {
            var output = new ByteArrayOutputStream();
            var request = HttpRequest.newBuilder(address).timeout(Duration.ofSeconds(8))
                    .header("Accept", "application/json").GET().build();
            var future = http.sendAsync(request, HttpResponse.BodyHandlers.ofByteArrayConsumer(chunk ->
                    chunk.ifPresent(bytes -> {
                        if (bytes.length > limit - output.size()) throw new IllegalArgumentException("oversize");
                        output.writeBytes(bytes);
                    })));
            try {
                if (future.get(9, TimeUnit.SECONDS).statusCode() != 200) throw new IOException();
                return output.toByteArray();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException(ex);
            } catch (ExecutionException | TimeoutException ex) {
                throw new IOException(ex);
            } finally {
                if (!future.isDone()) future.cancel(true);
            }
        }
    }
}
