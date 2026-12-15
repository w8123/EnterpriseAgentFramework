package com.enterprise.ai.runtime.sandbox;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/** Limit an optional private trust anchor to the OpenSandbox HTTP clients. */
final class OpenSandboxHttpClient {
    private OpenSandboxHttpClient() {}

    static HttpClient create(SkillSandboxProperties properties, Duration connectTimeout) {
        var builder = HttpClient.newBuilder().connectTimeout(connectTimeout);
        String file = properties.openSandboxCaFile();
        if ("opensandbox".equals(properties.backend()) && file != null && !file.isBlank()) {
            builder.sslContext(trustContext(Path.of(file.trim())));
        }
        return builder.build();
    }

    static SSLContext trustContext(Path file) {
        try (var stream = Files.newInputStream(file)) {
            var anchors = KeyStore.getInstance(KeyStore.getDefaultType());
            anchors.load(null, null);
            var certificates = CertificateFactory.getInstance("X.509").generateCertificates(stream);
            if (certificates.isEmpty()) throw new GeneralSecurityException("Missing X.509 certificate");
            int index = 0;
            for (var certificate : certificates) anchors.setCertificateEntry("osb-" + index++, certificate);
            var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init(anchors);
            var context = SSLContext.getInstance("TLS");
            context.init(null, trust.getTrustManagers(), null);
            return context;
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalStateException("Cannot load REACHAI_OPENSANDBOX_CA_FILE", e);
        }
    }
}
