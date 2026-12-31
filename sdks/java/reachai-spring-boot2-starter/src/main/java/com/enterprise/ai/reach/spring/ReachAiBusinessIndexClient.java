package com.enterprise.ai.reach.spring;

import com.enterprise.ai.reach.sdk.bizindex.ReachBusinessIndex;
import com.enterprise.ai.reach.sdk.client.ReachAiResources;

/** Spring facade sharing the Java 8 SDK's signing, projection and response validation. */
public class ReachAiBusinessIndexClient {
    private final ReachAiResources resources;

    public ReachAiBusinessIndexClient(ReachAiRegistryProperties properties, ReachAiRegistryTransport transport) {
        resources = new ReachAiResources(() -> ReachAiRegistryAutoConfiguration.buildClientConfig(properties),
                (url, headers, bytes) -> transport.exchange("POST", url, headers, bytes));
    }

    public ReachBusinessIndex index(String code) {
        return resources.businessIndex(code);
    }
}
