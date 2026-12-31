package com.enterprise.ai.capability.catalog.scan.openapi;

import static com.enterprise.ai.capability.catalog.scan.openapi.OpenApiTestDocuments.scanDocument;
import com.enterprise.ai.capability.catalog.scan.openapi.OpenApiHttpApiInventoryExtractor.Result;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenApiHttpApiInventoryExtractorTest {

    @Test void operationTagsAreClassificationMetadataAndDoNotChangeHttpSourceRevision(@TempDir Path directory) throws Exception {
        Path source = directory.resolve("dictionary.yaml");
        String spec = """
                openapi: 3.0.3
                info: {title: Dictionary, version: '1'}
                paths:
                  /dictionary:
                    get:
                      tags: [字典查询, 基础数据]
                      responses: {'200': {description: OK}}
                """;
        Files.writeString(source, spec);
        var first = scanDocument(source, "").operations().get(0);
        assertEquals(List.of("字典查询", "基础数据"), first.businessGroups());
        Files.writeString(source, spec.replace("字典查询", "字典统计"));
        var changed = scanDocument(source, "").operations().get(0);
        assertEquals(List.of("字典统计", "基础数据"), changed.businessGroups());
        assertEquals(first.sourceKey(), changed.sourceKey()); assertEquals(first.sourceRevision(), changed.sourceRevision());
    }

    @Test
    void scannedDocumentKeepsOperationsAndSourcePointers() {
        var inventory = scanDocument(scannerResource("openapi/legacy-crm-openapi.yaml"), "/api");
        assertEquals(2, inventory.operations().size());
        var query = operation(inventory, "GET");
        assertEquals("legacy-crm-openapi.yaml#/paths/~1customer~1search/get", query.sourceLocation());
        assertEquals("keyword", query.parameters().get(0).name());
        assertEquals("QUERY", query.parameters().get(0).location());
        var create = operation(inventory, "POST");
        assertNotNull(create.requestBody());
        assertEquals("BODY", create.requestBody().location());
    }

    @Test
    void emitsCompleteOpenApiThreeInventoryWithReferencesAllParameterLocationsAndSecurity(@TempDir Path tempDir)
            throws Exception {
        Path spec = tempDir.resolve("contracts/orders.yaml");
        Files.createDirectories(spec.getParent());
        Files.writeString(spec, """
                openapi: 3.0.3
                info: { title: Orders, version: '1' }
                servers:
                  - url: https://ignored.example/saved-context
                security:
                  - ApiKeyAuth: []
                paths:
                  /orders/{id}:
                    parameters:
                      - $ref: '#/components/parameters/OrderId'
                    get:
                      operationId: findOrder
                      responses:
                        '200':
                          $ref: '#/components/responses/OrderResponse'
                    post:
                      operationId: createOrder
                      security: []
                      parameters:
                        - name: id
                          in: path
                          required: true
                          schema: { type: string }
                        - name: page
                          in: query
                          required: false
                          schema: { type: integer }
                        - name: X-Trace
                          in: header
                          required: false
                          schema: { type: string, default: test-only-openapi-secret-should-not-appear }
                        - name: locale
                          in: cookie
                          required: false
                          schema: { type: string }
                      requestBody: { $ref: '#/components/requestBodies/CreateOrder' }
                      responses:
                        '201':
                          content:
                            application/json: { schema: { $ref: '#/components/schemas/Order' } }
                            application/vnd.orders+json: { schema: { $ref: '#/components/schemas/Order' } }
                        default:
                          content:
                            text/plain: { schema: { type: string } }
                components:
                  parameters:
                    OrderId:
                      name: id
                      in: path
                      required: true
                      schema: { type: integer }
                  responses:
                    OrderResponse:
                      content:
                        application/json: { schema: { $ref: '#/components/schemas/Order' } }
                  securitySchemes:
                    ApiKeyAuth: { $ref: '#/components/securitySchemes/SharedApiKey' }
                    SharedApiKey: { type: apiKey, in: header, name: X-API-Key }
                  requestBodies:
                    CreateOrder:
                      required: true
                      content:
                        application/json: { schema: { $ref: '#/components/schemas/OrderInput' } }
                        application/vnd.orders+json: { schema: { $ref: '#/components/schemas/OrderInput' } }
                  schemas:
                    OrderInput:
                      type: object
                      required: [quantity]
                      properties:
                        quantity: { type: integer }
                        reference: { type: string }
                    Order:
                      type: object
                      properties:
                        id: { type: integer }
                        state: { type: string }
                """);

        String project = "/saved-context";
        Result manifest = scanDocument(spec, project);

        assertTrue(manifest.complete());
        assertEquals(2, manifest.operations().size());
        HttpApiOperation get = operation(manifest, "GET");
        HttpApiOperation post = operation(manifest, "POST");
        assertEquals("orders.yaml#/paths/~1orders~1{id}/get", get.sourceLocation());
        assertTrue(get.sourceKey().startsWith("openapi:orders.yaml:"));
        assertEquals("REQUIRED", get.authenticationState());
        assertEquals(List.of("API_KEY:ApiKeyAuth"), get.authenticationSchemes());
        assertEquals(List.of("X-API-Key"), get.requiredHeaderNames());
        assertEquals("NONE", post.authenticationState());
        assertEquals(List.of("COOKIE", "HEADER", "PATH", "QUERY"),
                post.parameters().stream().map(HttpApiOperation.Parameter::location).toList());
        assertEquals("string", post.parameters().stream()
                .filter(parameter -> "PATH".equals(parameter.location()) && "id".equals(parameter.name()))
                .findFirst().orElseThrow().schema().path("type").asText(),
                "operation parameters override the matching path-level (in,name) parameter");
        assertTrue(post.requestBody().required());
        assertEquals(List.of("application/json", "application/vnd.orders+json"), post.requestBody().contentTypes());
        assertEquals("integer", post.requestBody().schema().path("properties").path("quantity").path("type").asText());
        assertEquals(List.of("201", "DEFAULT"), post.responses().stream()
                .map(HttpApiOperation.Response::status).toList());
        assertFalse(new ObjectMapper().writeValueAsString(manifest)
                .contains("test-only-openapi-secret-should-not-appear"));

        Files.writeString(spec, Files.readString(spec).replace("createOrder", "renamedOperationOnly"));
        HttpApiOperation renamed = operation(scanDocument(spec, project), "POST");
        assertEquals(post.sourceKey(), renamed.sourceKey());
        assertEquals(post.sourceRevision(), renamed.sourceRevision());

        Files.writeString(spec, Files.readString(spec).replace("ignored.example", "other.example"));
        HttpApiOperation differentBaseUrl = operation(scanDocument(spec, "/saved-context"), "POST");
        assertEquals(post.sourceKey(), differentBaseUrl.sourceKey());
        assertEquals(post.sourceRevision(), differentBaseUrl.sourceRevision(),
                "server host/base URL is never an API identity or source revision fact");
    }

    @Test
    void keepsProvableFactsButMakesRemoteRefsMediaDifferencesComplexSecurityAndUnknownMethodsPartial(
            @TempDir Path tempDir) throws Exception {
        String fakeSecret = "test-only-openapi-secret-should-never-serialize";
        Path spec = tempDir.resolve("unsafe.json");
        Files.writeString(spec, """
                {
                  "openapi": "3.0.3",
                  "info": {"title": "Unsafe", "version": "1"},
                  "paths": {
                    "/safe": {"get": {"responses": {"200": {"content": {"application/json": {"schema": {"type": "object"}}}}}}},
                    "/remote": {"get": {"parameters": [{"$ref": "https://example.invalid/parameter.json"}], "responses": {"200": {}}}},
                    "/media": {"post": {"requestBody": {"content": {"application/json": {"schema": {"type": "object"}}, "text/plain": {"schema": {"type": "string"}}}}, "responses": {"200": {}}}},
                    "/security": {"get": {"security": [{"a": []}, {"b": []}], "responses": {"200": {}}}},
                    "/optional": {"get": {"security": [{}, {"a": []}], "responses": {"200": {}}}},
                    "/scoped": {"get": {"security": [{"oauth": ["read"]}], "responses": {"200": {}}}},
                    "/sensitive": {"get": {"description": "%s", "parameters": [{"name": "Authorization", "in": "header", "schema": {"type": "string", "default": "%s", "enum": ["%s"]}}], "responses": {"200": {}}}},
                    "/composition": {"get": {"responses": {"200": {"content": {"application/json": {"schema": {"allOf": [{"type": "object"}]}}}}}}},
                    "/serialized": {"get": {"parameters": [{"name": "filter", "in": "query", "style": "deepObject", "schema": {"type": "object"}}], "responses": {"200": {}}}},
                    "/encoded": {"post": {"requestBody": {"content": {"multipart/form-data": {"schema": {"type": "object"}, "encoding": {"file": {"contentType": "image/png"}}}}}, "responses": {"200": {}}}},
                    "/missing": {"get": {"responses": {"200": {"$ref": "#/components/responses/Missing"}}}},
                    "/cycle": {"get": {"responses": {"200": {"content": {"application/json": {"schema": {"$ref": "#/components/schemas/Loop"}}}}}}},
                    "/unknown": {"connect": {"responses": {"200": {}}}}
                  },
                  "components": {
                    "schemas": {"Loop": {"$ref": "#/components/schemas/Loop"}},
                    "securitySchemes": {
                      "a": {"type": "apiKey", "in": "header", "name": "X-A"},
                      "b": {"type": "apiKey", "in": "header", "name": "X-B"},
                      "oauth": {"type": "oauth2", "flows": {"clientCredentials": {"tokenUrl": "https://example.invalid/token", "scopes": {"read": "Read"}}}}
                    }
                  }
                }
                """.formatted(fakeSecret, fakeSecret, fakeSecret));

        Result manifest = scanDocument(spec, "");

        assertFalse(manifest.complete());
        assertEquals(1, manifest.operations().size());
        assertEquals("/safe", manifest.operations().get(0).endpointPath());
        assertEquals("UNKNOWN", manifest.operations().get(0).authenticationState());
        assertFalse(new ObjectMapper().writeValueAsString(manifest).contains(fakeSecret));
    }

    @Test
    void inventoriesAllEightSupportedHttpMethods(@TempDir Path tempDir) throws Exception {
        Path spec = tempDir.resolve("verbs.yaml");
        Files.writeString(spec, """
                openapi: 3.0.3
                info: { title: Verbs, version: '1' }
                paths:
                  /verbs:
                    delete: { responses: { '204': {} } }
                    get: { responses: { '200': {} } }
                    head: { responses: { '204': {} } }
                    options: { responses: { '200': {} } }
                    patch: { responses: { '200': {} } }
                    post: { responses: { '201': {} } }
                    put: { responses: { '200': {} } }
                    trace: { responses: { '200': {} } }
                """);

        Result manifest = scanDocument(spec, "");

        assertTrue(manifest.complete());
        assertEquals(List.of("DELETE", "GET", "HEAD", "OPTIONS", "PATCH", "POST", "PUT", "TRACE"),
                manifest.operations().stream().map(HttpApiOperation::httpMethod).sorted().toList());
        assertEquals("READ_ONLY", operation(manifest, "TRACE").sideEffect());
        assertEquals("IRREVERSIBLE", operation(manifest, "DELETE").sideEffect());
        assertEquals("REVIEW_REQUIRED", operation(manifest, "GET").sideEffect());
    }

    @Test
    void blocksMutatingReadEvenWhenAnExtensionClaimsItIsSafe(@TempDir Path tempDir) throws Exception {
        Path spec = tempDir.resolve("effects.yaml");
        Files.writeString(spec, """
                openapi: 3.0.3
                info: { title: Effects, version: '1' }
                paths:
                  /items/deleteById:
                    get: { x-reachai-side-effect: READ_ONLY, responses: { '200': {} } }
                  /items:
                    post: { x-reachai-side-effect: READ_ONLY, responses: { '200': {} } }
                """);
        Result result = scanDocument(spec, "");
        assertTrue(result.complete());
        assertEquals("REVIEW_REQUIRED", operation(result, "GET").sideEffect());
        assertEquals("READ_ONLY", operation(result, "POST").sideEffect());
    }

    @Test
    void multiSchemeHeaderAssociationMustNotBeConsideredComparable(@TempDir Path tempDir) throws Exception {
        Path spec = tempDir.resolve("auth.yaml");
        String project = "";

        writeHeaderAssociationSpec(spec, "X-A", "X-B");
        Result first = scanDocument(spec, project);
        writeHeaderAssociationSpec(spec, "X-B", "X-A");
        Result swapped = scanDocument(spec, project);

        assertFalse(first.complete());
        assertFalse(swapped.complete());
        assertEquals(4, first.operations().size());
        assertEquals(4, swapped.operations().size());
        assertTrue(first.operations().stream().noneMatch(item -> "/multi".equals(item.endpointPath())));
        assertTrue(swapped.operations().stream().noneMatch(item -> "/multi".equals(item.endpointPath())));

        HttpApiOperation single = operationAtPath(first, "/single");
        assertEquals("REQUIRED", single.authenticationState());
        assertEquals(List.of("API_KEY:onlyKey"), single.authenticationSchemes());
        assertEquals(List.of("X-Only"), single.requiredHeaderNames());
        assertEquals("REQUIRED", operationAtPath(first, "/http").authenticationState());
        assertEquals(List.of("HTTP:bearer:bearerAuth"),
                operationAtPath(first, "/http").authenticationSchemes());
        assertEquals(List.of("Authorization"),
                operationAtPath(first, "/http").requiredHeaderNames());
        assertEquals("NONE", operationAtPath(first, "/none").authenticationState());
        assertEquals("UNKNOWN", operationAtPath(first, "/unknown").authenticationState());
        assertEquals(single.sourceKey(), operationAtPath(swapped, "/single").sourceKey());
        assertEquals(single.sourceRevision(), operationAtPath(swapped, "/single").sourceRevision());
    }

    @Test
    void treatsIncompatibleOrTemplatedServersAsPartialInsteadOfChangingSavedScope(@TempDir Path tempDir)
            throws Exception {
        Path spec = tempDir.resolve("server.yaml");
        Files.writeString(spec, """
                openapi: 3.0.3
                info: { title: Server, version: '1' }
                servers:
                  - url: https://api.example/not-the-saved-context
                paths:
                  /orders:
                    get: { responses: { '200': {} } }
                """);

        Result incompatible = scanDocument(spec, "/saved-context");
        assertTrue(incompatible.operations().isEmpty());
        assertFalse(incompatible.complete());

        Files.writeString(spec, Files.readString(spec).replace("https://api.example/not-the-saved-context",
                "https://{tenant}.example/{basePath}"));
        Result templated = scanDocument(spec, "/saved-context");
        assertTrue(templated.operations().isEmpty());
        assertFalse(templated.complete());
    }

    @Test
    void treatsSwaggerTwoAndUnknownSpecsAsPartialRatherThanRemovalInventories(@TempDir Path tempDir)
            throws Exception {
        Path swagger = tempDir.resolve("legacy.json");
        Files.writeString(swagger, """
                {"swagger":"2.0","info":{"title":"Legacy","version":"1"},"paths":{"/legacy":{"get":{"responses":{"200":{"description":"ok"}}}}}}
                """);
        Result legacy = scanDocument(swagger, "");
        assertEquals(List.of(), legacy.operations());
        assertFalse(legacy.complete());

        Path unknown = tempDir.resolve("unknown-version.json");
        Files.writeString(unknown, """
                {"openapi":"3.not-a-version","info":{"title":"Unknown","version":"1"},"paths":{}}
                """);
        Result unknownVersion = scanDocument(unknown, "");
        assertEquals(List.of(), unknownVersion.operations());
        assertFalse(unknownVersion.complete());

        Path empty = tempDir.resolve("empty.yaml");
        Files.writeString(empty, """
                openapi: 3.0.3
                info: { title: Empty, version: '1' }
                paths: {}
                """);
        Result completeEmpty = scanDocument(empty, "");
        assertEquals(List.of(), completeEmpty.operations());
        assertTrue(completeEmpty.complete(),
                "a well-formed full document with no paths is an explicit safe removal inventory");
    }

    private HttpApiOperation operation(Result manifest, String method) {
        return manifest.operations().stream().filter(operation -> method.equals(operation.httpMethod()))
                .findFirst().orElseThrow();
    }

    @Test
    void passwordFormatIsStructuralMetadataNotASecretLiteral(@TempDir Path tempDir) throws Exception {
        Path spec = tempDir.resolve("declared-sensitive.yaml");
        Files.writeString(spec, """
                openapi: 3.0.3
                info: {title: Declared sensitive input, version: '1'}
                paths:
                  /notes:
                    post:
                      requestBody:
                        content:
                          application/json:
                            schema:
                              type: object
                              properties:
                                accessCode: {type: string, format: password}
                                deliveryMark: {type: string, writeOnly: true}
                      responses: {'200': {content: {application/json: {schema: {type: object}}}}}
                """);
        Result manifest = scanDocument(spec, "");
        assertEquals(1, manifest.operations().size(), "normal password-format operation must be discovered");
        var schema = manifest.operations().get(0).requestBody().schema();
        assertEquals("password", schema.at("/properties/accessCode/format").asText());
        assertTrue(schema.at("/properties/deliveryMark/writeOnly").asBoolean());
        // Allow only the exact structural format; the generic text secret filter remains unchanged.
        Files.writeString(spec, Files.readString(spec).replace("format: password", "format: token-placeholder"));
        assertTrue(scanDocument(spec, "").operations().isEmpty());
    }

    private HttpApiOperation operationAtPath(Result manifest, String path) {
        return manifest.operations().stream().filter(operation -> path.equals(operation.endpointPath()))
                .findFirst().orElseThrow();
    }

    private void writeHeaderAssociationSpec(Path spec, String keyAHeader, String keyBHeader) throws Exception {
        Files.writeString(spec, """
                openapi: 3.0.3
                info: { title: Authentication, version: '1' }
                paths:
                  /multi:
                    get:
                      security: [{ keyA: [], keyB: [] }]
                      responses: { '200': {} }
                  /single:
                    get:
                      security: [{ onlyKey: [] }]
                      responses: { '200': {} }
                  /http:
                    get:
                      security: [{ bearerAuth: [] }]
                      responses: { '200': {} }
                  /none:
                    get:
                      security: []
                      responses: { '200': {} }
                  /unknown:
                    get:
                      responses: { '200': {} }
                components:
                  securitySchemes:
                    keyA: { type: apiKey, in: header, name: %s }
                    keyB: { type: apiKey, in: header, name: %s }
                    onlyKey: { type: apiKey, in: header, name: X-Only }
                    bearerAuth: { type: http, scheme: bearer }
                """.formatted(keyAHeader, keyBHeader));
    }

    private static Path scannerResource(String relativePath) {
        Path current = Path.of("").toAbsolutePath().normalize();
        if (Files.exists(current.resolve("services/reachai-capability-service/src/test/resources/tooling/scanner"))) {
            return current.resolve("services/reachai-capability-service/src/test/resources/tooling/scanner").resolve(relativePath).normalize();
        }
        return current.resolve("src/test/resources/tooling/scanner").resolve(relativePath).normalize();
    }
}
