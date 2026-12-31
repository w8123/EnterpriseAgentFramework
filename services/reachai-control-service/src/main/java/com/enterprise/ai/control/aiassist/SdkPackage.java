package com.enterprise.ai.control.aiassist;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;

/** A single classpath package, pinned by both its adjacent digest and the SDK release catalog. */
record SdkPackage(String language, String fileName) {
    String downloadUrl(String baseUrl) {
        String root = StringUtils.hasText(baseUrl) ? baseUrl.replaceAll("/+$", "") : "";
        return root + "/api/ai-assist/artifacts/" + language + "-sdk/" + fileName;
    }

    String integritySha256() {
        try {
            byte[] bytes = loadVerified();
            return bytes == null ? null : sha256(bytes);
        } catch (IOException ex) {
            return null;
        }
    }

    ResponseEntity<byte[]> packageResponse(String filename, boolean digestOnly) throws IOException {
        if (!StringUtils.hasText(filename) || !filename.matches("^[A-Za-z0-9._-]+$")) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
        }
        if (!fileName.equals(filename)) return ResponseEntity.notFound().build();
        byte[] bytes = loadVerified();
        if (bytes == null) return ResponseEntity.notFound().build();
        if (digestOnly) {
            byte[] digest = (sha256(bytes) + "\n").getBytes(StandardCharsets.UTF_8);
            return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).contentLength(digest.length).body(digest);
        }
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                .filename(fileName, StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.APPLICATION_OCTET_STREAM).contentLength(bytes.length).body(bytes);
    }

    private byte[] loadVerified() throws IOException {
        String path = "ai-assist/artifacts/" + language + "-sdk/" + fileName;
        byte[] bytes = loadVerified(new ClassPathResource(path), new ClassPathResource(path + ".sha256"));
        return SdkReleaseCatalog.matches(language, fileName, bytes) ? bytes : null;
    }

    static byte[] loadVerified(Resource packageResource, Resource hashResource) throws IOException {
        if (!packageResource.exists() || !hashResource.exists()) return null;
        byte[] bytes;
        String declared;
        try (var in = packageResource.getInputStream()) { bytes = in.readAllBytes(); }
        try (var in = hashResource.getInputStream()) { declared = new String(in.readAllBytes(), StandardCharsets.UTF_8).trim(); }
        if (!declared.matches("[0-9a-f]{64}") || !MessageDigest.isEqual(
                declared.getBytes(StandardCharsets.US_ASCII), sha256(bytes).getBytes(StandardCharsets.US_ASCII))) return null;
        return bytes;
    }

    private static String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException("SHA-256 unavailable", ex); }
    }
}
