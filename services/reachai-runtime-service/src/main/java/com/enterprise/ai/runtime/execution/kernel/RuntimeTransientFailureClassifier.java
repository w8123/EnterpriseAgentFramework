package com.enterprise.ai.runtime.execution.kernel;

import feign.FeignException;
import org.springframework.web.client.HttpStatusCodeException;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Classifies upstream transport and service failures for fail-closed node retry.
 * Only known transient errors (timeouts, I/O resets, HTTP 408/429/500/502/503/504) return {@code true}.
 */
final class RuntimeTransientFailureClassifier {

    private static final int MAX_CAUSE_DEPTH = 10;
    private static final Pattern HTTP_STATUS_PATTERN = Pattern.compile("\\bHTTP\\s+(\\d{3})\\b", Pattern.CASE_INSENSITIVE);

    private RuntimeTransientFailureClassifier() {
    }

    static boolean isRetryableHttpStatus(int status) {
        return status == 408 || status == 429 || status == 500 || status == 502 || status == 503 || status == 504;
    }

    static boolean isTransient(Throwable throwable) {
        if (throwable == null) {
            return false;
        }
        Throwable cursor = throwable;
        for (int depth = 0; depth < MAX_CAUSE_DEPTH && cursor != null; depth++, cursor = cursor.getCause()) {
            if (cursor instanceof IllegalArgumentException || cursor instanceof SecurityException) {
                return false;
            }
            if (cursor instanceof FeignException feignEx) {
                int status = feignEx.status();
                return status <= 0 || isRetryableHttpStatus(status);
            }
            if (cursor instanceof HttpStatusCodeException httpEx) {
                return isRetryableHttpStatus(httpEx.getStatusCode().value());
            }
            if (cursor instanceof IOException || cursor instanceof TimeoutException) {
                return true;
            }
        }
        cursor = throwable;
        for (int depth = 0; depth < MAX_CAUSE_DEPTH && cursor != null; depth++, cursor = cursor.getCause()) {
            String message = cursor.getMessage();
            if (message == null || message.isBlank()) {
                continue;
            }
            Matcher matcher = HTTP_STATUS_PATTERN.matcher(message);
            if (matcher.find()) {
                try {
                    int status = Integer.parseInt(matcher.group(1));
                    return isRetryableHttpStatus(status);
                } catch (NumberFormatException ignored) {
                    // Fall through to keyword inspection.
                }
            }
            String lower = message.toLowerCase(Locale.ROOT);
            if (lower.contains("rate_limit")
                    || lower.contains("rate limit")
                    || lower.contains("too many requests")
                    || lower.contains("temporarily unavailable")
                    || lower.contains("service unavailable")
                    || lower.contains("bad gateway")
                    || lower.contains("gateway timeout")
                    || lower.contains("timed out")
                    || lower.contains("timeout")
                    || lower.contains("connection reset")
                    || lower.contains("connection refused")) {
                return true;
            }
        }
        return false;
    }
}
