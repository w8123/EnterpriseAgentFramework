package com.enterprise.ai.capability.catalog.enrichment;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.mockito.Mockito.*;

class CapabilityCatalogEnrichmentControllerTest {
    @Test void standaloneClassificationCreationValidatesProjectAndReturnsTheExistingGroupShape() throws Exception {
        var subjects = mock(CatalogSubjectResolver.class); var grouping = mock(CapabilityCatalogGroupingService.class);
        var group = new com.enterprise.ai.agent.capability.catalog.scan.ScanModuleEntity();
        group.setId(4L); group.setProjectId(7L); group.setName("category:fixture"); group.setDisplayName("字典查询与统计"); group.setSourceClasses("[]");
        when(grouping.create(7L, "字典查询与统计")).thenReturn(group);
        when(grouping.parseClasses("[]")).thenReturn(List.of());
        var controller = new CapabilityCatalogEnrichmentController(subjects, grouping,
                mock(CatalogClassificationService.class), mock(CatalogClassificationEditorService.class));
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/internal/capability/business-capabilities/projects/7/groups")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON).accept(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"字典查询与统计\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.id").value(4))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.projectId").value(7))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.displayName").value("字典查询与统计"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.sourceClasses").isEmpty());
        var order = inOrder(subjects, grouping); order.verify(subjects).requireProject(7L); order.verify(grouping).create(7L, "字典查询与统计");

        when(subjects.requireProject(99L)).thenThrow(new IllegalArgumentException("项目不存在"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/internal/capability/business-capabilities/projects/99/groups")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON).accept(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"字典查询与统计\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        verify(grouping, never()).create(eq(99L), any());
    }

    @Test void removedClassificationMergeCannotReachGroupingOrChangeProjectData() throws Exception {
        var subjects = mock(CatalogSubjectResolver.class); var grouping = mock(CapabilityCatalogGroupingService.class);
        var classification = mock(CatalogClassificationService.class);
        var controller = new CapabilityCatalogEnrichmentController(subjects, grouping, classification,
                mock(CatalogClassificationEditorService.class));
        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build()
                .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/internal/capability/business-capabilities/projects/7/groups/merge")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"targetId\":4,\"sourceIds\":[5],\"displayName\":\"Combined\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isMethodNotAllowed());
        verifyNoInteractions(subjects, grouping, classification);
    }

    @Test void retiredSemanticAndEnrichmentRoutesHaveNoHandler() throws Exception {
        var subjects = mock(CatalogSubjectResolver.class); var grouping = mock(CapabilityCatalogGroupingService.class);
        var classification = mock(CatalogClassificationService.class); var editor = mock(CatalogClassificationEditorService.class);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                new CapabilityCatalogEnrichmentController(subjects, grouping, classification, editor)).build();
        for (String path : List.of(
                "/internal/capability/business-capabilities/projects/7/semantic-docs",
                "/internal/capability/business-capabilities/projects/7/semantic/status",
                "/internal/capability/business-capabilities/projects/7/subjects/HTTP_API/21/enrichment",
                "/internal/capability/business-capabilities/projects/7/subjects/HTTP_API/21/semantic")) {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNotFound());
        }
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                        "/internal/capability/business-capabilities/projects/7/semantic/generate"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNotFound());
        verifyNoInteractions(subjects, grouping, classification, editor);
    }

    @Test void classificationRouteSerializesTheCompleteTypedIndexAndRejectsInvalidSubject() throws Exception {
        var classification = mock(CatalogClassificationService.class);
        var controller = new CapabilityCatalogEnrichmentController(mock(CatalogSubjectResolver.class), mock(CapabilityCatalogGroupingService.class),
                classification, mock(CatalogClassificationEditorService.class));
        when(classification.index(7L, "HTTP_API")).thenReturn(new CatalogClassificationService.ClassificationIndex(7L, "HTTP_API",
                List.of(new CatalogClassificationService.Group(4L, 7L, "source", "Orders", List.of("Controller"), 1)),
                List.of(new CatalogClassificationService.Membership(21L, List.of(4L)), new CatalogClassificationService.Membership(22L, List.of())), 1));
        when(classification.index(7L, "GROUP")).thenThrow(new IllegalArgumentException("invalid type"));
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/internal/capability/business-capabilities/projects/7/classification/HTTP_API")
                        .accept(org.springframework.http.MediaType.APPLICATION_JSON))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.groups[0].memberCount").value(1))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.memberships[1].groupIds").isEmpty())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.ungroupedCount").value(1));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/internal/capability/business-capabilities/projects/7/classification/GROUP")
                        .accept(org.springframework.http.MediaType.APPLICATION_JSON))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        verify(classification).index(7L, "HTTP_API");
    }

    @Test void assignmentBatchReturnsEveryIndependentRevisionInOneTypedRequest() throws Exception {
        var editor = mock(CatalogClassificationEditorService.class);
        when(editor.readBatch(7L, "HTTP_API", List.of(21L, 22L))).thenReturn(List.of(
                new CatalogClassificationEditorService.Assignment(7L, "HTTP_API", 21L, 3L, List.of(4L)),
                new CatalogClassificationEditorService.Assignment(7L, "HTTP_API", 22L, 0L, List.of())));
        var controller = new CapabilityCatalogEnrichmentController(mock(CatalogSubjectResolver.class), mock(CapabilityCatalogGroupingService.class),
                mock(CatalogClassificationService.class), editor);
        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build()
                .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                        "/internal/capability/business-capabilities/projects/7/classification/HTTP_API/assignments").param("subjectIds", "21,22")
                        .accept(org.springframework.http.MediaType.APPLICATION_JSON))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[0].revision").value(3))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[1].revision").value(0))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[1].groupIds").isEmpty());
        verify(editor).readBatch(7L, "HTTP_API", List.of(21L, 22L)); verify(editor, never()).read(any(), any(), any());
    }
}
