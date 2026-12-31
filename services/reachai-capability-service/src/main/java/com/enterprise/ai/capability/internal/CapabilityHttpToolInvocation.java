package com.enterprise.ai.capability.internal;

import java.util.Map;

public record CapabilityHttpToolInvocation(String method,
                                           String url,
                                           Object payload,
                                           Map<String, Object> metadata) {
}
