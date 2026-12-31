package com.enterprise.ai.control.identity;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformAiManagedCardService.Target;
import com.enterprise.ai.control.identity.PlatformAiManagedCardService.TaskBinding;
import com.enterprise.ai.control.identity.PlatformAiManagedCardService.TaskBindings;
import com.enterprise.ai.control.managed.ControlManagedExecutionRuntimeClient;
import com.enterprise.ai.control.managed.ControlManagedExecutionRuntimeClient.ApprovalDecisionRequest;
import com.enterprise.ai.control.managed.ControlManagedExecutionRuntimeClient.ApprovalDecisionView;
import com.enterprise.ai.control.managed.ControlManagedExecutionRuntimeClient.ApprovalView;
import com.enterprise.ai.control.managed.ControlManagedExecutionRuntimeClient.ExecutionView;
import com.enterprise.ai.control.mcp.api.protocol.McpApprovalApp;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real independent review credentials and HTTP handlers, with a controlled owner-bound Runtime response. */
class PlatformAiManagedCardTest {
    private static final String ROOT = "/api/ai-review/managed/";
    private static final String ORIGIN = "https://review.example";
    private static final String TASK = "ait_" + "a".repeat(24);
    private static final String EXECUTION = "mex_" + "b".repeat(32);
    private static final String INTERACTION = "mei_" + "c".repeat(32);
    private final Target target = new Target(19L, TASK, EXECUTION, INTERACTION);
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final PlatformAuthenticatedSession owner = PlatformAiReviewSessionPersistenceTest.actor(42);
    private final PlatformAuthAuditService audit = mock(PlatformAuthAuditService.class);
    private final PlatformAiConnectionService connections = mock(PlatformAiConnectionService.class);
    private final TaskBindings tasks = mock(TaskBindings.class);
    private final ControlManagedExecutionRuntimeClient runtime = mock(ControlManagedExecutionRuntimeClient.class);
    private final LocalDateTime deadline = LocalDateTime.now().plusMinutes(30).withNano(0);
    private PlatformAiReviewSessionService pairing;
    private PlatformAiManagedCardService cards;
    private MockMvc mvc;
    private String token;
    private ObjectNode ui;

