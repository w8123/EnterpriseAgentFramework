package com.enterprise.ai.runtime.execution.kernel;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeRetryBackoffTest {

    @Test
    void computesBoundedExponentialBackoffWithJitter() {
        assertEquals(0L, RuntimeGraphSpecExecutionEngine.computeRetryBackoffMs(0L, 1, 0.5D));
        assertEquals(0L, RuntimeGraphSpecExecutionEngine.computeRetryBackoffMs(-100L, 2, 0.5D));

        // Midpoint jitter (0.5 -> factor 1.0): 500, 1000, 2000, 4000, 8000, capped at 10000
        assertEquals(500L, RuntimeGraphSpecExecutionEngine.computeRetryBackoffMs(500L, 1, 0.5D));
        assertEquals(1000L, RuntimeGraphSpecExecutionEngine.computeRetryBackoffMs(500L, 2, 0.5D));
        assertEquals(2000L, RuntimeGraphSpecExecutionEngine.computeRetryBackoffMs(500L, 3, 0.5D));
        assertEquals(4000L, RuntimeGraphSpecExecutionEngine.computeRetryBackoffMs(500L, 4, 0.5D));
        assertEquals(8000L, RuntimeGraphSpecExecutionEngine.computeRetryBackoffMs(500L, 5, 0.5D));
        assertEquals(10_000L, RuntimeGraphSpecExecutionEngine.computeRetryBackoffMs(500L, 6, 0.5D));

        // +/-20% jitter bounds and hard ceiling at 10000ms
        assertEquals(800L, RuntimeGraphSpecExecutionEngine.computeRetryBackoffMs(1000L, 1, 0.0D));
        assertEquals(1200L, RuntimeGraphSpecExecutionEngine.computeRetryBackoffMs(1000L, 1, 1.0D));
        assertEquals(10_000L, RuntimeGraphSpecExecutionEngine.computeRetryBackoffMs(10_000L, 3, 1.0D));
    }

    @Test
    void classifiesTransientAndNonTransientFailures() {
        assertTrue(RuntimeTransientFailureClassifier.isTransient(new IllegalStateException("Model stream failed: HTTP 429 Too Many Requests")));
        assertTrue(RuntimeTransientFailureClassifier.isTransient(new IllegalStateException("Model stream failed: HTTP 503 Service Unavailable")));
        assertFalse(RuntimeTransientFailureClassifier.isTransient(new IllegalStateException("Model stream failed: HTTP 400 Bad Request")));
        assertFalse(RuntimeTransientFailureClassifier.isTransient(new IllegalStateException("Model stream failed: HTTP 401 Unauthorized")));
        assertFalse(RuntimeTransientFailureClassifier.isTransient(new IllegalArgumentException("timeout parameter invalid")));
    }
}
