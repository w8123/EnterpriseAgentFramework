package com.enterprise.ai.control.compat;

import feign.FeignException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import java.util.Map;

/** Preserve owner declaration rejections so a Starter retries only transient registration failures. */
@RestControllerAdvice(assignableTypes = {SdkAgentRegistrationController.class, RegistryOperationsCompatibilityController.class})
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SdkRegistrationExceptionHandler {
    @ExceptionHandler(FeignException.class)
    public ResponseEntity<?> upstreamFailure(FeignException failure) {
        int status = failure.status();
        if (status >= 400 && status < 500) {
            return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(failure.content());
        }
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("message", "Registry service unavailable"));
    }
}
