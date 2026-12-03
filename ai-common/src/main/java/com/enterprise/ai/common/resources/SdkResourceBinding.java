package com.enterprise.ai.common.resources;

import java.util.List;

/** Project alias and the exact authorized target captured when ReachAI accepted an SDK definition. */
public record SdkResourceBinding(String kind, String alias, String target, String workspaceId) {
    public static SdkResourceBinding model(String alias, String modelInstanceId) {
        return new SdkResourceBinding("MODEL", alias, modelInstanceId, null);
    }

    public static SdkResourceBinding knowledge(String alias, long baseId, String workspaceId) {
        return new SdkResourceBinding("KNOWLEDGE", alias, Long.toString(baseId), workspaceId);
    }

    public static SdkResourceBinding executor(String alias) {
        return new SdkResourceBinding("EXECUTOR", alias, "ANALYZE_READONLY", null);
    }

    public record Check(Long projectId, String projectCode, List<SdkResourceBinding> bindings) { }
    public record Decision(boolean allowed) { }
}
