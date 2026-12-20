package com.enterprise.ai.control.compat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ConsoleProxyTargetTest {
    @Test
    void preservesRawQueryAndConfiguredBasePathOnly() {
        var request = new MockHttpServletRequest("GET", "/api/scan-projects");
        request.addHeader("Host", "other.example");
        request.setQueryString("q=a%2Fb&filter=x&filter=y");
        assertEquals("https://service.example:9443/root/api/scan-projects?q=a%2Fb&filter=x&filter=y",
                ConsoleProxyTarget.from("https://service.example:9443/root/", request).toString());
    }

    @Test
    void rejectsNonPathTargetsAndDotSegments() {
        for (String path : new String[]{"//other.example/api", "https://other.example", "/api/%2e%2e/data",
                "/api/../data", "/api/x#fragment", "/api/%5cdata"}) {
            var request = new MockHttpServletRequest("GET", path);
            assertThrows(ResponseStatusException.class, () -> ConsoleProxyTarget.from("http://service.example", request));
        }
    }
}
