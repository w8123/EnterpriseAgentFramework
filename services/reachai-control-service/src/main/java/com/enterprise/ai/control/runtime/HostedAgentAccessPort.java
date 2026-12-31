package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.agent.HostedAgentAccess;

/** Recheck the entry grant in addition to the caller chain on every hosted operation. */
public interface HostedAgentAccessPort {
    long requireProjectLogin(String project, String agent, String slug, String session, String tenant, String external, java.util.List<String> roles);
    void requireWriteLogin(String project, String agent, String version, long user, String session, String target);
    void requireConditionRead(String project, String agent, String version, long user, String session, String source);
    void requireTarget(HostedAgentAccess host, long user, String kind, String agent, String version, String source);
}
