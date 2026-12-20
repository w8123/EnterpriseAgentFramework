package com.enterprise.ai.reach.sdk.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.function.Supplier;

/** JSON transport for explicitly published assets. Credentials are obtained for each request. */
final class PublicationHttp {
    static final ObjectMapper JSON = new ObjectMapper();

    private final URI endpoint;
    private final String credentialHeader;
    private final Supplier<String> credential;

    PublicationHttp(URI endpoint, String credentialHeader, Supplier<String> credential) {
        if (endpoint == null || endpoint.getHost() == null || endpoint.getUserInfo() != null
                || endpoint.getQuery() != null || endpoint.getFragment() != null
                || !("http".equalsIgnoreCase(endpoint.getScheme()) || "https".equalsIgnoreCase(endpoint.getScheme()))) {
            throw new IllegalArgumentException("Expected an HTTP(S) publication endpoint without credentials or query");
        }
        String url = endpoint.toASCIIString();
        this.endpoint = URI.create(url.endsWith("/") ? url : url + "/");
        this.credentialHeader = credentialHeader;
        this.credential = java.util.Objects.requireNonNull(credential, "credential");
    }

    JsonNode request(String path, String versionHeader, String version, String accept, ObjectNode body) throws IOException {
        String value = credential.get();
        if (value == null || value.trim().isEmpty() || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("Missing or invalid publication credential");
        }
        HttpURLConnection http = (HttpURLConnection) endpoint.resolve(path).toURL().openConnection();
        try {
            http.setInstanceFollowRedirects(false);
            http.setConnectTimeout(10000);
            http.setReadTimeout(60000);
            http.setRequestProperty(credentialHeader, "Authorization".equals(credentialHeader) ? "Bearer " + value : value);
            http.setRequestProperty(versionHeader, version);
            http.setRequestProperty("Accept", accept);
            if (body != null) {
                byte[] payload = JSON.writeValueAsBytes(body);
                http.setRequestMethod("POST");
                http.setDoOutput(true);
                http.setFixedLengthStreamingMode(payload.length);
                http.setRequestProperty("Content-Type", "application/json");
                try (OutputStream stream = http.getOutputStream()) { stream.write(payload); }
            }
            int status = http.getResponseCode();
            if (status == 400 && body != null && ReachAiPublishedTools.WORKFLOW_CALL.equals(body.path("method").asText())) {
                // Older Control versions return HTTP 400 with JSON-RPC -32601 for this extension.
                try (InputStream error = http.getErrorStream()) {
                    if (error != null) {
                        JsonNode response = JSON.readTree(error);
                        if (response != null && body.path("id").equals(response.path("id"))
                                && "2.0".equals(response.path("jsonrpc").asText())
                                && response.path("error").path("code").asInt() == -32601) return response;
                    }
                }
            }
            if (status < 200 || status >= 300) throw new IOException("ReachAI publication returned HTTP " + status);
            try (InputStream stream = http.getInputStream()) {
                JsonNode response = JSON.readTree(stream);
                if (response == null || !response.isObject()) throw new IOException("Expected a JSON response object");
                return response;
            }
        } finally {
            http.disconnect();
        }
    }
}
