package com.enterprise.ai.runtime.sandbox;

import org.springframework.http.HttpStatus;

/**
 * Governed domain exception for Runtime sandbox administration and corrupted persistent config guards.
 * Carries an HTTP status and a user-facing Chinese error message for {@code /internal/runtime/sandbox/admin}.
 */
public final class SandboxAdminException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public SandboxAdminException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status == null ? HttpStatus.INTERNAL_SERVER_ERROR : status;
        this.code = code == null ? "SANDBOX_ADMIN_ERROR" : code;
    }

    public SandboxAdminException(HttpStatus status, String code, String message, Throwable cause) {
        super(message, cause);
        this.status = status == null ? HttpStatus.INTERNAL_SERVER_ERROR : status;
        this.code = code == null ? "SANDBOX_ADMIN_ERROR" : code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public static SandboxAdminException badRequest(String message) {
        return new SandboxAdminException(HttpStatus.BAD_REQUEST, "SANDBOX_ADMIN_BAD_REQUEST", message);
    }

    public static SandboxAdminException unauthorized(String message) {
        return new SandboxAdminException(HttpStatus.UNAUTHORIZED, "SANDBOX_ADMIN_UNAUTHORIZED", message);
    }

    public static SandboxAdminException forbidden(String message) {
        return new SandboxAdminException(HttpStatus.FORBIDDEN, "SANDBOX_ADMIN_FORBIDDEN", message);
    }

    public static SandboxAdminException notFound(String message) {
        return new SandboxAdminException(HttpStatus.NOT_FOUND, "SANDBOX_ADMIN_NOT_FOUND", message);
    }

    public static SandboxAdminException conflict(String message) {
        return new SandboxAdminException(HttpStatus.CONFLICT, "SANDBOX_ADMIN_CONFLICT", message);
    }

    public static SandboxAdminException corrupted(String message) {
        return new SandboxAdminException(HttpStatus.INTERNAL_SERVER_ERROR, "SANDBOX_CONFIG_CORRUPTED", message);
    }

    public static SandboxAdminException corrupted(String message, Throwable cause) {
        return new SandboxAdminException(HttpStatus.INTERNAL_SERVER_ERROR, "SANDBOX_CONFIG_CORRUPTED", message, cause);
    }

    public static SandboxAdminException unavailable(String message) {
        return new SandboxAdminException(HttpStatus.SERVICE_UNAVAILABLE, "SANDBOX_ADMIN_UNAVAILABLE", message);
    }
}
