package com.enterprise.ai.runtime.managed;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.StandardProtocolFamily;
import java.net.URI;
import java.net.UnixDomainSocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;

/**
 * Dependency-free Java 17 Docker Engine API client supporting both Unix domain sockets
 * ({@code unix:///var/run/docker.sock} via JEP 380 {@link UnixDomainSocketAddress}) and
 * restricted HTTP/HTTPS Docker Socket Proxies.
 */
@Component
@ConditionalOnProperty(prefix = "reachai.runtime.managed-executor", name = "sandbox-backend",
        havingValue = "docker")
public class ManagedDockerEngineClient {

    private static final int MAX_REQUEST_BYTES = 2 * 1024 * 1024;
    private static final int MAX_RESPONSE_BYTES = 128 * 1024;

    private final ObjectMapper objectMapper;
    private final Path unixSocketPath;
    private final URI httpBaseUri;
    private final String apiVersionPrefix;
    private final HttpClient httpClient;

    public ManagedDockerEngineClient(ManagedDockerSandboxProperties properties,
                                     ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.apiVersionPrefix = normalizeApiVersion(properties.getApiVersion());
        String endpoint = properties.getApiEndpoint() == null ? "" : properties.getApiEndpoint().trim();
        if (endpoint.startsWith("unix://")) {
            String rawPath = endpoint.substring("unix://".length()).trim();
            if (!StringUtils.hasText(rawPath) || !rawPath.startsWith("/")) {
                throw new IllegalArgumentException("Invalid Docker unix socket path: " + endpoint);
            }
            this.unixSocketPath = Path.of(rawPath);
            this.httpBaseUri = null;
            this.httpClient = null;
        } else if (endpoint.startsWith("http://") || endpoint.startsWith("https://")) {
            URI parsed = URI.create(endpoint);
            if (!StringUtils.hasText(parsed.getHost()) || parsed.getRawQuery() != null || parsed.getRawFragment() != null) {
                throw new IllegalArgumentException("Invalid Docker API HTTP endpoint: " + endpoint);
            }
            this.unixSocketPath = null;
            this.httpBaseUri = parsed;
            this.httpClient = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();
        } else {
            throw new IllegalArgumentException(
                    "Docker apiEndpoint must start with unix://, http://, or https://");
        }
    }

    public void createContainer(String containerName, JsonNode spec) {
        byte[] payload = toJsonBytes(spec);
        DockerResponse res = exchange("POST",
                apiVersionPrefix + "/containers/create?name=" + containerName,
                "application/json",
                payload);
        if (res.status() != 201 && res.status() != 200) {
            throw new DockerApiException(res.status(),
                    res.status() == 409 ? "DOCKER_CONTAINER_CONFLICT" : "DOCKER_CREATE_FAILED");
        }
    }

    public void putArchive(String containerName, String targetPath, Map<String, TarEntry> files) {
        byte[] tarBytes = buildPosixTar(files);
        DockerResponse res = exchange("PUT",
                apiVersionPrefix + "/containers/" + containerName + "/archive?path=" + targetPath,
                "application/x-tar",
                tarBytes);
        if (res.status() != 200) {
            throw new DockerApiException(res.status(), "DOCKER_ARCHIVE_UPLOAD_FAILED");
        }
    }

    public void startContainer(String containerName) {
        DockerResponse res = exchange("POST",
                apiVersionPrefix + "/containers/" + containerName + "/start",
                "application/json",
                new byte[0]);
        if (res.status() != 204 && res.status() != 304 && res.status() != 200) {
            throw new DockerApiException(res.status(), "DOCKER_START_FAILED");
        }
    }

    public boolean isRunning(String containerName) {
        DockerResponse res = exchange("GET",
                apiVersionPrefix + "/containers/" + containerName + "/json",
                null,
                new byte[0]);
        if (res.status() == 404) return false;
        if (res.status() != 200) throw new DockerApiException(res.status(), "DOCKER_INSPECT_FAILED");
        try {
            JsonNode response = objectMapper.readTree(res.body());
            JsonNode running = response == null ? null : response.at("/State/Running");
            if (running == null || !running.isBoolean()) {
                throw new DockerApiException(0, "DOCKER_INSPECT_INVALID");
            }
            return running.booleanValue();
        } catch (IOException invalid) {
            throw new DockerTransportException("DOCKER_INSPECT_INVALID", invalid);
        }
    }

    public void removeContainerForce(String containerName) {
        DockerResponse res = exchange("DELETE",
                apiVersionPrefix + "/containers/" + containerName + "?force=true&v=true",
                null,
                new byte[0]);
        if (res.status() != 204 && res.status() != 200 && res.status() != 404) {
            throw new DockerApiException(res.status(), "DOCKER_REMOVE_FAILED");
        }
    }

