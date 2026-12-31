package com.enterprise.ai.reach.spring;

import com.enterprise.ai.reach.sdk.annotation.ReachCapability;
import com.enterprise.ai.reach.sdk.annotation.ReachParam;
import com.enterprise.ai.reach.sdk.capability.ReachCapabilityParameter;
import com.enterprise.ai.reach.sdk.capability.ReachCapabilityScanner;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ReachCapabilityTimeTest {
    private static final String START = "2026-02-01T08:01:00";
    private static final String END = "2026-02-28T23:59:59.999";
    private static final String OFFSET = "2026-02-28T23:59:59+08:00";
    private final CalendarApi api = new CalendarApi();
    private final ReachCapabilityInvoker invoker = new ReachCapabilityInvoker(new Object[]{api});

    static class Window {
        @ReachParam public LocalDateTime[] interval;
        @ReachParam public LocalDate day;
        @ReachParam public OffsetDateTime cutoff;
    }

    static class CalendarApi {
        int called;

        @ReachCapability
        Window search(@ReachParam(name = "request") Window request) {
            called++;
            return request;
        }

        @ReachCapability
        List<LocalDate> days(@ReachParam(name = "values") List<LocalDate> values) {
            called++;
            return values;
        }

        @ReachCapability
        LocalDateTime at(@ReachParam(name = "when") LocalDateTime when) {
            called++;
            return when;
        }
    }

    @Test
    void schemaDeclaresDateStringsAndStringArrayItems() {
        Map<String, ReachCapabilityParameter> parameters = new LinkedHashMap<>();
        ReachCapabilityScanner.scanClasses(CalendarApi.class).forEach(d ->
                d.getParameters().forEach(p -> parameters.put(p.getName(), p)));
        assertEquals("string", parameters.get("when").getType());
        assertEquals("string", parameters.get("request.day").getType());
        assertEquals("string", parameters.get("request.cutoff").getType());
        assertEquals("array", parameters.get("request.interval").getType());
        assertEquals("string", parameters.get("request.interval").getItemsType());
        assertEquals("string", parameters.get("values").getItemsType());
    }

    @Test
    void bindsFlatAndWrappedRequestsWithoutChangingOffsetOrPrecision() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("interval", Arrays.asList(START, END));
        fields.put("day", "2026-02-01");
        fields.put("cutoff", OFFSET);
        checkWindow((Window) invoker.invoke("search", fields));
        checkWindow((Window) invoker.invoke("search", Collections.singletonMap("request", fields)));
        assertEquals(2, api.called);
    }

    private void checkWindow(Window query) {
        assertArrayEquals(new LocalDateTime[]{LocalDateTime.parse(START), LocalDateTime.parse(END)}, query.interval);
        assertEquals(LocalDate.parse("2026-02-01"), query.day);
        assertEquals(OffsetDateTime.parse(OFFSET), query.cutoff);
    }

    @Test
    void bindsScalarAndTypedMethodCollections() {
        assertEquals(Collections.singletonList(LocalDate.of(2026, 2, 1)),
                invoker.invoke("days", Collections.singletonMap("values", Collections.singletonList("2026-02-01"))));
        assertEquals(LocalDateTime.parse(START), invoker.invoke("at", Collections.singletonMap("when", START)));
    }

    @Test
    void invalidRangeNeverCallsBusinessMethodAndReportsSafeParameterError() {
        ReachCapabilityEndpoint endpoint = new ReachCapabilityEndpoint(invoker,
                new ReachCapabilityInvocationVerifier(ReachCapabilityEndpointTest.invocationProperties()), Collections.emptyList());
        String invalid = "2026-02-30T10:15:00";
        Object response = endpoint.invoke("search", ReachCapabilityEndpointTest.signedToken("search"),
                Collections.singletonMap("interval", Arrays.asList(START, invalid)));
        assertEquals(0, api.called);
        ResponseEntity<?> error = (ResponseEntity<?>) response;
        assertEquals(400, error.getStatusCode().value());
        Map<?, ?> detail = (Map<?, ?>) error.getBody();
        assertEquals("INVALID_PARAMETER", detail.get("errorType"));
        assertEquals(Collections.singletonList("interval"), detail.get("invalidParameters"));
        assertFalse(detail.toString().contains(invalid));
    }

    @Test
    void rejectsNonDateObjectsAndDoesNotEchoUnrecognizedNames() {
        ReachCapabilityEndpoint endpoint = new ReachCapabilityEndpoint(invoker,
                new ReachCapabilityInvocationVerifier(ReachCapabilityEndpointTest.invocationProperties()), Collections.emptyList());
        ResponseEntity<?> unknown = (ResponseEntity<?>) endpoint.invoke("search", ReachCapabilityEndpointTest.signedToken("search"),
                Collections.singletonMap("private-input", "value"));
        assertEquals(400, unknown.getStatusCode().value());
        assertFalse(unknown.getBody().toString().contains("private-input"));
        assertThrows(IllegalStateException.class, () -> invoker.invoke("days",
                Collections.singletonMap("values", Collections.singletonList(Collections.singletonMap("day", 1)))));
        assertEquals(0, api.called);
    }
}
