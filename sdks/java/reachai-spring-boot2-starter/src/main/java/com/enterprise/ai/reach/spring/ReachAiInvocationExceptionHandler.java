package com.enterprise.ai.reach.spring;

import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationToken;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Normalizes ReachAI signed invocation auth and parameter-binding failures to deterministic 401/400
 * JSON responses before generic business {@code @ExceptionHandler(Exception.class)} handlers turn
 * them into opaque HTTP 500 errors. Uses only Spring abstractions so it runs on Boot 2 and Boot 3.
 */
@ControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ReachAiInvocationExceptionHandler {

    @ExceptionHandler(ReachAiInvocationUnauthorizedException.class)
    public ResponseEntity<Map<String, Object>> handleUnauthorized(ReachAiInvocationUnauthorizedException ex) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("success", false);
        body.put("code", String.valueOf(HttpStatus.UNAUTHORIZED.value()));
        body.put("message", ex.getMessage());
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED.value()).body(body);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Map<String, Object>> handleTypeMismatch(MethodArgumentTypeMismatchException ex,
                                                                  WebRequest request) {
        if (!isReachAiInvocationRequest(request)) {
            throw ex;
        }
        List<String> params = new ArrayList<String>();
        if (ex.getName() != null && !ex.getName().trim().isEmpty()) {
            params.add(ex.getName().trim());
        }
        return invalidParameterResponse(params, "Parameter type mismatch: " + ex.getName());
    }

    @ExceptionHandler(BindException.class)
    public ResponseEntity<Map<String, Object>> handleBindException(BindException ex,
                                                                   WebRequest request)
            throws BindException {
        if (!isReachAiInvocationRequest(request)) {
            throw ex;
        }
        return invalidParameterResponse(extractFieldNames(ex.getBindingResult().getFieldErrors()),
                "Request parameter validation failed");
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> handleNotReadable(HttpMessageNotReadableException ex,
                                                                 WebRequest request) {
        if (!isReachAiInvocationRequest(request)) {
            throw ex;
        }
        return invalidParameterResponse(new ArrayList<String>(), "Malformed JSON request body");
    }

    private static boolean isReachAiInvocationRequest(WebRequest request) {
        if (ReachAiInvocationContextHolder.get() != null) {
            return true;
        }
        if (request == null) {
            return false;
        }
        String token = request.getHeader(ReachAiInvocationToken.HEADER_NAME);
        if (token != null && !token.trim().isEmpty()) {
            return true;
        }
        String description = request.getDescription(false);
        return description != null && description.contains("/reachai/capabilities/");
    }

    private static List<String> extractFieldNames(List<FieldError> errors) {
        Set<String> names = new LinkedHashSet<String>();
        if (errors != null) {
            for (FieldError error : errors) {
                if (error != null && error.getField() != null && !error.getField().trim().isEmpty()) {
                    names.add(error.getField().trim());
                }
            }
        }
        return new ArrayList<String>(names);
    }

    static ResponseEntity<Map<String, Object>> invalidParameterResponse(List<String> invalidParameters,
                                                                         String message) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("success", false);
        body.put("code", String.valueOf(HttpStatus.BAD_REQUEST.value()));
        body.put("errorType", "INVALID_PARAMETER");
        if (invalidParameters != null && !invalidParameters.isEmpty()) {
            body.put("invalidParameters", invalidParameters);
            body.put("missingParameter", invalidParameters.get(0));
        }
        body.put("message", message == null ? "Invalid request parameter" : message);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST.value()).body(body);
    }
}