    private byte[] toJsonBytes(JsonNode body) {
        try {
            byte[] bytes = objectMapper.writeValueAsBytes(body);
            if (bytes.length > MAX_REQUEST_BYTES) {
                throw new DockerApiException(0, "DOCKER_REQUEST_TOO_LARGE");
            }
            return bytes;
        } catch (IOException ex) {
            throw new DockerApiException(0, "DOCKER_REQUEST_INVALID");
        }
    }

    private DockerResponse exchange(String method, String pathWithQuery, String contentType, byte[] body) {
        if (pathWithQuery == null || !pathWithQuery.startsWith("/")
                || pathWithQuery.contains("..") || pathWithQuery.contains("\r") || pathWithQuery.contains("\n")) {
            throw new IllegalArgumentException("Invalid Docker API path: " + pathWithQuery);
        }
        if (unixSocketPath != null) {
            return exchangeOverUnixSocket(method, pathWithQuery, contentType, body);
        }
        return exchangeOverHttp(method, pathWithQuery, contentType, body);
    }

    private DockerResponse exchangeOverHttp(String method, String pathWithQuery, String contentType, byte[] body) {
        try {
            String base = httpBaseUri.toString();
            while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
            HttpRequest.Builder req = HttpRequest.newBuilder()
                    .uri(URI.create(base + pathWithQuery))
                    .timeout(Duration.ofSeconds(30))
                    .header("Accept", "application/json");
            if (StringUtils.hasText(contentType)) {
                req.header("Content-Type", contentType);
            }
            switch (method) {
                case "GET" -> req.GET();
                case "DELETE" -> req.DELETE();
                case "POST" -> req.POST(HttpRequest.BodyPublishers.ofByteArray(body));
                case "PUT" -> req.PUT(HttpRequest.BodyPublishers.ofByteArray(body));
                default -> throw new IllegalArgumentException("Unsupported HTTP method: " + method);
            }
            HttpResponse<InputStream> response = httpClient.send(
                    req.build(), HttpResponse.BodyHandlers.ofInputStream());
            byte[] responseBytes = readBounded(response.body(), MAX_RESPONSE_BYTES);
            return new DockerResponse(response.statusCode(), responseBytes);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new DockerTransportException("DOCKER_REQUEST_INTERRUPTED", interrupted);
        } catch (IOException io) {
            throw new DockerTransportException("DOCKER_TRANSPORT_FAILED", io);
        }
    }

    private DockerResponse exchangeOverUnixSocket(String method, String pathWithQuery, String contentType, byte[] body) {
        byte[] payload = body == null ? new byte[0] : body;
        StringBuilder head = new StringBuilder();
        head.append(method).append(' ').append(pathWithQuery).append(" HTTP/1.0\r\n");
        head.append("Host: docker\r\n");
        head.append("Accept: application/json\r\n");
        head.append("Connection: close\r\n");
        if (StringUtils.hasText(contentType)) {
            head.append("Content-Type: ").append(contentType).append("\r\n");
        }
        head.append("Content-Length: ").append(payload.length).append("\r\n\r\n");
        byte[] headBytes = head.toString().getBytes(StandardCharsets.US_ASCII);

        try (SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            channel.connect(UnixDomainSocketAddress.of(unixSocketPath));
            writeAll(channel, headBytes);
            if (payload.length > 0) {
                writeAll(channel, payload);
            }
            ByteArrayOutputStream rawResponse = new ByteArrayOutputStream();
            ByteBuffer buf = ByteBuffer.allocate(8192);
            int read;
            while ((read = channel.read(buf)) != -1) {
                if (rawResponse.size() + read > MAX_RESPONSE_BYTES) {
                    throw new DockerApiException(0, "DOCKER_RESPONSE_TOO_LARGE");
                }
                buf.flip();
                byte[] chunk = new byte[buf.remaining()];
                buf.get(chunk);
                rawResponse.write(chunk);
                buf.clear();
            }
            return parseRawHttp1Response(rawResponse.toByteArray());
        } catch (DockerApiException api) {
            throw api;
        } catch (IOException io) {
            throw new DockerTransportException("DOCKER_UNIX_SOCKET_FAILED", io);
        }
    }

    private static void writeAll(SocketChannel channel, byte[] data) throws IOException {
        ByteBuffer buffer = ByteBuffer.wrap(data);
        while (buffer.hasRemaining()) {
            channel.write(buffer);
        }
    }

