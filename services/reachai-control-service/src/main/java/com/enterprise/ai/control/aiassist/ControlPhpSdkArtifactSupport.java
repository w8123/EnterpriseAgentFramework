package com.enterprise.ai.control.aiassist;

import java.io.IOException;
import java.util.List;
import org.springframework.http.ResponseEntity;

/** A Composer artifact archive served by Control; this endpoint is not a Composer/Packagist repository. */
public final class ControlPhpSdkArtifactSupport {
    public static final String PACKAGE_NAME = "reachai/php-sdk";
    public static final String VERSION = SdkReleaseCatalog.current("php").version();
    public static final String FILE_NAME = "reachai-php-sdk-" + VERSION + ".zip";
    private static final SdkPackage ARTIFACT = new SdkPackage("php", FILE_NAME);

    private ControlPhpSdkArtifactSupport() { }

    public static String downloadUrl(String baseUrl) {
        return ARTIFACT.downloadUrl(baseUrl);
    }

    public static String integritySha256() {
        return ARTIFACT.integritySha256();
    }

    public static ControlAiAssistProjectController.SdkArtifact composerArtifact(String baseUrl) {
        String command = "composer config repositories.reachai artifact ./third_party/reachai && composer require "
                + PACKAGE_NAME + ":" + VERSION;
        return new ControlAiAssistProjectController.SdkArtifact(
                "php", "php", PACKAGE_NAME + ":" + VERSION, null, null, PACKAGE_NAME,
                VERSION, "platform-artifact-download", List.of(),
                "Download the PHP SDK zip and verify integritySha256. Keep the zip unextracted in the business project's "
                        + "third_party/reachai directory and install it through a Composer artifact repository. "
                        + "Projects without Composer may extract it and require reachai-php/autoload.php. "
                        + "The download endpoint is not a Packagist repository.",
                "composer-artifact-zip", downloadUrl(baseUrl), integritySha256(), "fail-closed",
                List.of(FILE_NAME), null, "business-backend-php-project", command, null, null);
    }

    public static ResponseEntity<byte[]> packageResponse(String filename, boolean digestOnly) throws IOException {
        return ARTIFACT.packageResponse(filename, digestOnly);
    }
}
