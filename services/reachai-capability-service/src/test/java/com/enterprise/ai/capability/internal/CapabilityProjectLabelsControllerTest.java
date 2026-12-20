package com.enterprise.ai.capability.internal;

import com.enterprise.ai.capability.catalog.enrichment.CatalogClassificationService;
import com.enterprise.ai.capability.catalog.enrichment.CatalogSubject;
import com.enterprise.ai.capability.catalog.enrichment.CatalogSubjectResolver;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CapabilityProjectLabelsControllerTest {
    @Test void identicalOwnerIdsFromDifferentTypesRemainDistinctAndOtherProjectsAreIgnored() {
        var subjects = mock(CatalogSubjectResolver.class);
        var classes = mock(CatalogClassificationService.class);
        for (String kind : List.of(CatalogSubject.BUSINESS_METHOD, CatalogSubject.HTTP_API)) {
            when(subjects.operations(4L, false, kind)).thenReturn(List.of(
                    new CatalogSubject(kind, 1L, 4L, "key-" + kind, "title", "", "", true, null, null, null, null),
                    new CatalogSubject(kind, 2L, 8L, "foreign", "title", "", "", true, null, null, null, null)));
            when(classes.labels(4L, kind, List.of(1L))).thenReturn(Map.of(
                    1L, List.of(new CatalogClassificationService.Label(8L, kind))));
        }
        var result = new CapabilityProjectLabelsController(subjects, classes).labels(4L);
        assertEquals(4L, result.projectId());
        assertEquals(2, result.items().size());
        for (var row : result.items()) assertEquals("key-" + row.groups().get(0).name(), row.qualifiedName());
    }
}
