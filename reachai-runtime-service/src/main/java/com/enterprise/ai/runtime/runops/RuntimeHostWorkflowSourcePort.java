package com.enterprise.ai.runtime.runops;

import java.util.List;

/** Resolves and locks the authoritative SDK workflow source for host-reported JVM run events. */
public interface RuntimeHostWorkflowSourcePort {

    record HostSource(Long projectId, String workflowId, String slug, String name, Long revision, List<String> stepIds) { }

    HostSource lockHostSource(String projectCode, String code);

    String workflowKeySlug(String projectCode, String code);
}
