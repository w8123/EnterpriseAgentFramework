package com.enterprise.ai.common.internalauth;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InternalHttpPathCanonicalizerTest {

    @Test
    void canonicalizesPercentEncodingMatrixParametersDuplicateSlashesBackslashesAndDotSegments() {
        String expected = "/internal/knowledge/retrieval/query";
        List<String> variants = List.of(
                "/ai/internal/knowledge/retrieval/query",
                "/ai/internal/knowledge/retrieval/query/",
                "/ai/internal;v=1/knowledge/retrieval/query",
                "/ai/internal%3Bv=1/knowledge/retrieval/query;foo=bar",
                "/ai/%69nternal/knowledge/%72etrieval/query",
                "/%61i/%69nternal/knowledge/retrieval/query",
                "/ai;ctx=1//internal//knowledge/./retrieval/ignored/../query",
                "/ai%5Cinternal%5Cknowledge%5Cretrieval%5Cquery");

        for (String uri : variants) {
            MockHttpServletRequest withContext = new MockHttpServletRequest("POST", uri);
            withContext.setContextPath("/ai");
            String actual = InternalHttpPathCanonicalizer.canonicalize(withContext, "/ai");
            assertFalse(InternalHttpPathCanonicalizer.isMalformedPath(actual), uri);
            assertEquals(expected, actual, uri);

            MockHttpServletRequest fallbackOnly = new MockHttpServletRequest("POST", uri);
            assertEquals(expected, InternalHttpPathCanonicalizer.canonicalize(fallbackOnly, "/ai"), uri);
        }
    }

    @Test
    void marksMalformedPercentEncodingsAndEmbeddedNulAsMalformedFailClosedSentinel() {
        for (String malformed : List.of(
                "/ai/%69nternal/knowledge/retrieval/query%ZZ",
                "/internal/runtime/agents/execute%",
                "/internal/runtime/agents/execute%2",
                "/internal/capability/projects/by-id/%00/onboarding",
                "/ai/%69nternal/knowledge/retrieval/query;bad=%G1")) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", malformed);
            String canonical = InternalHttpPathCanonicalizer.canonicalize(request, "/ai");
            assertTrue(InternalHttpPathCanonicalizer.isMalformedPath(canonical), malformed);
            assertEquals(InternalHttpPathCanonicalizer.MALFORMED_PATH, canonical, malformed);
        }
    }

    @Test
    void doesNotStripPartialContextSegmentLookalikes() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/ai-console/status");
        request.setContextPath("/ai");
        assertEquals("/ai-console/status", InternalHttpPathCanonicalizer.canonicalize(request, "/ai"));
    }
}
