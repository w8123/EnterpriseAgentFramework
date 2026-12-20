package com.enterprise.ai.runtime.supervisor;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class DocumentWorkspaceDeliveryTest {
    private final SupervisorWorkspaceToolbox toolbox = new SupervisorWorkspaceToolbox(new ObjectMapper());

    private SupervisorWorkspaceToolbox.Session open(String mode) {
        var session = toolbox.open(Map.of("workspace", Map.of(
                "type","document", "documentId","d-1", "title","约定", "revision",3,"mode",mode,
                "blocks",List.of(Map.of("id","p-1","kind","paragraph","text","预付40%")))), null);
        assertNotNull(session);
        session.bindOfficeBridge(new SupervisorWorkspaceToolbox.OfficeArtifactBridge() {
            public Optional<String> publishDocument(String file, String text) { return Optional.empty(); }
            public boolean containsDocument(String id) { return "current-docx".equals(id); }
        });
        return session;
    }

    @Test
    void onlyExplicitlyPresentedOutputFromThisTurnReachesTheEditor() {
        var session = open("suggest");
        assertFalse(session.toResultMap().containsKey("artifactId"));
        var refused = session.invoke("workspace_present_artifact", Map.of("artifactId","old-output"));
        assertFalse(SupervisorPromptSupport.isSuccessfulToolResult(refused));
        assertFalse(session.toResultMap().containsKey("artifactId"));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(
                session.invoke("workspace_present_artifact",Map.of("artifactId","current-docx"))));
        assertEquals("current-docx",session.toResultMap().get("artifactId"));
        var other = open("read");
        assertFalse(SupervisorPromptSupport.isSuccessfulToolResult(
                other.invoke("workspace_present_artifact",Map.of("artifactId","current-docx"))));
        assertFalse(other.toResultMap().containsKey("artifactId"));
    }

    @Test
    void proposedTextIsTiedToExactOriginalButDoesNotMutateIt() {
        var s = open("suggest");
        var payload = Map.<String,Object>of("suggestions",List.of(Map.of("blockId","p-1",
                "start",2,"end",5,"quote","40%","replacement","30%","reason","核对台账")));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(
                s.invoke("workspace_propose_suggestions",payload)));
        assertEquals(1, ((List<?>)s.toResultMap().get("suggestions")).size());
        assertEquals("预付40%",s.workspace().blocks().get(0).text());
        assertFalse(SupervisorPromptSupport.isSuccessfulToolResult(s.invoke("workspace_propose_suggestions",
                Map.of("suggestions",List.of(Map.of("blockId","p-1","start",2,"end",5,"quote","50%",
                        "replacement","30%","reason","核对台账"))))));
        assertEquals(1, ((List<?>)s.toResultMap().get("suggestions")).size());
    }
}
