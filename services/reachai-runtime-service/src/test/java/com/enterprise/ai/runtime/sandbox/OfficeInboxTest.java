package com.enterprise.ai.runtime.sandbox;

import static org.junit.jupiter.api.Assertions.*;

import com.enterprise.ai.runtime.sandbox.OfficeWorkspaceStore.Artifact;
import com.enterprise.ai.runtime.sandbox.OfficeWorkspaceStore.Scope;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OfficeInboxTest {
    @TempDir
    Path tempDir;

    @Test
    void shareReceivePersistenceAndIsolation() {
        OfficeWorkspaceStore store = new OfficeWorkspaceStore(new ObjectMapper(), tempDir.toString(), "local", java.util.Optional.empty());
        OfficeInbox inbox = new OfficeInbox(store);
        String payload = Base64.getEncoder().encodeToString("item,qty\nbook,3\n".getBytes(StandardCharsets.UTF_8));
        Scope aliceChat = new Scope("tenant1", "alice", "proj1", "agent1", "chat-1", 1L);
        Artifact uploaded = store.upload(aliceChat, "report.csv", payload);

        Artifact shared = inbox.share(aliceChat, uploaded.id(), "bob.smith+1@example.com");
        assertEquals("shared", shared.skill());
        assertDoesNotThrow(() -> UUID.fromString(shared.runId()));
        assertTrue(shared.inputIds().isEmpty());
        store.delete(aliceChat, uploaded.id());

        OfficeWorkspaceStore persistedStore = new OfficeWorkspaceStore(new ObjectMapper(), tempDir.toString(), "local", java.util.Optional.empty());
        OfficeInbox persistedInbox = new OfficeInbox(persistedStore);
        Scope bobInbox = OfficeInbox.scope("tenant1", "bob.smith+1@example.com", "proj1", "agent1");
        assertEquals("@office-inbox", bobInbox.sessionId());
        assertEquals(0L, bobInbox.epoch());
        assertEquals(1, persistedStore.list(bobInbox).size());
        assertThrows(IllegalArgumentException.class, () -> persistedInbox.share(bobInbox, shared.id(), "张三"));
        assertThrows(IllegalArgumentException.class, () -> persistedInbox.receive(bobInbox, shared.id()));
        assertThrows(RuntimeException.class, () -> persistedInbox.receive(aliceChat, shared.id()));

        Scope bobChat = new Scope("tenant1", "bob.smith+1@example.com", "proj1", "agent1", "chat-2", 2L);
        Artifact received = persistedInbox.receive(bobChat, shared.id());
        assertEquals("received", received.skill());
        assertDoesNotThrow(() -> UUID.fromString(received.runId()));
        assertNotEquals(shared.runId(), received.runId());
        assertTrue(received.inputIds().isEmpty());

        Artifact secondFile = persistedStore.upload(aliceChat, "notes.txt", payload);
        persistedInbox.share(aliceChat, secondFile.id(), "张三");
        assertThrows(IllegalArgumentException.class, () -> persistedInbox.share(aliceChat, secondFile.id(), null));
        for (String badRecipient : List.of("", "   ", "alice", "x".repeat(129), "../bob", "bad user", "@office-inbox", "bob@bad")) {
            assertThrows(IllegalArgumentException.class, () -> persistedInbox.share(aliceChat, secondFile.id(), badRecipient));
        }

        OfficeWorkspaceStore reloaded = new OfficeWorkspaceStore(new ObjectMapper(), tempDir.toString(), "local", java.util.Optional.empty());
        assertEquals(payload, reloaded.download(bobChat, received.id()).contentBase64());
        assertEquals(1, reloaded.list(bobInbox).size());
        assertEquals(1, reloaded.list(OfficeInbox.scope("tenant1", "张三", "proj1", "agent1")).size());
        assertTrue(reloaded.list(OfficeInbox.scope("tenant2", "张三", "proj1", "agent1")).isEmpty());
    }
}
