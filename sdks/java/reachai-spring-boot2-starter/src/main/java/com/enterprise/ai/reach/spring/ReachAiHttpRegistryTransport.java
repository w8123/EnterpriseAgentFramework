package com.enterprise.ai.reach.spring;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;

public class ReachAiHttpRegistryTransport implements ReachAiRegistryTransport {

    private static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private int connectTimeoutMs = 5000;
    private int readTimeoutMs = 120000;

    @Override
    public String exchange(String method, String url, Map<String, String> headers, Object body) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        // Signed headers are scoped to this endpoint; never forward them to a redirect target.
        connection.setInstanceFollowRedirects(false);
        connection.setRequestMethod(method);
        connection.setConnectTimeout(connectTimeoutMs);
        connection.setReadTimeout(readTimeoutMs);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("Content-Type", "application/json;charset=UTF-8");
        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getValue() != null) {
                    connection.setRequestProperty(entry.getKey(), entry.getValue());
                }
            }
        }
        if (body != null) {
            connection.setDoOutput(true);
            // Body-bound project signatures must be calculated over the exact
            // bytes put on the wire. Existing registry calls still pass POJOs.
            byte[] bytes = body instanceof byte[]
                    ? (byte[]) body
                    : objectMapper.writeValueAsBytes(body);
            OutputStream output = connection.getOutputStream();
            try {
                output.write(bytes);
            } finally {
                output.close();
            }
        }
        int status = connection.getResponseCode();
        if (status >= 300 && status < 400) {
            connection.disconnect();
            throw new IOException("ReachAI registry request failed: status=" + status + " redirect rejected");
        }
        if (status >= 400) {
            String diagnostic = connection.getHeaderField(ReachAiRegistryHttpException.DIAGNOSTIC_HEADER);
            connection.disconnect();
            throw new ReachAiRegistryHttpException(status, diagnostic);
        }
        return read(connection.getInputStream());
    }

    public void setConnectTimeoutMs(int connectTimeoutMs) {
        if (connectTimeoutMs < 1 || connectTimeoutMs > 30000) {
            throw new IllegalArgumentException("ReachAI registry connect-timeout-ms must be between 1 and 30000");
        }
        this.connectTimeoutMs = connectTimeoutMs;
    }

    public void setReadTimeoutMs(int readTimeoutMs) {
        if (readTimeoutMs < 1 || readTimeoutMs > 240000) {
            throw new IllegalArgumentException("ReachAI registry read-timeout-ms must be between 1 and 240000");
        }
        this.readTimeoutMs = readTimeoutMs;
    }

    private String read(InputStream input) throws IOException {
        if (input == null) {
            return "";
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        int n;
        try {
            while ((n = input.read(chunk)) >= 0) {
                if (n > MAX_RESPONSE_BYTES - buffer.size()) {
                    throw new IOException("ReachAI registry response too large");
                }
                buffer.write(chunk, 0, n);
            }
        } finally {
            input.close();
        }
        return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
    }
}