    static DockerResponse parseRawHttp1Response(byte[] raw) {
        String headerPreview = new String(raw, 0, Math.min(raw.length, 8192), StandardCharsets.ISO_8859_1);
        int headerEnd = headerPreview.indexOf("\r\n\r\n");
        if (headerEnd < 0) {
            throw new DockerApiException(0, "DOCKER_INVALID_HTTP_RESPONSE");
        }
        String statusLine = headerPreview.substring(0, headerPreview.indexOf("\r\n"));
        String[] parts = statusLine.split(" ");
        if (parts.length < 2) {
            throw new DockerApiException(0, "DOCKER_INVALID_STATUS_LINE");
        }
        int status;
        try {
            status = Integer.parseInt(parts[1]);
        } catch (NumberFormatException ex) {
            throw new DockerApiException(0, "DOCKER_INVALID_STATUS_CODE");
        }
        int bodyOffset = headerEnd + 4;
        byte[] body = bodyOffset >= raw.length ? new byte[0] : java.util.Arrays.copyOfRange(raw, bodyOffset, raw.length);
        return new DockerResponse(status, body);
    }

    /** Builds a minimal deterministic POSIX USTAR archive in memory for credential/config injection. */
    static byte[] buildPosixTar(Map<String, TarEntry> entries) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Map.Entry<String, TarEntry> item : entries.entrySet()) {
            String name = item.getKey();
            while (name.startsWith("/")) name = name.substring(1);
            byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
            if (nameBytes.length == 0 || nameBytes.length > 100 || name.contains("..")) {
                throw new IllegalArgumentException("Invalid tar entry path: " + item.getKey());
            }
            TarEntry entry = item.getValue();
            byte[] content = entry.content() == null ? new byte[0] : entry.content();
            byte[] header = new byte[512];
            System.arraycopy(nameBytes, 0, header, 0, nameBytes.length);
            writeOctal(header, 100, 8, entry.mode());
            writeOctal(header, 108, 8, entry.uid());
            writeOctal(header, 116, 8, entry.gid());
            writeOctal(header, 124, 12, content.length);
            writeOctal(header, 136, 12, 1_700_000_000L);
            for (int i = 148; i < 156; i++) header[i] = ' ';
            header[156] = '0';
            byte[] magic = "ustar\0".getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(magic, 0, header, 257, magic.length);
            header[263] = '0';
            header[264] = '0';
            long checksum = 0;
            for (byte b : header) checksum += (b & 0xFF);
            writeChecksum(header, checksum);

            out.writeBytes(header);
            out.writeBytes(content);
            int remainder = content.length % 512;
            if (remainder != 0) {
                out.writeBytes(new byte[512 - remainder]);
            }
        }
        out.writeBytes(new byte[1024]);
        return out.toByteArray();
    }

    private static void writeOctal(byte[] header, int offset, int length, long value) {
        String octal = Long.toOctalString(value);
        int digits = length - 1;
        String padded = "0".repeat(Math.max(0, digits - octal.length())) + octal;
        byte[] bytes = padded.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(bytes, 0, header, offset, Math.min(digits, bytes.length));
        header[offset + digits] = 0;
    }

    private static void writeChecksum(byte[] header, long checksum) {
        String octal = Long.toOctalString(checksum);
        String padded = "0".repeat(Math.max(0, 6 - octal.length())) + octal;
        byte[] bytes = padded.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(bytes, 0, header, 148, 6);
        header[154] = 0;
        header[155] = ' ';
    }

    private static byte[] readBounded(InputStream input, int limit) throws IOException {
        try (InputStream stream = input) {
            byte[] chunk = stream.readNBytes(limit + 1);
            if (chunk.length > limit) {
                throw new DockerApiException(0, "DOCKER_RESPONSE_TOO_LARGE");
            }
            return chunk;
        }
    }

    private static String normalizeApiVersion(String raw) {
        String trimmed = raw == null || raw.isBlank() ? "v1.43" : raw.trim().toLowerCase(Locale.ROOT);
        while (trimmed.startsWith("/")) trimmed = trimmed.substring(1);
        if (!trimmed.matches("v[0-9]+\\.[0-9]+")) {
            throw new IllegalArgumentException("Invalid Docker API version: " + raw);
        }
        return "/" + trimmed;
    }

    public record TarEntry(byte[] content, int mode, int uid, int gid) {
    }

    record DockerResponse(int status, byte[] body) {
    }

    public static class DockerApiException extends RuntimeException {
        private final int status;

        public DockerApiException(int status, String code) {
            super(code);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    public static class DockerTransportException extends RuntimeException {
        public DockerTransportException(String code, Throwable cause) {
            super(code, cause);
        }
    }
}
