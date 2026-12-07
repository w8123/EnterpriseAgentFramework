package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeDocumentParseAuthFeignConfig;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeDocumentParseClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeDocumentParseClient.EphemeralParseResult;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeWorkflowFileAuthFeignConfig;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeWorkflowFileClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeWorkflowFileClient.ResolveResult;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeWorkflowFileClient.ResolvedFileData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialCipher;
import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialMapper;
import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialService;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient.HttpExecutionRequest;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient.HttpExecutionResult;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpEgressPolicy;
import com.enterprise.ai.runtime.execution.kernel.RuntimeDagFanOutCoordinator;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowConversationService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowReleaseValidationResult;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowReleaseValidationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RuntimeWaveAHardeningTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private RuntimeWorkflowReleaseValidationService newValidator() {
        return new RuntimeWorkflowReleaseValidationService(mock(RuntimeControlCatalogClient.class), objectMapper);
    }

    private RuntimeGraphSpecExecutor newExecutor(WorkflowHttpClient httpClient) {
        return new RuntimeGraphSpecExecutor(
                objectMapper,
                mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class),
                null,
                httpClient);
    }

    private static RuntimeWorkflowDefinitionEntity workflow(String graphJson) {
        RuntimeWorkflowDefinitionEntity entity = new RuntimeWorkflowDefinitionEntity();
        entity.setId("wf-wave-a");
        entity.setKeySlug("wave-a");
        entity.setName("Wave A");
        entity.setProjectCode("erp");
        entity.setGraphSpecJson(graphJson);
        return entity;
    }

    private static boolean hasError(RuntimeWorkflowReleaseValidationResult result, String code) {
        return result.errors().stream().anyMatch(e -> code.equals(e.code()));
    }

    @Test
    void implicitDagFanOutMinimaxJoinParityAndValidatorGuardsDeadEndExitAndRouteEmittingNodes() {
        // 1) Minimax (bestMaxDistance, bestSumDistance):
        // J1 distances = (3, 1, 1) -> max=3, sum=5
        // J2 distances = (2, 2, 2) -> max=2, sum=6
        // Minimax must choose J2, whereas sum-only would have chosen J1!
        List<Map<String, Integer>> distances = List.of(
                Map.of("b1", 0, "J1", 3, "J2", 2),
                Map.of("b2", 0, "J1", 1, "J2", 2),
                Map.of("b3", 0, "J1", 1, "J2", 2));
        assertEquals("J2", RuntimeDagFanOutCoordinator.findEarliestCommonJoin(distances, List.of("b1", "b2", "b3")));

        // Tie-break on equal maxDistance using smaller sumDistance:
        // J_farSum distances = (2, 2) -> max=2, sum=4
        // J_nearSum distances = (2, 1) -> max=2, sum=3 -> J_nearSum wins!
        List<Map<String, Integer>> tieDistances = List.of(
                Map.of("b1", 0, "J_farSum", 2, "J_nearSum", 2),
                Map.of("b2", 0, "J_farSum", 2, "J_nearSum", 1));
        assertEquals("J_nearSum", RuntimeDagFanOutCoordinator.findEarliestCommonJoin(tieDistances, List.of("b1", "b2")));

        // Verify live executor and release validator both pick J2 on an asymmetric 3-branch diamond DAG
        // (b1 length 3, b2 length 1, b3 length 2 -> J2 -> J1)
        String asymmetricDag = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "seed",
                  "exitNodeIds": ["J1"],
                  "nodes": [
                    {"id": "seed", "type": "TEMPLATE", "config": {"template": "start"}},
                    {"id": "b1", "type": "TEMPLATE", "config": {"template": "B1"}},
                    {"id": "b1_mid", "type": "TEMPLATE", "config": {"template": "{{ nodeOutput.b1 }}-M"}},
                    {"id": "b2", "type": "TEMPLATE", "config": {"template": "B2"}},
                    {"id": "b3", "type": "TEMPLATE", "config": {"template": "B3"}},
                    {"id": "J2", "type": "TEMPLATE", "config": {"template": "JOIN2:{{ nodeOutput.b1_mid }}|{{ nodeOutput.b2 }}|{{ nodeOutput.b3 }}"}},
                    {"id": "J1", "type": "ANSWER", "config": {"template": "FINAL={{ nodeOutput.J2 }}"}}
                  ],
                  "edges": [
                    {"from": "seed", "to": "b1", "condition": "always"},
                    {"from": "seed", "to": "b2", "condition": "always"},
                    {"from": "seed", "to": "b3", "condition": "always"},
                    {"from": "b1", "to": "b1_mid", "condition": "always"},
                    {"from": "b1_mid", "to": "J2", "condition": "always"},
                    {"from": "b2", "to": "J2", "condition": "always"},
                    {"from": "b3", "to": "J2", "condition": "always"},
                    {"from": "J2", "to": "J1", "condition": "always"}
                  ]
                }
                """;
        RuntimeWorkflowReleaseValidationService validator = newValidator();
        RuntimeWorkflowReleaseValidationResult asymValidation = validator.validate(workflow(asymmetricDag));
        assertTrue(asymValidation.errors().isEmpty(), () -> "Expected valid asymmetric DAG, got: " + asymValidation.errors());

        RuntimeGraphSpecExecutionResult asymExec = newExecutor(null).execute(asymmetricDag, Map.of());
        assertTrue(asymExec.success(), asymExec::answer);
        assertEquals("FINAL=JOIN2:B1-M|B2|B3", asymExec.answer());

        // 2) Route-emitting node (IF_ELSE) with unconditional edges must NOT be treated as implicit DAG fan-out
        String routeEmittingGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "cond",
                  "exitNodeIds": ["ans"],
                  "nodes": [
                    {"id": "cond", "type": "IF_ELSE", "config": {
                      "conditionGroups": [{"id": "yes", "logic": "AND", "conditions": [{"left": "params.x", "operator": "eq", "right": "1"}]}],
                      "defaultRoute": "else"
                    }},
                    {"id": "ask", "type": "USER_INPUT", "config": {}},
                    {"id": "other", "type": "TEMPLATE", "config": {"template": "ok"}},
                    {"id": "ans", "type": "ANSWER", "config": {"template": "done"}}
                  ],
                  "edges": [
                    {"from": "cond", "to": "ask", "condition": "route:yes"},
                    {"from": "cond", "to": "other", "condition": "route:else"},
                    {"from": "cond", "to": "ask", "condition": "always"},
                    {"from": "cond", "to": "other", "condition": "always"},
                    {"from": "ask", "to": "ans", "condition": "always"},
                    {"from": "other", "to": "ans", "condition": "always"}
                  ]
                }
                """;
        RuntimeWorkflowReleaseValidationResult routeValidation = validator.validate(workflow(routeEmittingGraph));
        assertFalse(hasError(routeValidation, "GRAPH_DAG_FANOUT_BRANCH_FORBIDDEN"),
                "Route-emitting IF_ELSE must not trigger implicit fan-out branch checks");

        // 3) Branch dead-end and exitNodeId inside branch before joinNodeId must fail release validation
        String deadEndAndExitBranchGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "seed",
                  "exitNodeIds": ["join_ans", "dead_leaf"],
                  "nodes": [
                    {"id": "seed", "type": "TEMPLATE", "config": {"template": "go"}},
                    {"id": "b1", "type": "IF_ELSE", "config": {
                      "conditionGroups": [{"id": "ok", "logic": "AND", "conditions": [{"left": "params.x", "operator": "eq", "right": "1"}]}],
                      "defaultRoute": "else"
                    }},
                    {"id": "dead_leaf", "type": "TEMPLATE", "config": {"template": "dead"}},
                    {"id": "b2", "type": "TEMPLATE", "config": {"template": "ok"}},
                    {"id": "join_ans", "type": "ANSWER", "config": {"template": "done"}}
                  ],
                  "edges": [
                    {"from": "seed", "to": "b1", "condition": "always"},
                    {"from": "seed", "to": "b2", "condition": "always"},
                    {"from": "b1", "to": "join_ans", "condition": "route:ok"},
                    {"from": "b1", "to": "dead_leaf", "condition": "route:else"},
                    {"from": "b2", "to": "join_ans", "condition": "always"}
                  ]
                }
                """;
        RuntimeWorkflowReleaseValidationResult deadEndReport = validator.validate(workflow(deadEndAndExitBranchGraph));
        assertTrue(hasError(deadEndReport, "GRAPH_DAG_FANOUT_BRANCH_DEAD_END"), () -> deadEndReport.errors().toString());
        assertTrue(hasError(deadEndReport, "GRAPH_DAG_FANOUT_BRANCH_EXIT"), () -> deadEndReport.errors().toString());
    }

    @Test
    void conversationVariablesMergeAcrossParallelBranchesRollbackAtomicallyAndResolveInOperands() {
        RuntimeGraphSpecExecutor executor = newExecutor(null);

        // 1) Parallel branches writing distinct conversation.* keys deep-merge instead of overwriting
        String parallelConvGraph = """
                {
                  "schemaVersion": 2,
                  "conversationVariables": [
                    {"name": "leftVal", "type": "string", "defaultValue": "initL"},
                    {"name": "rightVal", "type": "string", "defaultValue": "initR"},
                    {"name": "threshold", "type": "integer", "defaultValue": 3}
                  ],
                  "entryNodeId": "fork",
                  "exitNodeIds": ["high", "low"],
                  "nodes": [
                    {"id": "fork", "type": "PARALLEL", "config": {"maxConcurrency": 2}},
                    {"id": "b_left", "type": "VARIABLE_ASSIGN", "config": {
                      "operations": [{"target": "conversation.leftVal", "operator": "set", "value": "L_SET"}]
                    }},
                    {"id": "b_right", "type": "VARIABLE_ASSIGN", "config": {
                      "operations": [{"target": "conversation.rightVal", "operator": "set", "value": "R_SET"}]
                    }},
                    {"id": "check", "type": "IF_ELSE", "config": {
                      "conditionGroups": [{
                        "id": "pass",
                        "logic": "AND",
                        "conditions": [
                          {"left": "params.score", "operator": "gte", "right": "conversation.threshold"}
                        ]
                      }],
                      "defaultRoute": "else"
                    }},
                    {"id": "high", "type": "ANSWER", "config": {"template": "HIGH:{{ conversation.leftVal }}+{{ conversation.rightVal }}"}},
                    {"id": "low", "type": "ANSWER", "config": {"template": "LOW:{{ conversation.leftVal }}+{{ conversation.rightVal }}"}}
                  ],
                  "edges": [
                    {"from": "fork", "to": "b_left", "condition": "always"},
                    {"from": "fork", "to": "b_right", "condition": "always"},
                    {"from": "b_left", "to": "check", "condition": "always"},
                    {"from": "b_right", "to": "check", "condition": "always"},
                    {"from": "check", "to": "high", "condition": "route:pass"},
                    {"from": "check", "to": "low", "condition": "route:else"}
                  ]
                }
                """;
        Map<String, Object> req = Map.of("params", Map.of("score", 5));
        RuntimeGraphSpecExecutionResult parallelRes = executor.execute(parallelConvGraph, req);
        assertTrue(parallelRes.success(), parallelRes::answer);
        assertEquals("HIGH:L_SET+R_SET", parallelRes.answer());
        Map<String, Object> extractedConv = RuntimeWorkflowConversationService.extractConversationVariables(parallelRes, req);
        assertEquals("L_SET", extractedConv.get("leftVal"));
        assertEquals("R_SET", extractedConv.get("rightVal"));

        // 2) Failed multi-op VARIABLE_ASSIGN does not partially mutate conversation.* in place
        String atomicRollbackGraph = """
                {
                  "schemaVersion": 2,
                  "conversationVariables": [
                    {"name": "counter", "type": "integer", "defaultValue": 10},
                    {"name": "profile", "type": "object", "defaultValue": {"city": "Shanghai"}}
                  ],
                  "entryNodeId": "bad_assign",
                  "exitNodeIds": ["ans"],
                  "nodes": [
                    {
                      "id": "bad_assign",
                      "type": "VARIABLE_ASSIGN",
                      "errorPolicy": {"strategy": "CONTINUE"},
                      "config": {
                        "operations": [
                          {"target": "conversation.counter", "operator": "increment", "value": 5},
                          {"target": "conversation.profile.city", "operator": "set", "value": "Beijing"},
                          {"target": "conversation.counter", "operator": "divide", "value": 0}
                        ]
                      }
                    },
                    {
                      "id": "ans",
                      "type": "ANSWER",
                      "config": {"template": "{{ conversation.counter }}|{{ conversation.profile.city }}"}
                    }
                  ],
                  "edges": [{"from": "bad_assign", "to": "ans", "condition": "always"}]
                }
                """;
        RuntimeGraphSpecExecutionResult rollbackRes = executor.execute(atomicRollbackGraph, Map.of());
        assertTrue(rollbackRes.success(), rollbackRes::answer);
        assertEquals("10|Shanghai", rollbackRes.answer());

        // 3) LOOP(WHILE) break condition right-hand operand resolves conversation.* expression
        String whileConvGraph = """
                {
                  "schemaVersion": 2,
                  "conversationVariables": [
                    {"name": "limit", "type": "integer", "defaultValue": 3},
                    {"name": "steps", "type": "integer", "defaultValue": 0}
                  ],
                  "entryNodeId": "loop_1",
                  "exitNodeIds": ["ans"],
                  "nodes": [
                    {
                      "id": "loop_1",
                      "type": "LOOP",
                      "config": {
                        "mode": "WHILE",
                        "maxIterations": 10,
                        "breakLogic": "AND",
                        "breakConditions": [
                          {"left": "conversation.steps", "operator": "gte", "right": "conversation.limit"}
                        ],
                        "bodyEntry": "inc",
                        "bodyExit": "inc",
                        "bodyNodeIds": ["inc"]
                      }
                    },
                    {
                      "id": "inc",
                      "type": "VARIABLE_ASSIGN",
                      "config": {"operations": [{"target": "conversation.steps", "operator": "increment", "value": 1}]}
                    },
                    {"id": "ans", "type": "ANSWER", "config": {"template": "STEPS={{ conversation.steps }}"}}
                  ],
                  "edges": [{"from": "loop_1", "to": "ans", "condition": "always"}]
                }
                """;
        RuntimeGraphSpecExecutionResult whileRes = executor.execute(whileConvGraph, Map.of());
        assertTrue(whileRes.success(), whileRes::answer);
        assertEquals("STEPS=3", whileRes.answer());
    }

    @Test
    void releaseValidatorChecksConversationVariableDeclarations() {
        RuntimeWorkflowReleaseValidationService validator = newValidator();

        String invalidDecls = """
                {
                  "schemaVersion": 2,
                  "conversationVariables": [
                    {"name": "", "type": "string"},
                    {"name": "123bad", "type": "string"},
                    {"name": "sys", "type": "string"},
                    {"name": "item", "type": "string"},
                    {"name": "conversation", "type": "string"},
                    {"name": "turn", "type": "integer"},
                    {"name": "turn", "type": "integer"},
                    {"name": "when", "type": "datetime"}
                  ],
                  "entryNodeId": "ans",
                  "exitNodeIds": ["ans"],
                  "nodes": [{"id": "ans", "type": "ANSWER", "config": {"template": "ok"}}],
                  "edges": []
                }
                """;
        RuntimeWorkflowReleaseValidationResult res = validator.validate(workflow(invalidDecls));
        assertTrue(hasError(res, "GRAPH_CONVERSATION_VAR_NAME_INVALID"), () -> res.errors().toString());
        assertTrue(hasError(res, "GRAPH_CONVERSATION_VAR_NAME_RESERVED"), () -> res.errors().toString());
        assertTrue(hasError(res, "GRAPH_CONVERSATION_VAR_DUPLICATE"), () -> res.errors().toString());
        assertTrue(hasError(res, "GRAPH_CONVERSATION_VAR_TYPE_INVALID"), () -> res.errors().toString());

        String validDecls = """
                {
                  "schemaVersion": 2,
                  "conversationVariables": [
                    {"name": "s", "type": "string"},
                    {"name": "n", "type": "number"},
                    {"name": "i", "type": "integer"},
                    {"name": "b", "type": "boolean"},
                    {"name": "o", "type": "object"},
                    {"name": "a", "type": "array"}
                  ],
                  "entryNodeId": "ans",
                  "exitNodeIds": ["ans"],
                  "nodes": [{"id": "ans", "type": "ANSWER", "config": {"template": "ok"}}],
                  "edges": []
                }
                """;
        RuntimeWorkflowReleaseValidationResult okRes = validator.validate(workflow(validDecls));
        assertTrue(okRes.errors().isEmpty(), () -> okRes.errors().toString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void httpRequestMultipartUploadsResolvedReachAiFileAndSubWorkflowPropagatesWorkflowIdAndTraces() throws Exception {
        byte[] binaryPdf = "%PDF-1.7-REACHAI-BINARY-PAYLOAD".getBytes(StandardCharsets.UTF_8);
        String base64Pdf = Base64.getEncoder().encodeToString(binaryPdf);

        AtomicReference<String> receivedContentType = new AtomicReference<>();
        AtomicReference<byte[]> receivedRawBody = new AtomicReference<>();
        HttpServer uploadServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        uploadServer.createContext("/upload", exchange -> {
            receivedContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            receivedRawBody.set(exchange.getRequestBody().readAllBytes());
            byte[] ok = "{\"uploaded\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, ok.length);
            exchange.getResponseBody().write(ok);
            exchange.close();
        });
        uploadServer.start();

        WorkflowHttpClient httpClient = new WorkflowHttpClient(
                objectMapper,
                WorkflowHttpEgressPolicy.permissiveForTests(host -> new InetAddress[]{InetAddress.getByName("127.0.0.1")}),
                new RuntimeWorkflowCredentialService(
                        mock(RuntimeWorkflowCredentialMapper.class),
                        new RuntimeWorkflowCredentialCipher("wave-a-test-secret-key-0123456789"),
                        objectMapper));
        try {
            RuntimeKnowledgeWorkflowFileClient fileClient = mock(RuntimeKnowledgeWorkflowFileClient.class);
            when(fileClient.resolve("wf-parent-1", "wff_doc_99")).thenReturn(new ResolveResult(
                    200, "ok", new ResolvedFileData(
                    "wff_doc_99", "contract.pdf", "application/pdf",
                    (long) binaryPdf.length, base64Pdf, "data:application/pdf;base64," + base64Pdf)));

            RuntimeGraphSpecExecutor executor = newExecutor(httpClient);
            executor.setKnowledgeWorkflowFileClient(fileClient);

            String uploadUrl = "http://127.0.0.1:" + uploadServer.getAddress().getPort() + "/upload";
            String childGraph = """
                    {
                      "schemaVersion": 2,
                      "entryNodeId": "http_upload",
                      "exitNodeIds": ["child_ans"],
                      "nodes": [
                        {
                          "id": "http_upload",
                          "type": "HTTP_REQUEST",
                          "config": {
                            "method": "POST",
                            "url": "%s",
                            "bodyType": "multipart/form-data",
                            "formFields": [
                              {"key": "doc", "type": "file", "value": "{{ params.fileRef }}"},
                              {"key": "tag", "type": "text", "value": "wave-a"}
                            ]
                          }
                        },
                        {
                          "id": "child_ans",
                          "type": "ANSWER",
                          "config": {"template": "UPLOADED={{ nodeOutput.http_upload.parsedBody.uploaded }}"}
                        }
                      ],
                      "edges": [{"from": "http_upload", "to": "child_ans", "condition": "always"}]
                    }
                    """.formatted(uploadUrl);

            executor.setSubWorkflowPort((wfId, verId) -> {
                if ("wf-child-1".equals(wfId) && verId == 3L) return childGraph;
                throw new IllegalArgumentException("unexpected child");
            });

            String parentGraph = """
                    {
                      "schemaVersion": 2,
                      "entryNodeId": "call_child",
                      "exitNodeIds": ["parent_ans"],
                      "nodes": [
                        {
                          "id": "call_child",
                          "type": "SUB_WORKFLOW",
                          "config": {
                            "workflowId": "wf-child-1",
                            "versionId": 3,
                            "inputs": {"fileRef": "{{ params.uploadedFile }}"}
                          }
                        },
                        {
                          "id": "parent_ans",
                          "type": "ANSWER",
                          "config": {"template": "CHILD=>{{ nodeOutput.call_child.answer }}"}
                        }
                      ],
                      "edges": [{"from": "call_child", "to": "parent_ans", "condition": "always"}]
                    }
                    """;

            Map<String, Object> runReq = new LinkedHashMap<>();
            runReq.put("workflowId", "wf-parent-1");
            runReq.put("params", Map.of("uploadedFile", "reachai-file://wff_doc_99"));

            RuntimeGraphSpecExecutionResult result = executor.execute(parentGraph, runReq);
            assertTrue(result.success(), () -> result.code() + ": " + result.answer());
            assertEquals("CHILD=>UPLOADED=true", result.answer());

            // Verify binary bytes and multipart headers actually arrived on the wire (not literal reachai-file:// text)
            assertNotNull(receivedContentType.get());
            assertTrue(receivedContentType.get().startsWith("multipart/form-data; boundary="));
            String wireText = new String(receivedRawBody.get(), StandardCharsets.UTF_8);
            assertTrue(wireText.contains("filename=\"contract.pdf\""), wireText);
            assertTrue(wireText.contains("Content-Type: application/pdf"), wireText);
            assertTrue(wireText.contains("%PDF-1.7-REACHAI-BINARY-PAYLOAD"), wireText);
            assertFalse(wireText.contains("reachai-file://"), "Must upload binary bytes, never raw fileRef text");

            // Verify subWorkflowTraces were propagated into parent workflowNodeTraces
            List<Map<String, Object>> traces = (List<Map<String, Object>>) result.metadata().get("workflowNodeTraces");
            assertNotNull(traces);
            List<String> tracedNodeIds = traces.stream().map(t -> String.valueOf(t.get("nodeId"))).toList();
            assertTrue(tracedNodeIds.contains("call_child"), tracedNodeIds::toString);
            assertTrue(tracedNodeIds.contains("http_upload"), "Parent workflowNodeTraces must include child subWorkflowTraces");
            assertTrue(tracedNodeIds.contains("child_ans"), "Parent workflowNodeTraces must include child subWorkflowTraces");
        } finally {
            httpClient.close();
            uploadServer.stop(0);
        }
    }

    @Test
    void workflowHttpClientRejectsMultipartMimeCrlfAndOversizedMultipartBody() throws Exception {
        HttpServer dummy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        dummy.createContext("/post", exchange -> {
            exchange.sendResponseHeaders(200, 2);
            exchange.getResponseBody().write("ok".getBytes(StandardCharsets.UTF_8));
            exchange.close();
        });
        dummy.start();
        WorkflowHttpClient httpClient = new WorkflowHttpClient(
                objectMapper,
                WorkflowHttpEgressPolicy.permissiveForTests(host -> new InetAddress[]{InetAddress.getByName("127.0.0.1")}),
                new RuntimeWorkflowCredentialService(
                        mock(RuntimeWorkflowCredentialMapper.class),
                        new RuntimeWorkflowCredentialCipher("wave-a-test-secret-key-0123456789"),
                        objectMapper));
        try {
            String url = "http://127.0.0.1:" + dummy.getAddress().getPort() + "/post";

            // 1) CRLF injection in file part mimeType must fail closed with RUNTIME_HTTP_MULTIPART_INVALID
            String crlfBody = objectMapper.writeValueAsString(Map.of(
                    "file", Map.of(
                            "fileName", "evil.txt",
                            "mimeType", "text/plain\r\nX-Injected: pwned",
                            "base64", Base64.getEncoder().encodeToString("hi".getBytes(StandardCharsets.UTF_8)))));
            HttpExecutionResult crlfResult = httpClient.execute(new HttpExecutionRequest(
                    "POST", url, Map.of(), Map.of(), "multipart/form-data", crlfBody,
                    5_000, null, WorkflowExecutionIdentity.untrustedDebug()));
            assertFalse(crlfResult.success());
            assertEquals("RUNTIME_HTTP_MULTIPART_INVALID", crlfResult.code());

            // 2) Multipart body exceeding 16MB must fail closed with RUNTIME_HTTP_MULTIPART_TOO_LARGE
            String chunk1Mb = "A".repeat(1024 * 1024);
            Map<String, Object> hugeFields = new LinkedHashMap<>();
            for (int i = 0; i < 17; i++) {
                hugeFields.put("part_" + i, chunk1Mb);
            }
            String hugeBody = objectMapper.writeValueAsString(hugeFields);
            HttpExecutionResult hugeResult = httpClient.execute(new HttpExecutionRequest(
                    "POST", url, Map.of(), Map.of(), "form-data", hugeBody,
                    5_000, null, WorkflowExecutionIdentity.untrustedDebug()));
            assertFalse(hugeResult.success());
            assertEquals("RUNTIME_HTTP_MULTIPART_TOO_LARGE", hugeResult.code());
        } finally {
            httpClient.close();
            dummy.stop(0);
        }
    }

    @Test
    void knowledgeDocumentParseAndWorkflowFileFeignInterceptorsSignValidInternalHmac() {
        String secret = "internal-hmac-secret-wave-a";

        // 1) POST /ai/internal/knowledge/documents/parse-ephemeral
        RequestInterceptor parseInterceptor = new RuntimeKnowledgeDocumentParseAuthFeignConfig()
                .runtimeKnowledgeDocumentParseAuthInterceptor(secret);
        byte[] postBody = "{\"fileName\":\"a.pdf\",\"base64\":\"JVBERg==\"}".getBytes(StandardCharsets.UTF_8);
        RequestTemplate postTemplate = new RequestTemplate();
        postTemplate.method(feign.Request.HttpMethod.POST);
        postTemplate.uri("/ai/internal/knowledge/documents/parse-ephemeral");
        postTemplate.body(postBody, StandardCharsets.UTF_8);
        parseInterceptor.apply(postTemplate);

        assertEquals(InternalServiceAuthHeaders.CALLER_RUNTIME, firstHeader(postTemplate, InternalServiceAuthHeaders.CALLER));
        assertEquals("WORKFLOW_DOCUMENT_PARSE", firstHeader(postTemplate, InternalServiceAuthHeaders.IDENTITY_SOURCE));
        assertEquals("runtime-document-parse", firstHeader(postTemplate, InternalServiceAuthHeaders.IDENTITY_USER_ID));
        String expectedPostBodyHash = InternalServiceHmac.bodySha256Hex(postBody);
        assertEquals(expectedPostBodyHash, firstHeader(postTemplate, InternalServiceAuthHeaders.BODY_SHA256));
        String expectedPostCanonical = InternalServiceHmac.canonical(
                "POST",
                "/internal/knowledge/documents/parse-ephemeral",
                InternalServiceAuthHeaders.CALLER_RUNTIME,
                "WORKFLOW_DOCUMENT_PARSE",
                "default",
                "runtime-document-parse",
                firstHeader(postTemplate, InternalServiceAuthHeaders.TIMESTAMP),
                firstHeader(postTemplate, InternalServiceAuthHeaders.NONCE),
                expectedPostBodyHash);
        assertEquals(InternalServiceHmac.sign(secret, expectedPostCanonical),
                firstHeader(postTemplate, InternalServiceAuthHeaders.SIGNATURE));

        // 2) GET /ai/internal/knowledge/workflow-files/wf-1/wff_1?debug=1 (null body -> new byte[0], strip /ai & query)
        RequestInterceptor fileInterceptor = new RuntimeKnowledgeWorkflowFileAuthFeignConfig()
                .runtimeKnowledgeWorkflowFileAuthInterceptor(secret);
        RequestTemplate getTemplate = new RequestTemplate();
        getTemplate.method(feign.Request.HttpMethod.GET);
        getTemplate.uri("/ai/internal/knowledge/workflow-files/wf-1/wff_1?debug=1");
        fileInterceptor.apply(getTemplate);

        assertEquals(InternalServiceAuthHeaders.CALLER_RUNTIME, firstHeader(getTemplate, InternalServiceAuthHeaders.CALLER));
        assertEquals("WORKFLOW_EPHEMERAL_FILE", firstHeader(getTemplate, InternalServiceAuthHeaders.IDENTITY_SOURCE));
        assertEquals("runtime-workflow-file", firstHeader(getTemplate, InternalServiceAuthHeaders.IDENTITY_USER_ID));
        String emptyHash = InternalServiceHmac.bodySha256Hex(new byte[0]);
        assertEquals(emptyHash, firstHeader(getTemplate, InternalServiceAuthHeaders.BODY_SHA256));
        String expectedGetCanonical = InternalServiceHmac.canonical(
                "GET",
                "/internal/knowledge/workflow-files/wf-1/wff_1",
                InternalServiceAuthHeaders.CALLER_RUNTIME,
                "WORKFLOW_EPHEMERAL_FILE",
                "default",
                "runtime-workflow-file",
                firstHeader(getTemplate, InternalServiceAuthHeaders.TIMESTAMP),
                firstHeader(getTemplate, InternalServiceAuthHeaders.NONCE),
                emptyHash);
        assertEquals(InternalServiceHmac.sign(secret, expectedGetCanonical),
                firstHeader(getTemplate, InternalServiceAuthHeaders.SIGNATURE));
    }

    @Test
    void documentExtractDistinguishesProviderDisabledUpstreamFailedAndInvalidInput() {
        RuntimeKnowledgeDocumentParseClient parseClient = mock(RuntimeKnowledgeDocumentParseClient.class);
        RuntimeGraphSpecExecutor executor = newExecutor(null);
        executor.setKnowledgeDocumentParseClient(parseClient);

        String graph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "doc",
                  "exitNodeIds": ["doc"],
                  "nodes": [
                    {
                      "id": "doc",
                      "type": "DOCUMENT_EXTRACT",
                      "config": {"sourceExpression": "params.pdfDataUri", "format": "markdown"}
                    }
                  ],
                  "edges": []
                }
                """;
        String pdfDataUri = "data:application/pdf;base64,"
                + Base64.getEncoder().encodeToString("%PDF-1.4-test".getBytes(StandardCharsets.UTF_8));

        // 1) 5031 DOCLING_DISABLED -> RUNTIME_GRAPH_DOCUMENT_EXTRACT_PROVIDER_DISABLED
        when(parseClient.parseEphemeral(any())).thenReturn(new EphemeralParseResult(5031, "DOCLING_DISABLED", null));
        RuntimeGraphSpecExecutionResult disabledRes = executor.execute(graph, Map.of("params", Map.of("pdfDataUri", pdfDataUri)));
        assertFalse(disabledRes.success());
        assertEquals("RUNTIME_GRAPH_DOCUMENT_EXTRACT_PROVIDER_DISABLED", disabledRes.code());
        assertFalse(Boolean.TRUE.equals(disabledRes.metadata().get("retryableFailure")));

        // 2) 5032 DOCLING_TIMEOUT -> RUNTIME_GRAPH_DOCUMENT_EXTRACT_UPSTREAM_FAILED (retryable)
        when(parseClient.parseEphemeral(any())).thenReturn(new EphemeralParseResult(5032, "DOCLING_TIMEOUT", null));
        RuntimeGraphSpecExecutionResult timeoutRes = executor.execute(graph, Map.of("params", Map.of("pdfDataUri", pdfDataUri)));
        assertFalse(timeoutRes.success());
        assertEquals("RUNTIME_GRAPH_DOCUMENT_EXTRACT_UPSTREAM_FAILED", timeoutRes.code());
        assertTrue(Boolean.TRUE.equals(timeoutRes.metadata().get("retryableFailure")));

        // 3) Feign / network exception -> RUNTIME_GRAPH_DOCUMENT_EXTRACT_UPSTREAM_FAILED (retryable)
        when(parseClient.parseEphemeral(any())).thenThrow(new RuntimeException("Connect timed out"));
        RuntimeGraphSpecExecutionResult netRes = executor.execute(graph, Map.of("params", Map.of("pdfDataUri", pdfDataUri)));
        assertFalse(netRes.success());
        assertEquals("RUNTIME_GRAPH_DOCUMENT_EXTRACT_UPSTREAM_FAILED", netRes.code());
        assertTrue(Boolean.TRUE.equals(netRes.metadata().get("retryableFailure")));

        // 4) 400 / 500 ApiResult.fail bad input -> RUNTIME_GRAPH_DOCUMENT_EXTRACT_INVALID (non-retryable)
        org.mockito.Mockito.reset(parseClient);
        when(parseClient.parseEphemeral(any())).thenReturn(new EphemeralParseResult(500, "文档 Base64 编码无效", null));
        RuntimeGraphSpecExecutionResult badRes = executor.execute(graph, Map.of("params", Map.of("pdfDataUri", pdfDataUri)));
        assertFalse(badRes.success());
        assertEquals("RUNTIME_GRAPH_DOCUMENT_EXTRACT_INVALID", badRes.code());
        assertFalse(Boolean.TRUE.equals(badRes.metadata().get("retryableFailure")));
    }

    @Test
    void validatorEnforcesNullMergeGuardStrictNumericsRegexMetadataFiltersMultipartAndMcpRetry() throws Exception {
        RuntimeWorkflowReleaseValidationService validator = newValidator();

        // 1) m-2: Top-level null values must NOT overwrite valid nested *Config values
        String nullOverrideGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "http_1",
                  "exitNodeIds": ["ans"],
                  "nodes": [
                    {
                      "id": "http_1",
                      "type": "HTTP_REQUEST",
                      "config": {
                        "url": null,
                        "bodyType": null,
                        "httpConfig": {"url": "https://api.example.com/upload", "method": "POST", "bodyType": "multipart/form-data"}
                      }
                    },
                    {
                      "id": "ans",
                      "type": "ANSWER",
                      "config": {
                        "template": null,
                        "answerConfig": {"template": "OK={{ nodeOutput.http_1.statusCode }}"}
                      }
                    }
                  ],
                  "edges": [{"from": "http_1", "to": "ans", "condition": "always"}]
                }
                """;
        RuntimeWorkflowReleaseValidationResult nullGuardRes = validator.validate(workflow(nullOverrideGraph));
        assertTrue(nullGuardRes.errors().isEmpty(), () -> nullGuardRes.errors().toString());

        // Also verify runtime deterministic ANSWER handler keeps answerConfig.template when top-level template is null
        String answerNullOverrideGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "ans",
                  "exitNodeIds": ["ans"],
                  "nodes": [
                    {
                      "id": "ans",
                      "type": "ANSWER",
                      "config": {"template": null, "answerConfig": {"template": "PRESERVED_NESTED"}}
                    }
                  ],
                  "edges": []
                }
                """;
        RuntimeGraphSpecExecutionResult ansExec = newExecutor(null).execute(answerNullOverrideGraph, Map.of());
        assertTrue(ansExec.success());
        assertEquals("PRESERVED_NESTED", ansExec.answer());

        // 2) m-3 & m-4 & MCP retry: non-numeric strings, bad regex, >512 regex, bad metadataFilters, MCP retry non-idempotent
        List<Map<String, Object>> twentyOneFilters = new ArrayList<>();
        for (int i = 0; i < 21; i++) {
            twentyOneFilters.add(Map.of("field", "fileName", "operator", "equals", "value", "doc" + i));
        }
        twentyOneFilters.set(0, Map.of("field", "unknownField", "operator", "badOp", "value", "v"));

        Map<String, Object> badGraphMap = Map.of(
                "schemaVersion", 2,
                "entryNodeId", "kb_1",
                "exitNodeIds", List.of("ans"),
                "nodes", List.of(
                        Map.of(
                                "id", "kb_1",
                                "type", "KNOWLEDGE_RETRIEVAL",
                                "config", Map.of(
                                        "knowledgeBaseCodes", List.of("kb_faq"),
                                        "query", "{{ input }}",
                                        "evidencePolicy", "OPTIONAL",
                                        "topK", "abc",
                                        "similarityThreshold", "not-a-number",
                                        "metadataFilterLogic", "XOR",
                                        "metadataFilters", twentyOneFilters)),
                        Map.of(
                                "id", "http_bad",
                                "type", "HTTP_REQUEST",
                                "config", Map.of(
                                        "url", "https://api.example.com",
                                        "bodyType", "multipart",
                                        "timeoutMs", "abc")),
                        Map.of(
                                "id", "mcp_bad",
                                "type", "MCP_CALL",
                                "retry", Map.of("enabled", true, "maxAttempts", 3, "backoffMs", 100),
                                "config", Map.of(
                                        "serverUrl", "https://mcp.example.com/v1",
                                        "toolName", "crm.write",
                                        "timeoutMs", "xyz")),
                        Map.of(
                                "id", "doc_bad",
                                "type", "DOCUMENT_EXTRACT",
                                "config", Map.of(
                                        "sourceExpression", "input",
                                        "format", "text",
                                        "fields", List.of(
                                                Map.of("name", "brokenRegex", "source", "/Order: ([unclosed/"),
                                                Map.of("name", "tooLongRegex", "source", "a".repeat(513))))),
                        Map.of("id", "ans", "type", "ANSWER", "config", Map.of("template", "done"))),
                "edges", List.of(
                        Map.of("from", "kb_1", "to", "http_bad", "condition", "always"),
                        Map.of("from", "http_bad", "to", "mcp_bad", "condition", "always"),
                        Map.of("from", "mcp_bad", "to", "doc_bad", "condition", "always"),
                        Map.of("from", "doc_bad", "to", "ans", "condition", "always")));

        RuntimeWorkflowReleaseValidationResult badRes =
                validator.validate(workflow(objectMapper.writeValueAsString(badGraphMap)));
        assertFalse(hasError(badRes, "GRAPH_HTTP_BODY_TYPE_INVALID"), "bodyType='multipart' must be accepted");
        assertTrue(hasError(badRes, "GRAPH_KNOWLEDGE_TOPK_INVALID"), () -> badRes.errors().toString());
        assertTrue(hasError(badRes, "GRAPH_KNOWLEDGE_THRESHOLD_INVALID"), () -> badRes.errors().toString());
        assertTrue(hasError(badRes, "GRAPH_KNOWLEDGE_METADATA_LOGIC_INVALID"), () -> badRes.errors().toString());
        assertTrue(hasError(badRes, "GRAPH_KNOWLEDGE_METADATA_FILTER_LIMIT_EXCEEDED"), () -> badRes.errors().toString());
        assertTrue(hasError(badRes, "GRAPH_KNOWLEDGE_METADATA_FIELD_INVALID"), () -> badRes.errors().toString());
        assertTrue(hasError(badRes, "GRAPH_KNOWLEDGE_METADATA_OPERATOR_INVALID"), () -> badRes.errors().toString());
        assertTrue(hasError(badRes, "GRAPH_HTTP_TIMEOUT_INVALID"), () -> badRes.errors().toString());
        assertTrue(hasError(badRes, "GRAPH_MCP_TIMEOUT_INVALID"), () -> badRes.errors().toString());
        assertTrue(hasError(badRes, "GRAPH_MCP_RETRY_NON_IDEMPOTENT"), () -> badRes.errors().toString());
        assertTrue(hasError(badRes, "GRAPH_DOCUMENT_FIELD_REGEX_INVALID"), () -> badRes.errors().toString());
        assertTrue(hasError(badRes, "GRAPH_DOCUMENT_FIELD_SOURCE_TOO_LONG"), () -> badRes.errors().toString());
    }

    private static String firstHeader(RequestTemplate template, String name) {
        Collection<String> values = template.headers().get(name);
        return values == null || values.isEmpty() ? null : values.iterator().next();
    }
}
