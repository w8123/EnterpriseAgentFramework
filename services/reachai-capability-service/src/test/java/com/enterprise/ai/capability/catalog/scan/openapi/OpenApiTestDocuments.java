package com.enterprise.ai.capability.catalog.scan.openapi;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class OpenApiTestDocuments {
    private OpenApiTestDocuments() { }

    public static OpenApiHttpApiInventoryExtractor.Result scanDocument(Path file, String contextPath) {
        try {
            return new OpenApiHttpApiInventoryExtractor().scan(
                    file.getFileName().toString(), Files.readString(file), contextPath);
        } catch (IOException ex) {
            throw new AssertionError(ex);
        }
    }
}
