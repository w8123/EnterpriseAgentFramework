package com.enterprise.ai.control.platform;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.stereotype.Component;

/** Platform-owned read used by erasure: has any embed session (live or expired) carried this user id? */
@Component
public class PlatformEmbedSessionErasureLookup {
    private final PlatformEmbedSessionMapper sessions;

    public PlatformEmbedSessionErasureLookup(PlatformEmbedSessionMapper sessions) {
        this.sessions = sessions;
    }

    /** Expired sessions still protect business identities within their tenant. */
    public boolean anySession(String tenant, String userId) {
        var query = Wrappers.<PlatformEmbedSessionEntity>lambdaQuery()
                .eq(PlatformEmbedSessionEntity::getTenantId, tenant)
                .and(q -> q.eq(PlatformEmbedSessionEntity::getExternalUserId, userId)
                        .or().eq(PlatformEmbedSessionEntity::getGlobalUserId, userId));
        return sessions.selectCount(query) > 0;
    }
}
