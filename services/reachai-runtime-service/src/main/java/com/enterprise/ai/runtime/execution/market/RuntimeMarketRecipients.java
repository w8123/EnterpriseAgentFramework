package com.enterprise.ai.runtime.execution.market;

import java.util.Map;
import java.util.Set;

/** Project membership is resolved from Runtime's Agent owner, never from a requested project. */
public interface RuntimeMarketRecipients {
    record Owner(Long projectId) {}
    Owner agent(String id);
    Map<String,Owner> agents(Set<Long> projectIds, boolean enterprise);
}
