package com.enterprise.ai.control.client.runtime;

/** Canonical Runtime paths used when signing exact request bytes. */
public final class RuntimeAgentExecutionInternalClient {
    private RuntimeAgentExecutionInternalClient() { }

    public static final String EXECUTE_PATH = "/internal/runtime/agents/execute";
    public static final String ACTIVE_INPUT_PATH = "/internal/runtime/agents/active-input";
    public static final String CHAT_OPTIONS_PATH = "/internal/runtime/agents/chat-options";
    public static final String DOCUMENT_PATH = "/internal/runtime/documents/execute";
    public static final String EXECUTE_STREAM_PATH = "/internal/runtime/agents/execute/stream";
    public static final String SESSION_PATH_PREFIX = "/internal/runtime/agents/sessions/";
}
