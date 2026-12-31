package com.enterprise.ai.control.aiassist;

import java.io.IOException;
import java.util.List;
import org.springframework.http.ResponseEntity;

/** A versioned Python wheel served by Control; it is not a Python package index. */
public final class ControlPythonSdkArtifactSupport {
    public static final String PACKAGE_NAME = "reachai-fastapi";
    public static final String VERSION = SdkReleaseCatalog.current("python").version();
    public static final String FILE_NAME = "reachai_fastapi-" + VERSION + "-py3-none-any.whl";
    private static final SdkPackage ARTIFACT = new SdkPackage("python", FILE_NAME);

    private ControlPythonSdkArtifactSupport() { }

    public static String downloadUrl(String baseUrl) {
        return ARTIFACT.downloadUrl(baseUrl);
    }

    public static String integritySha256() {
        return ARTIFACT.integritySha256();
    }

    public static ControlAiAssistProjectController.SdkArtifact wheelArtifact(String baseUrl) {
        String command = "python -m pip install <verified-wheel-path>/" + FILE_NAME;
        return new ControlAiAssistProjectController.SdkArtifact(
                "python", "python", PACKAGE_NAME + "==" + VERSION, null, null, PACKAGE_NAME,
                VERSION, "platform-artifact-download", List.of(),
                "Download the wheel from the platform artifact URL and verify integritySha256 before installation. "
                        + "Install into the application's Python environment; dependencies must be available from your approved package source. "
                        + "The download endpoint is not a Python package index.",
                "python-wheel", downloadUrl(baseUrl), integritySha256(), "fail-closed",
                List.of(FILE_NAME), null, "business-backend-python-project", command, null, null);
    }

    public static ResponseEntity<byte[]> packageResponse(String filename, boolean digestOnly) throws IOException {
        return ARTIFACT.packageResponse(filename, digestOnly);
    }
}
