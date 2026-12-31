package com.enterprise.ai.control.runtime;

import java.util.Map;

/** Primary ownership only. Keys are CAPABILITY:<sourceRef> or PAGE:<pageKey>, values project-module:<id> to title. */
public interface AgentProjectModulePort {
    Map<String, Map<String, String>> groups(Long projectId, String projectCode);
}
