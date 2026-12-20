package com.enterprise.ai.runtime.internalauth;

import com.enterprise.ai.common.internalauth.JdbcReplayNonceStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Database primary key preserves replay protection across replicas; no live nonce is evicted. */
@Component
public class JdbcInternalAuthNonceStore implements InternalAuthNonceStore {

    private final JdbcReplayNonceStore delegate;

    public JdbcInternalAuthNonceStore(JdbcTemplate jdbcTemplate) {
        this.delegate = new JdbcReplayNonceStore(jdbcTemplate, "runtime_internal_auth_nonce");
    }

    @Override
    public boolean tryConsume(String caller, String nonce, long nowMillis, long ttlSeconds, int maxEntries) {
        return delegate.tryConsume(caller, nonce, nowMillis, ttlSeconds, maxEntries);
    }
}
