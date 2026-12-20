package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;

import java.util.Map;

/** In-process marker created only from Control's signed, separate envelope field. Values remain untrusted. */
public record EmbedPageContext(Map<String, Object> facts) {
    private static final String KEY = "__embedPageObservation";
    public static final EmbedPageContext EMPTY = new EmbedPageContext(Map.of());

    public EmbedPageContext {
        facts = facts == null ? Map.of() : Map.copyOf(facts);
    }

    public static void attach(Map<String, Object> body, WorkflowExecutionIdentity identity,
                              Map<String, Object> page) {
        body.remove(KEY);
        if (page != null && !page.isEmpty() && identity != null && identity.userTrusted()
                && identity.source() == WorkflowExecutionIdentity.Source.EMBED_SESSION
                && identity.projectCode() != null && identity.projectCode().equals(body.get("projectCode"))
                && "EMBED".equals(body.get("entryType")) && !body.containsKey("interactionId")) {
            body.put(KEY, new EmbedPageContext(page));
        }
    }

    public static EmbedPageContext take(Map<String, Object> body) {
        return body.remove(KEY) instanceof EmbedPageContext page ? page : EMPTY;
    }

    @Override public String toString() { return "[ephemeral page context]"; }
}
