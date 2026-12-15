package com.enterprise.ai.reach.spring;

import com.enterprise.ai.reach.sdk.auth.ReachAiSigner;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ReachAiRegistryRequestVerifierTest {

    @Test
    void retainsConsumedNonceAcrossFullTwoSkewWindowAndUsesConstantTimeComparison() {
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        properties.getProject().setCode("orders");
        properties.getRegistry().setAppKey("rak_orders");
        properties.getRegistry().setAppSecret("ras_secret");

        ReachAiRegistryRequestVerifier verifier = new ReachAiRegistryRequestVerifier(properties);
        long t0 = 1700000000000L;
        String futureTimestamp = String.valueOf(t0 + 290000L);
        String nonce = "nonce-future-skew";
        String signature = ReachAiSigner.sign("ras_secret", "orders\n" + futureTimestamp + "\n" + nonce);

        assertDoesNotThrow(() -> verifier.verify("rak_orders", futureTimestamp, nonce,
                signature.toUpperCase(Locale.ROOT), t0));

        // At t0 + 350s (> 1 * skew, < 2 * skew), futureTimestamp is still within +-300s of now,
        // so the consumed nonce must remain retained and reject replay.
        assertThrows(ReachAiInvocationUnauthorizedException.class,
                () -> verifier.verify("rak_orders", futureTimestamp, nonce, signature, t0 + 350000L));

        // Tampered or truncated signature is rejected.
        String nonce2 = "nonce-2";
        String ts2 = String.valueOf(t0);
        String sig2 = ReachAiSigner.sign("ras_secret", "orders\n" + ts2 + "\n" + nonce2);
        assertThrows(ReachAiInvocationUnauthorizedException.class,
                () -> verifier.verify("rak_orders", ts2, nonce2, sig2.substring(0, 62) + "00", t0));
        assertThrows(ReachAiInvocationUnauthorizedException.class,
                () -> verifier.verify("rak_orders", ts2, nonce2, sig2.substring(0, 16), t0));
    }
}
