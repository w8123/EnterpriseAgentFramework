package com.enterprise.ai.reach.spring;

import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationToken;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.context.request.WebRequest;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReachAiInvocationExceptionHandlerTest {

    private final ReachAiInvocationExceptionHandler handler = new ReachAiInvocationExceptionHandler();

    @AfterEach
    void tearDown() {
        ReachAiInvocationContextHolder.clear();
    }

    @Test
    void returnsStructuredBadRequestForReachAiSignedInvocation() throws Exception {
        WebRequest request = mock(WebRequest.class);
        when(request.getHeader(ReachAiInvocationToken.HEADER_NAME)).thenReturn("signed.jwt.token");
        BeanPropertyBindingResult binding = new BeanPropertyBindingResult(new Object(), "query");
        binding.addError(new FieldError("query", "checkDate", "must not be blank"));
        BindException ex = new BindException(binding);

        ResponseEntity<Map<String, Object>> response = handler.handleBindException(ex, request);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals(false, response.getBody().get("success"));
        assertEquals("400", response.getBody().get("code"));
        assertEquals("checkDate", response.getBody().get("missingParameter"));
        assertEquals(Collections.singletonList("checkDate"),
                (List<?>) response.getBody().get("invalidParameters"));
    }

    @Test
    void rethrowsParameterExceptionForNormalBusinessBrowserRequest() {
        WebRequest request = mock(WebRequest.class);
        when(request.getDescription(false)).thenReturn("uri=/api/demo/stats");
        BeanPropertyBindingResult binding = new BeanPropertyBindingResult(new Object(), "query");
        binding.addError(new FieldError("query", "checkDate", "must not be blank"));
        BindException ex = new BindException(binding);

        assertThrows(BindException.class, () -> handler.handleBindException(ex, request));
    }
}
