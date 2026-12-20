package com.enterprise.ai.agent.capability.catalog.scan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ProjectBackgroundTest {
    @Test
    void detectsCredentialHeadersWithoutRejectingOrdinaryHeaderNames() {
        assertEquals("X-ReachAI-Trace: test", ProjectBackground.normalize(" X-ReachAI-Trace: test "));
        assertEquals("X-ReachAI-Key", ProjectBackground.normalize("X-ReachAI-Key"));
        for (String suffix : java.util.List.of("Key", "SECRET", "Token", "Signature")) {
            assertThrows(IllegalArgumentException.class,
                    () -> ProjectBackground.normalize("说明 X-ReachAI-App-" + suffix + "  =  example"));
        }
    }
}