    @BeforeEach
    void setUp() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:managed_card_" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var db = new JdbcTemplate(source);
        db.execute("CREATE TABLE control_platform_ai_connection (id BIGINT PRIMARY KEY, user_id BIGINT, status VARCHAR(16),"
                + " revoked_at TIMESTAMP, expires_at TIMESTAMP)");
        db.update("INSERT INTO control_platform_ai_connection VALUES (19, 42, 'ACTIVE', NULL, ?)", owner.expiresAt());
        pairing = PlatformAiReviewSessionPersistenceTest.fixture(source, audit);
        token = pairing.exchange(pairing.issue(owner, 19).code(), 19).token();
        cards = new PlatformAiManagedCardService(pairing, connections, tasks, runtime, audit);
        var app = new McpApprovalApp("https://console.example", ORIGIN);
        mvc = MockMvcBuilders.standaloneSetup(new PlatformAiReviewController(
                        app, pairing, mock(PlatformAiCardService.class), cards))
                .addFilters(new PlatformAiReviewCorsFilter(app)).build();
        when(tasks.managedReviewBinding(TASK)).thenReturn(new TaskBinding("orders", EXECUTION));
        when(connections.permitsManagedReview(19, 42L, "orders")).thenReturn(true);
        when(runtime.get(EXECUTION, "default", "42")).thenReturn(execution("42", "WAITING_APPROVAL"));
        ui = json.createObjectNode().put("schema", "reachai.managed-executor.approval-ui.v1")
                .put("executionId", EXECUTION).put("interactionId", INTERACTION)
                .put("approvalRequestId", "0").put("approvalKind", "COMMAND");
        ui.putArray("actions").add("approve_once").add("reject");
        ui.putArray("command").add("git").add("status");
        when(runtime.approval(EXECUTION, "default", "42")).thenReturn(approval("WAITING_USER", deadline));
    }

    @Test
    void mcpReturnsOnlyAnOwnerBoundLocatorAndNeverReadsTheCommand() {
        var connection = new ConnectionIdentity(19L, "CODEX", owner);
        var pending = cards.status(connection, TASK);
        assertEquals(INTERACTION, pending.interactionId());
        assertEquals("orders", pending.projectCode());
        assertFalse(json.valueToTree(pending).has("command"));
        when(runtime.get(EXECUTION, "default", "42")).thenReturn(execution("42", "RUNNING"));
        assertNull(cards.status(connection, TASK).interactionId());
        verify(runtime, never()).approval(any(), any(), any());
        verifyNoDecision();
    }

    @ParameterizedTest
    @ValueSource(strings = {"approve", "reject"})
    void pairedCardSubmitsOnlyTheDisplayedRequestAndUsesTheActualRuntimeReceipt(String action) throws Exception {
        String body = json.writeValueAsString(target);
        var response = mvc.perform(post(ROOT + "preview").header("Origin", ORIGIN).header("Authorization", "Review " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.username").value("operator")).andExpect(jsonPath("$.uiRequest.command[1]").value("status"))
                .andReturn().getResponse().getContentAsByteArray();
        String digest = json.readTree(response).path("expectedDigest").textValue();
        assertTrue(digest.matches("[0-9a-f]{64}"));
        String requested = action.equals("approve") ? "APPROVE" : "REJECT";
        String effective = action.equals("approve") ? "accept" : "decline";
        var command = new ApprovalDecisionRequest(requested, "review:" + requested + ":" + digest);
        when(runtime.resolveApproval(EXECUTION, INTERACTION, command, "default", "42"))
                .thenReturn(new ApprovalDecisionView(EXECUTION, INTERACTION, "0", effective, 1, false, false));
        mvc.perform(post(ROOT + action).header("Origin", ORIGIN).header("Authorization", "Review " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(
                                json.<ObjectNode>valueToTree(target).put("expectedDigest", digest))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.decision").value(effective))
                .andExpect(jsonPath("$.expired").value(false));
        verify(runtime).resolveApproval(EXECUTION, INTERACTION, command, "default", "42");
        verify(audit).record(argThat(a -> "review_19".equals(a.sessionId())), eq("PLATFORM_AI_MANAGED_REVIEW_DECIDED"),
                eq("MANAGED_EXECUTION"), eq(EXECUTION), argThat(details -> digest.equals(details.get("expectedDigest"))
                        && !details.containsKey("command")));
    }

    @Test
    void credentialsAreNotInterchangeableWithMcpOrConsoleAndRevocationTakesEffect() throws Exception {
        var body = json.writeValueAsBytes(target);
        mvc.perform(post(ROOT + "approve").header("Origin", ORIGIN).header("Authorization", "Bearer rpi_abc")
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        mvc.perform(post(ROOT + "preview").header("Origin", ORIGIN).header("Authorization", "Review " + token)
                .header("Cookie", "session=a").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        mvc.perform(post(ROOT + "approve").header("Origin", "https://other.example").header("Authorization", "Review " + token)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        pairing.revoke(owner, 19);
        mvc.perform(post(ROOT + "preview").header("Origin", ORIGIN).header("Authorization", "Review " + token)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        verifyNoInteractions(runtime);
    }

    @Test
    void anotherInitiatorOrUnboundTaskCannotReadEvenThePreview() {
        when(runtime.get(EXECUTION, "default", "42")).thenReturn(execution("43", "WAITING_APPROVAL"));
        assertForbidden();
        when(tasks.managedReviewBinding(TASK)).thenReturn(null);
        assertForbidden();
        verify(runtime, never()).approval(any(), any(), any());
        verifyNoDecision();
    }

    @Test
    void rechecksDelegatedPermissionAndEveryDisplayedFieldAfterConfirmation() {
        String digest = cards.preview(token, target).expectedDigest();
        when(connections.permitsManagedReview(19, 42L, "orders")).thenReturn(false);
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> cards.decide(token, target, digest, true)).getStatusCode().value());
        when(connections.permitsManagedReview(19, 42L, "orders")).thenReturn(true);
        ui.putArray("command").add("git").add("fetch");
        assertConflict(digest);
        ui.putArray("command").add("git").add("status");
        when(runtime.approval(EXECUTION, "default", "42")).thenReturn(approval("WAITING_USER", deadline.plusMinutes(1)));
        assertConflict(digest);
        when(runtime.approval(EXECUTION, "default", "42")).thenReturn(approval("WAITING_USER", deadline.minusHours(1)));
        assertConflict(digest);
        when(runtime.approval(EXECUTION, "default", "42")).thenReturn(approval("RESUMING", deadline));
        assertConflict(digest);
        when(runtime.get(EXECUTION, "default", "42")).thenReturn(execution("42", "CANCELLING"));
        assertConflict(digest);
        verifyNoDecision();
    }

    @Test
    void missingOrClippedCommandsAndFileChangesRequireTheConsole() {
        for (String value : new String[]{"", "git fetch…", "git <redacted>", "cat <external-path>"}) {
            ui.putArray("command").add(value);
            assertUnsupported();
        }
        ui.remove("command");
        assertUnsupported();
        var command = ui.putArray("command");
        for (int i = 0; i < 50; i++) command.add("part");
        assertUnsupported();
        ui.putArray("command").add("git").add("status");
        ui.put("approvalKind", "FILE_CHANGE");
        assertUnsupported();
        verifyNoDecision();
    }

    @Test
    void approvalCrossingTheDeadlineCanOnlyReturnTheDeclineReceipt() {
        ui.putArray("command").add("\"<external-path> Files\\WindowsApps\\codex\\pwsh.exe\" -Command 'Get-FileHash ./sample.txt'");
        String digest = cards.preview(token, target).expectedDigest();
        when(runtime.resolveApproval(eq(EXECUTION), eq(INTERACTION), any(), eq("default"), eq("42")))
                .thenReturn(new ApprovalDecisionView(EXECUTION, INTERACTION, "0", "decline", 1, true, false));
        var receipt = cards.decide(token, target, digest, true);
        assertTrue(receipt.expired());
        assertEquals("decline", receipt.decision());
    }

    private void verifyNoDecision() {
        verify(runtime, never()).resolveApproval(any(), any(), any(), any(), any());
    }

    private void assertForbidden() {
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> cards.preview(token, target)).getStatusCode().value());
    }

    private void assertConflict(String digest) {
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> cards.decide(token, target, digest, true)).getStatusCode().value());
    }

    private void assertUnsupported() {
        assertEquals(422, assertThrows(ResponseStatusException.class,
                () -> cards.preview(token, target)).getStatusCode().value());
    }

    private ApprovalView approval(String status, LocalDateTime expiry) {
        return new ApprovalView("reachai.managed-executor.approval.v1", EXECUTION, INTERACTION, "0", status,
                ui, expiry, LocalDateTime.now());
    }

    private ExecutionView execution(String userId, String state) {
        return new ExecutionView(EXECUTION, "default", "ORDERS", userId, "AI_CODING_TASK", TASK,
                "CODEX", "ANALYZE_READONLY", null, "PROJECT_DEFAULT", "f".repeat(64), state, "PENDING",
                INTERACTION, "0", 1, 0, 60, 1800, 3, false, null, null,
                LocalDateTime.now(), LocalDateTime.now(), null, null, null);
    }
}
