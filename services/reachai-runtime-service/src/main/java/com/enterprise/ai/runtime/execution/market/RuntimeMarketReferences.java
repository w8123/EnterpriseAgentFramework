package com.enterprise.ai.runtime.execution.market;

import com.enterprise.ai.runtime.execution.market.RuntimeMarketConnections.App;
import java.util.List;
import java.util.Set;

/** Owner-local projections, without exposing Agent prompts or graph contents to connection administrators. */
public interface RuntimeMarketReferences {
    record Binding(String appKind, String appId, String state, Long versionId, String nodeId) {}
    record Reference(MarketBinding pin, Binding binding) {}
    List<Reference> references(Set<App> grants);
}
