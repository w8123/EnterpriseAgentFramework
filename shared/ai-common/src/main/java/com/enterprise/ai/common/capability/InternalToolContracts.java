package com.enterprise.ai.common.capability;

import java.util.List;
import java.util.Map;

/** A bounded, project-scoped read of owner facts. Missing entries grant nothing. */
public final class InternalToolContracts {
    private InternalToolContracts() {}
    public static final int BATCH_SIZE = 200;

    public record Request(long projectId, String projectCode, List<String> methods, List<String> apis,
                          boolean includeDefaults) {}

    public record Result(long projectId, String projectCode, Map<String, Map<String, Object>> methods,
                         Map<String, HttpApiConsoleContracts.McpContractView> apis,
                         List<InputDefaultPolicy> enabledDefaults) {}
}
