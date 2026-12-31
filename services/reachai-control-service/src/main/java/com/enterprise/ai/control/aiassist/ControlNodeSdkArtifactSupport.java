package com.enterprise.ai.control.aiassist;

import java.io.IOException;
import java.util.List;
import org.springframework.http.ResponseEntity;

/** A versioned Node npm archive served by Control; the endpoint is not an npm registry. */
public final class ControlNodeSdkArtifactSupport {
    public static final String PACKAGE_NAME = "@reachai/node-sdk";
    public static final String VERSION = SdkReleaseCatalog.current("node").version();
    public static final String FILE_NAME = "reachai-node-sdk-" + VERSION + ".tgz";
    private static final SdkPackage ARTIFACT = new SdkPackage("node", FILE_NAME);

    private ControlNodeSdkArtifactSupport() { }

    public static String downloadUrl(String baseUrl) {
        return ARTIFACT.downloadUrl(baseUrl);
    }

    public static String integritySha256() {
        return ARTIFACT.integritySha256();
    }

    public static ControlAiAssistProjectController.SdkArtifact npmArtifact(String baseUrl) {
        String command = "npm install <verified-tarball-path>/" + FILE_NAME;
        return new ControlAiAssistProjectController.SdkArtifact(
                "npm", "node", PACKAGE_NAME + "@" + VERSION, null, null, PACKAGE_NAME,
                VERSION, "platform-artifact-download", List.of(),
                "Download the npm archive from the platform artifact URL and verify integritySha256 before installation. "
                        + "Install in the business server project; dependencies must come from your approved package source. "
                        + "The download endpoint is not an npm registry.",
                "npm-tarball", downloadUrl(baseUrl), integritySha256(), "fail-closed",
                List.of(FILE_NAME), null, "business-backend-node-project", command, null, null);
    }

    public static ResponseEntity<byte[]> packageResponse(String filename, boolean digestOnly) throws IOException {
        return ARTIFACT.packageResponse(filename, digestOnly);
    }
}
