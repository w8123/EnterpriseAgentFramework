package com.enterprise.ai.control.a2a.domain;

import java.time.LocalDateTime;

/** The retention deadline is exclusive for history, dispatch and management reads. */
public final class A2aContentRetention {
    private A2aContentRetention() {}

    public static boolean expired(LocalDateTime deletedAt, LocalDateTime expiresAt, LocalDateTime now) {
        return deletedAt != null || expiresAt != null && !expiresAt.isAfter(now);
    }

    public static boolean available(String ciphertext, LocalDateTime deletedAt,
                                    LocalDateTime expiresAt, LocalDateTime now) {
        return ciphertext != null && !ciphertext.isBlank() && !expired(deletedAt, expiresAt, now);
    }
}
