package com.enterprise.ai.internalauth;

import com.enterprise.ai.common.internalauth.JdbcReplayNonceStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Shared replay store for signed Knowledge ingress across all replicas. The database primary
 * key keeps replay protection without Redis, so Knowledge needs no extra infrastructure.
 */
@Component
public class KnowledgeInternalNonceStore {

    private final JdbcReplayNonceStore delegate;

    public KnowledgeInternalNonceStore(JdbcTemplate jdbcTemplate) {
        this.delegate = new JdbcReplayNonceStore(jdbcTemplate, "knowledge_internal_auth_nonce");
    }

    /** Database unavailability fails closed; accepting a replay is never a fallback. */
    public boolean tryConsume(String caller, String nonce, Duration ttl) {
        try {
            return delegate.tryConsume(caller, nonce, System.currentTimeMillis(), ttl, Integer.MAX_VALUE);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
}
