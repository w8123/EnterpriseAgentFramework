package com.enterprise.ai.external;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExternalKnowledgeHttpTest {

    @Test
    void refusesMetadataAndNonHttpTargets() {
        var http = new ExternalKnowledgeHttp(5, true);

        assertThatThrownBy(() -> http.checkedUri("http://169.254.169.254/latest")).hasMessageContaining("不允许");
        assertThatThrownBy(() -> http.checkedUri("file:///etc/passwd")).hasMessageContaining("http");
        assertThatThrownBy(() -> http.checkedUri("http://user:pw@127.0.0.1/")).hasMessageContaining("http");
        assertThat(http.checkedUri("http://127.0.0.1:9380").getPort()).isEqualTo(9380);
    }

    @Test
    void privateNetworkCanBeDisabled() {
        var http = new ExternalKnowledgeHttp(5, false);

        assertThatThrownBy(() -> http.checkedUri("http://10.0.0.5:9380")).hasMessageContaining("内网");
        assertThatThrownBy(() -> http.checkedUri("http://127.0.0.1")).hasMessageContaining("内网");
    }

    @Test
    void joinsPathsWithoutDoubleSlashes() {
        assertThat(ExternalKnowledgeHttp.join("https://ima.qq.com/", "/openapi/x")).isEqualTo("https://ima.qq.com/openapi/x");
    }

    @Test
    void refusesCloudMetadataVariantsAndPlatformInternalPorts() throws Exception {
        var http = new ExternalKnowledgeHttp(5, true);

        for (String metadataUrl : new String[]{
                "http://100.100.100.200/latest/meta-data/",
                "http://100.64.0.1/meta",
                "http://[fd00:ec2::254]/latest/meta-data/",
                "http://[::ffff:169.254.169.254]/latest",
                "http://[64:ff9b::169.254.169.254]/latest",
                "http://metadata.google.internal/computeMetadata/v1/"
        }) {
            assertThatThrownBy(() -> http.checkedUri(metadataUrl))
                    .isInstanceOf(ExternalKnowledgeException.class)
                    .hasMessageContaining("不允许");
        }

        for (int internalPort : new int[]{18601, 18602, 18603, 18604, 18605, 18608}) {
            assertThatThrownBy(() -> http.checkedUri("http://127.0.0.1:" + internalPort + "/internal"))
                    .isInstanceOf(ExternalKnowledgeException.class)
                    .hasMessageContaining("不允许");
            assertThatThrownBy(() -> http.checkedUri("http://192.168.1.20:" + internalPort + "/internal"))
                    .isInstanceOf(ExternalKnowledgeException.class)
                    .hasMessageContaining("不允许");
        }

        // DNS resolving to Alibaba Cloud metadata IP must also be blocked
        InetAddress aliyunMetadata = InetAddress.getByName("100.100.100.200");
        var dnsGuarded = new ExternalKnowledgeHttp(5, true, host -> new InetAddress[]{aliyunMetadata});
        assertThatThrownBy(() -> dnsGuarded.get("http://rebind.attacker.example/api", Map.of()))
                .isInstanceOf(ExternalKnowledgeException.class)
                .hasMessageContaining("不允许");
    }

    @Test
    void pinsSingleDnsResolutionAndBlocksRedirects() throws Exception {
        AtomicInteger targetHits = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ok", exchange -> {
            targetHits.incrementAndGet();
            byte[] out = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().set("Location", "http://169.254.169.254/latest/meta-data/");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.start();
        try {
            AtomicInteger dnsLookups = new AtomicInteger();
            InetAddress loopback = InetAddress.getByName("127.0.0.1");
            InetAddress rebindMetadata = InetAddress.getByName("169.254.169.254");
            var pinnedHttp = new ExternalKnowledgeHttp(5, true, host -> {
                // First resolution returns safe 127.0.0.1; any second resolution would return metadata IP
                return dnsLookups.getAndIncrement() == 0
                        ? new InetAddress[]{loopback}
                        : new InetAddress[]{rebindMetadata};
            });

            int port = server.getAddress().getPort();
            JsonNode result = pinnedHttp.get("http://ragflow.intranet.example:" + port + "/ok", Map.of());
            assertThat(result.path("ok").asBoolean()).isTrue();
            assertThat(dnsLookups.get()).isEqualTo(1);
            assertThat(targetHits.get()).isEqualTo(1);

            var localHttp = new ExternalKnowledgeHttp(5, true);
            assertThatThrownBy(() -> localHttp.get("http://127.0.0.1:" + port + "/redirect", Map.of()))
                    .isInstanceOf(ExternalKnowledgeException.class)
                    .hasMessageContaining("跳转");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void neverEchoesUpstreamErrorResponseBodyOn4xxOr5xx() throws Exception {
        String sensitiveBodyMarker = "INTERNAL_UPSTREAM_SECRET_PAYLOAD_987654";
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/err500", exchange -> {
            byte[] out = ("{\"secret\":\"" + sensitiveBodyMarker + "\"}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(500, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.createContext("/err400", exchange -> {
            byte[] out = ("plain error: " + sensitiveBodyMarker).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(400, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
        try {
            var http = new ExternalKnowledgeHttp(5, true);
            String base = "http://127.0.0.1:" + server.getAddress().getPort();

            assertThatThrownBy(() -> http.get(base + "/err500", Map.of()))
                    .isInstanceOf(ExternalKnowledgeException.class)
                    .hasMessageContaining("HTTP 500")
                    .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(sensitiveBodyMarker));

            assertThatThrownBy(() -> http.get(base + "/err400", Map.of()))
                    .isInstanceOf(ExternalKnowledgeException.class)
                    .hasMessageContaining("HTTP 400")
                    .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(sensitiveBodyMarker));
        } finally {
            server.stop(0);
        }
    }
}
