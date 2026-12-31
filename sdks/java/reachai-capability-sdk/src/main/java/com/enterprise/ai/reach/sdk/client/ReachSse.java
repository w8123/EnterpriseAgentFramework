package com.enterprise.ai.reach.sdk.client;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.BiConsumer;

final class ReachSse {
    private ReachSse() {
    }

    interface ErrorHandler {
        IOException failure(int status, InputStream errorStream) throws IOException;
    }

    static void post(String url, Map<String, String> headers, byte[] body, int timeoutMillis,
                     BiConsumer<String, String> consumer, ErrorHandler errorHandler) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(timeoutMillis);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(body.length);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept", "text/event-stream");
            headers.forEach(connection::setRequestProperty);
            try (OutputStream stream = connection.getOutputStream()) {
                stream.write(body);
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                throw errorHandler.failure(status, connection.getErrorStream());
            }
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
                String eventName = "message";
                StringBuilder data = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty()) {
                        if (data.length() > 0) {
                            consumer.accept(eventName, data.toString());
                            data.setLength(0);
                        }
                        eventName = "message";
                        continue;
                    }
                    if (line.startsWith(":")) {
                        continue;
                    }
                    if (line.startsWith("event:")) {
                        eventName = line.substring(6).trim();
                    } else if (line.startsWith("data:")) {
                        if (data.length() > 0) data.append('\n');
                        String piece = line.substring(5);
                        data.append(piece.startsWith(" ") ? piece.substring(1) : piece);
                    }
                }
                if (data.length() > 0) {
                    consumer.accept(eventName, data.toString());
                }
            }
        } finally {
            connection.disconnect();
        }
    }
}
