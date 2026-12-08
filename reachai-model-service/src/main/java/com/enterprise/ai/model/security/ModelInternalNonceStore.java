package com.enterprise.ai.model.security;

import com.enterprise.ai.common.internalauth.JdbcReplayNonceStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** Model-owned replay store, shared across replicas and retained across restarts. */
@Component
public class ModelInternalNonceStore {

    private final JdbcReplayNonceStore delegate;

    public ModelInternalNonceStore(JdbcTemplate jdbc) {
        this.delegate = new JdbcReplayNonceStore(jdbc, "model_internal_auth_nonce");
    }

    public boolean tryConsume(String caller, String nonce, Duration ttl) {
        try {
            return delegate.tryConsume(caller, nonce, System.currentTimeMillis(), ttl, Integer.MAX_VALUE);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
}
