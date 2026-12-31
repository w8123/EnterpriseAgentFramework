package com.enterprise.ai.runtime.identity;

import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialEntity;
import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialMapper;
import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialCipher;
import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialService;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient.KnowledgeRetrievalRequest;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient.KnowledgeRetrievalResult;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient.KnowledgeRetrievalData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpEgressPolicy;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkflowExecutionIdentityTest {

    @Test
    void automationEmployeeKeepsTheUserOnlyForItsOwnBusinessSystemAndNeverFromASnapshot() {
        var employee = WorkflowExecutionIdentity.fromAutomationEmployee("default", 41L, "orders", "staff01",
                java.util.List.of("sales"));
        assertTrue(employee.canResolveUserAcl());
        var agent = WorkflowExecutionIdentity.forAgentExecution(41L, "orders", employee);
        assertEquals(WorkflowExecutionIdentity.Source.AUTOMATION_EMPLOYEE, agent.source());
        assertEquals("staff01", agent.userId());
        assertEquals(java.util.List.of("sales"), agent.roles());
        assertTrue(agent.canResolveUserAcl());
        assertThrows(IllegalArgumentException.class,
                () -> WorkflowExecutionIdentity.forAgentExecution(42L, "other", employee));
        assertThrows(IllegalArgumentException.class, () -> WorkflowExecutionIdentity.fromAutomationEmployee(
                "default", null, null, "staff01", java.util.List.of()));
        var restored = WorkflowExecutionIdentity.restoreFromContextMap(Map.of(
                "source", "AUTOMATION_EMPLOYEE", "projectCode", "orders", "userId", "staff01", "userTrusted", true));
        assertEquals(WorkflowExecutionIdentity.Source.AUTOMATION, restored.source());
        assertFalse(restored.canResolveUserAcl());
    }

    @Test
    void agentExecutionCannotOverwriteAnAttestedBusinessSystem() {
        var employee = WorkflowExecutionIdentity.fromMcpEmployee("tenant", 41L, "orders", "1");
        var matched = WorkflowExecutionIdentity.forAgentExecution(41L, "ORDERS", employee);
        assertEquals("1", matched.userId());
        assertEquals("tenant", matched.tenantId());
        assertEquals(WorkflowExecutionIdentity.Source.MCP_EMPLOYEE, matched.source());
        assertThrows(IllegalArgumentException.class,
                () -> WorkflowExecutionIdentity.forAgentExecution(42L, "other", employee));
        assertThrows(IllegalArgumentException.class,
                () -> WorkflowExecutionIdentity.forAgentExecution(42L, "orders", employee));
        assertThrows(IllegalArgumentException.class,
                () -> WorkflowExecutionIdentity.forAgentExecution(41L, "other", employee));
        assertThrows(IllegalArgumentException.class, () -> WorkflowExecutionIdentity.forAgentExecution(
                41L, "orders", WorkflowExecutionIdentity.fromMcpEmployee("tenant", null, null, "1")));
        var scopedEmbed = WorkflowExecutionIdentity.fromEmbedSession("tenant", 41L, "orders", "1");
        assertThrows(IllegalArgumentException.class,
                () -> WorkflowExecutionIdentity.forAgentExecution(42L, "other", scopedEmbed));
        var gatewayEmbed = WorkflowExecutionIdentity.fromEmbedSession("tenant", null, null, "1");
        assertEquals("orders", WorkflowExecutionIdentity.forAgentExecution(41L, "orders", gatewayEmbed).projectCode());
    }

    @Test
    void attestedStudioTrialIsProjectOnlyAndCannotBeRestoredAsTrustedOrCrossProjects() throws Exception {
        var identity = WorkflowExecutionIdentity.fromAttestedStudioProjectTest(41L, "orders", "42");
        assertTrue(identity.canResolveProjectCredential());
        assertTrue(identity.authorizeProjectCredential(41L, "orders"));
        assertFalse(identity.authorizeProjectCredential(42L, "orders"));
        assertFalse(identity.authorizeProjectCredential(41L, "other"));
        assertFalse(identity.userTrusted());
        assertFalse(identity.canResolveUserAcl());
        assertFalse(WorkflowExecutionIdentity.restoreFromContextMap(Map.of("source", "STUDIO_PROJECT_TEST",
                "projectId", 41L, "projectCode", "orders", "userId", "42", "projectTrusted", true,
                "userTrusted", true)).canResolveProjectCredential());
        assertFalse(WorkflowExecutionIdentity.forAgentExecution(42L, "other", identity).projectTrusted());
        when(credentialMapper.selectOne(any())).thenReturn(projectCredential(41L, "orders"));
        assertTrue(credentialService.resolve("cred_proj", identity).isPresent());
        when(credentialMapper.selectOne(any())).thenReturn(projectCredential(42L, "other"));
        assertTrue(credentialService.resolve("cred_proj", identity).isEmpty());
        var retrieval = executor.execute("""
                {"entryNodeId":"kr","exitNodeIds":["kr"],"nodes":[{"id":"kr","type":"KNOWLEDGE_RETRIEVAL","config":{
                  "knowledgeBaseCodes":["kb1"],"query":"input","evidencePolicy":"OPTIONAL"}}]}
                """, Map.of("message", "q", "userId", "forged-user"), identity);
        assertTrue(retrieval.success(), retrieval::code);
        // The forged request userId never becomes the ACL user: Knowledge sees an identity-less, open-bases-only call.
        var request = org.mockito.ArgumentCaptor.forClass(RuntimeKnowledgeRetrievalClient.KnowledgeRetrievalRequest.class);
        org.mockito.Mockito.verify(knowledgeClient).retrieve(request.capture());
        assertNull(request.getValue().getUserId());
    }

    private final ObjectMapper objectMapper = new ObjectMapper();
    private RuntimeWorkflowCredentialMapper credentialMapper;
    private RuntimeWorkflowCredentialService credentialService;
    private RuntimeWorkflowCredentialCipher cipher;
    private RuntimeKnowledgeRetrievalClient knowledgeClient;
    private RuntimeGraphSpecExecutor executor;

    @BeforeEach
    void setUp() {
        credentialMapper = mock(RuntimeWorkflowCredentialMapper.class);
        cipher = new RuntimeWorkflowCredentialCipher("test-secret-for-identity-unit-tests");
        credentialService = new RuntimeWorkflowCredentialService(
                credentialMapper,
                cipher,
                objectMapper);
        knowledgeClient = mock(RuntimeKnowledgeRetrievalClient.class);
        when(knowledgeClient.retrieve(any())).thenReturn(new KnowledgeRetrievalResult(
                200, "ok", new KnowledgeRetrievalData("q", java.util.List.of(), 0, "NO_EVIDENCE", true, java.util.Map.of())));
        executor = new RuntimeGraphSpecExecutor(
                objectMapper,
                mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class),
                knowledgeClient,
                new WorkflowHttpClient(objectMapper, WorkflowHttpEgressPolicy.permissiveForTests(), credentialService), null);
    }

    @Test
    void forgedProjectIdWithCorrectAgentProjectCodeIsRejected() throws Exception {
        RuntimeWorkflowCredentialEntity entity = projectCredential(9L, "other-project");
        when(credentialMapper.selectOne(any())).thenReturn(entity);

        WorkflowExecutionIdentity identity = WorkflowExecutionIdentity.fromAgent(1L, "demo");
        assertFalse(identity.authorizeProjectCredential(9L, "demo"),
                "conflicting id/code must not OR-match");
        assertTrue(credentialService.resolve("cred_proj", identity).isEmpty());

        // Correct code alone with matching credential code and matching id:
        RuntimeWorkflowCredentialEntity matched = projectCredential(1L, "demo");
        when(credentialMapper.selectOne(any())).thenReturn(matched);
        assertTrue(credentialService.resolve("cred_proj", identity).isPresent());
    }

    @Test
    void modelArgsCannotOverrideTrustedIdentityForCredentials() throws Exception {
        RuntimeWorkflowCredentialEntity entity = projectCredential(1L, "demo");
        when(credentialMapper.selectOne(any())).thenReturn(entity);

        WorkflowExecutionIdentity trusted = WorkflowExecutionIdentity.fromAgent(1L, "demo");
        Map<String, Object> forgedInput = Map.of(
                "message", "x",
                "projectId", 999L,
                "projectCode", "attacker");
        // Executor must use trusted identity object, not forged map values.
        assertTrue(credentialService.resolve("cred_proj", trusted).isPresent());
        assertTrue(credentialService.resolve("cred_proj",
                WorkflowExecutionIdentity.fromAgent(999L, "attacker")).isEmpty());

        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {"entryNodeId":"http","exitNodeIds":["http"],"nodes":[
                  {"id":"http","type":"HTTP_REQUEST","config":{
                    "method":"GET","url":"http://127.0.0.1:1/nope","credentialRef":"cred_proj"}}
                ]}
                """, forgedInput, trusted);
        // Credential authorized via trusted identity even though map has attacker project.
        assertFalse("RUNTIME_HTTP_CREDENTIAL_DENIED".equals(result.code()));
    }

    @Test
    void forgedUserIdDoesNotAffectKnowledgeAcl() {
        WorkflowExecutionIdentity trusted = WorkflowExecutionIdentity.fromAgent("default", 1L, "demo", "trusted-user");
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {"entryNodeId":"kr","exitNodeIds":["kr"],"nodes":[{"id":"kr","type":"KNOWLEDGE_RETRIEVAL","config":{
                  "knowledgeBaseCodes":["kb1"],"query":"input","evidencePolicy":"OPTIONAL"}}]}
                """, Map.of("message", "q", "userId", "forged-user"), trusted);

        ArgumentCaptor<KnowledgeRetrievalRequest> captor = ArgumentCaptor.forClass(KnowledgeRetrievalRequest.class);
        verify(knowledgeClient).retrieve(captor.capture());
        assertEquals("trusted-user", captor.getValue().getUserId());
        assertTrue(result.success(), result::code);
    }

    @Test
    void untrustedIdentityRejectsProjectCredentialButAllowsGlobal() throws Exception {
        RuntimeWorkflowCredentialEntity project = projectCredential(1L, "demo");
        when(credentialMapper.selectOne(any())).thenReturn(project);
        assertTrue(credentialService.resolve("cred_proj", WorkflowExecutionIdentity.untrustedDebug()).isEmpty());

        RuntimeWorkflowCredentialEntity global = new RuntimeWorkflowCredentialEntity();
        global.setCredentialRef("cred_global");
        global.setName("g");
        global.setType("BEARER");
        global.setScope("GLOBAL");
        global.setStatus("ACTIVE");
        global.setSecretJson(cipher.encrypt("{\"token\":\"t\"}"));
        when(credentialMapper.selectOne(any())).thenReturn(global);
        assertTrue(credentialService.resolve("cred_global", WorkflowExecutionIdentity.untrustedDebug()).isPresent());
        assertTrue(credentialService.resolve("cred_global", WorkflowExecutionIdentity.untrustedDebug()).isPresent());
    }

    private RuntimeWorkflowCredentialEntity projectCredential(Long projectId, String projectCode) throws Exception {
        RuntimeWorkflowCredentialEntity entity = new RuntimeWorkflowCredentialEntity();
        entity.setCredentialRef("cred_proj");
        entity.setName("p");
        entity.setType("BEARER");
        entity.setScope("PROJECT");
        entity.setStatus("ACTIVE");
        entity.setProjectId(projectId);
        entity.setProjectCode(projectCode);
        entity.setSecretJson(cipher.encrypt("{\"token\":\"t\"}"));
        return entity;
    }
}
