package com.enterprise.ai.runtime.memory;

import io.agentscope.core.state.AgentStateStore;
import org.springframework.stereotype.Component;

/** Erases session-scoped state without reading or logging its contents. */
@Component
public class RuntimeSessionStateEraser {

    private final AgentStateStore stateStore;
    private final RuntimeToolResultArtifactService artifactService;

    public RuntimeSessionStateEraser(
            AgentStateStore stateStore,
            RuntimeToolResultArtifactService artifactService) {
        this.stateStore = stateStore;
        this.artifactService = artifactService;
    }

    /** User clear: erase resumable state and ciphertext, retaining bounded artifact tombstones. */
    public void clearTransient(RuntimeConversationSessionEntity session) {
        stateStore.delete(session.getStateUserKey(), session.getStateSessionKey());
        artifactService.scrubSession(
                session.getStateUserKey(), session.getStateSessionKey());
    }

    /** Retention/manual erase: remove state plus all session-scoped artifact rows. */
    public void purgeAll(RuntimeConversationSessionEntity session) {
        stateStore.delete(session.getStateUserKey(), session.getStateSessionKey());
        artifactService.purgeSession(
                session.getStateUserKey(), session.getStateSessionKey());
    }
}
