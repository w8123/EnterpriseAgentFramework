package com.enterprise.ai.service.impl;

import com.enterprise.ai.pipeline.PipelineContext;
import com.enterprise.ai.pipeline.PipelineStep;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PipelineImportPublicationOrderTest {
    @ParameterizedTest
    @ValueSource(strings = {"missing-job", "missing-lease", "standalone", "mixed"})
    void pipelineRejectsUnboundOrAmbiguousAttemptsBeforeStartingWork(String mode) {
        var step = mock(PipelineStep.class);
        var lookup = mock(com.enterprise.ai.repository.KnowledgeBaseLookup.class);
        var context = new PipelineContext();
        context.setKnowledgeBaseId(7L);
        context.setKnowledgeBaseCode("kb");
        context.setVectorCollectionName("physical-kb");
        context.setFileId("file");
        if (!mode.equals("missing-job") && !mode.equals("standalone")) context.setImportJobId("job");
        if (!mode.equals("missing-lease") && !mode.equals("standalone")) context.setImportLeaseOwner("lease");
        if (mode.equals("mixed")) context.setIndexExecutionId("other");
        var result = new PipelineImportServiceImpl(List.of(step), lookup).execute(context);
        assertEquals("FAILED", result.getStatus());
        org.mockito.Mockito.verifyNoInteractions(lookup, step);
    }

    @ParameterizedTest
    @ValueSource(strings = {"WORK,METADATA_PERSIST", "METADATA_PERSIST,WORK,METADATA_PERSIST", "METADATA_PERSIST,WORK", "WORK", ""})
    void validatesPublicationBeforeExecutingAnyStep(String names) {
        var executed = new ArrayList<String>();
        var steps = new ArrayList<PipelineStep>();
        if (!names.isEmpty()) {
            for (String name : names.split(",")) {
                steps.add(new PipelineStep() {
                    public String getName() {
                        return name;
                    }

                    public void process(PipelineContext context) {
                        executed.add(name);
                        if ("METADATA_PERSIST".equals(name)) {
                            context.setImportPublished(true);
                        }
                    }
                });
            }
        }
        var context = new PipelineContext();
        context.setKnowledgeBaseCode("kb");
        context.setFileId("file");
        context.setImportJobId("job");
        context.setImportLeaseOwner("lease");
        var lookup = mock(com.enterprise.ai.repository.KnowledgeBaseLookup.class);
        var kb = new com.enterprise.ai.domain.entity.KnowledgeBase();
        kb.setId(7L);
        kb.setCode("kb");
        kb.setVectorCollectionName("physical-kb");
        context.setKnowledgeBaseId(7L);
        context.setVectorCollectionName("physical-kb");
        when(lookup.requireById(7L)).thenReturn(kb);
        var result = new PipelineImportServiceImpl(steps, lookup).execute(context);
        if (names.equals("WORK,METADATA_PERSIST")) {
            assertEquals("SUCCESS", result.getStatus());
            assertEquals(List.of("WORK", "METADATA_PERSIST"), executed);
        } else {
            assertEquals("FAILED", result.getStatus());
            assertTrue(executed.isEmpty());
        }
    }
}
