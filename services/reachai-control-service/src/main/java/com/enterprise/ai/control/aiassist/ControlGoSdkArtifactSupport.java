package com.enterprise.ai.control.aiassist;

import java.io.IOException;
import java.util.List;
import org.springframework.http.ResponseEntity;

/** A source archive served by Control; this endpoint is not a Go module proxy. */
public final class ControlGoSdkArtifactSupport {
    public static final String PACKAGE_NAME = "github.com/w8123/EnterpriseAgentFramework/reachai-go/v2";
    public static final String VERSION = SdkReleaseCatalog.current("go").version();
    public static final String FILE_NAME = "reachai-go-sdk-" + VERSION + ".zip";
    private static final SdkPackage ARTIFACT = new SdkPackage("go", FILE_NAME);

    private ControlGoSdkArtifactSupport() { }

    public static String downloadUrl(String baseUrl) {
        return ARTIFACT.downloadUrl(baseUrl);
    }

    public static String integritySha256() {
        return ARTIFACT.integritySha256();
    }

    public static ControlAiAssistProjectController.SdkArtifact sourceArtifact(String baseUrl) {
        String command = "go mod edit -require=" + PACKAGE_NAME + "@v" + VERSION
                + " -replace=" + PACKAGE_NAME + "=./third_party/reachai-go";
        return new ControlAiAssistProjectController.SdkArtifact(
                "go", "go", PACKAGE_NAME + "@v" + VERSION, null, null, PACKAGE_NAME,
                VERSION, "platform-artifact-download", List.of(),
                "Download the Go source archive and verify integritySha256 before extraction. "
                        + "Extract reachai-go into the business project's third_party directory, then use a local module replacement. "
                        + "The download endpoint is not a Go module proxy.",
                "go-source-zip", downloadUrl(baseUrl), integritySha256(), "fail-closed",
                List.of(FILE_NAME), null, "business-backend-go-project", command, null, null);
    }

    public static ResponseEntity<byte[]> packageResponse(String filename, boolean digestOnly) throws IOException {
        return ARTIFACT.packageResponse(filename, digestOnly);
    }
}
