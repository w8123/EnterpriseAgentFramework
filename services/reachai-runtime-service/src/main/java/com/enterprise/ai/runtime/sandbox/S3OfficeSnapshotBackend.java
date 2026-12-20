package com.enterprise.ai.runtime.sandbox;

import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.errors.ErrorResponseException;
import java.io.ByteArrayInputStream;
import java.util.Map;
import java.util.regex.Pattern;

public final class S3OfficeSnapshotBackend implements OfficeSnapshotBackend {
    private static final int MAX_BYTES = 36 * 1024 * 1024;
    private static final Pattern KEY_PATTERN = Pattern.compile("\\A[0-9a-f]{64}\\z");
    private static final Pattern ETAG_PATTERN = Pattern.compile("\\A[\\x21\\x23-\\x7e]+\\z");
    private final MinioClient client;
    private final String bucket;

    public S3OfficeSnapshotBackend(MinioClient client, String bucket) {
        if (client == null || bucket == null || bucket.isBlank()) {
            throw new IllegalStateException("Invalid S3 backend configuration");
        }
        this.client = client;
        this.bucket = bucket;
    }

    @Override
    public Revision read(String key) {
        String objectName = toObjectName(key);
        try (GetObjectResponse response = client.getObject(
                GetObjectArgs.builder().bucket(bucket).object(objectName).build())) {
            String version = parseEtag(response.headers().get("ETag"));
            byte[] payload = response.readNBytes(MAX_BYTES);
            if (payload.length == 0 || response.read() != -1) {
                throw new IllegalStateException("Snapshot size out of bounds");
            }
            return new Revision(payload, version);
        } catch (IllegalStateException exception) {
            throw exception;
        } catch (Exception exception) {
            if (exception instanceof ErrorResponseException error && error.errorResponse() != null
                    && "NoSuchKey".equals(error.errorResponse().code())) {
                return new Revision(null, null);
            }
            throw new IllegalStateException("Snapshot read failed", exception);
        }
    }

    @Override
    public boolean compareAndSet(String key, String expectedVersion, byte[] data) {
        String objectName = toObjectName(key);
        if (data == null || data.length == 0 || data.length > MAX_BYTES) {
            throw new IllegalStateException("Snapshot size out of bounds");
        }
        Map<String, String> headers = expectedVersion == null ? Map.of("If-None-Match", "*")
                : Map.of("If-Match", "\"" + parseEtag(expectedVersion) + "\"");
        try {
            client.putObject(PutObjectArgs.builder().bucket(bucket).object(objectName)
                    .contentType("application/json").headers(headers)
                    .stream(new ByteArrayInputStream(data), data.length, MAX_BYTES).build());
            return true;
        } catch (Exception exception) {
            if (exception instanceof ErrorResponseException error) {
                String code = error.errorResponse() != null ? error.errorResponse().code() : null;
                int status = error.response() != null ? error.response().code() : 0;
                if ("PreconditionFailed".equals(code) || "ConditionalRequestConflict".equals(code)
                        || "Conflict".equals(code) || status == 409 || (status == 412 && code == null)) {
                    return false;
                }
            }
            throw new IllegalStateException("Snapshot write failed", exception);
        }
    }

    private static String toObjectName(String key) {
        if (key == null || !KEY_PATTERN.matcher(key).matches()) {
            throw new IllegalStateException("Invalid snapshot key");
        }
        return "reachai-office/v1/" + key + ".json";
    }

    private static String parseEtag(String rawValue) {
        String trimmed = rawValue == null ? "" : rawValue.trim();
        String unquoted = trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")
                ? trimmed.substring(1, trimmed.length() - 1) : trimmed;
        if (trimmed.regionMatches(true, 0, "W/", 0, 2)
                || "*".equals(unquoted) || !ETAG_PATTERN.matcher(unquoted).matches()) {
            throw new IllegalStateException("Invalid ETag");
        }
        return unquoted;
    }
}
