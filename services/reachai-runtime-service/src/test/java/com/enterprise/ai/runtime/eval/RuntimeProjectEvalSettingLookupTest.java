package com.enterprise.ai.runtime.eval;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RuntimeProjectEvalSettingLookupTest {
    private final RuntimeProjectEvalSettingMapper mapper = mock(RuntimeProjectEvalSettingMapper.class);
    private final RuntimeProjectEvalSettingLookup lookup = new RuntimeProjectEvalSettingLookup(mapper);

    @Test
    void policyOnlyPersistsProjectOptInAndAuditor() {
        when(mapper.insert(any(RuntimeProjectEvalSettingEntity.class))).thenReturn(1);
        assertTrue(lookup.updateAutoDraftReadonlyFlows("erp", true, "reviewer"));
        var row = org.mockito.ArgumentCaptor.forClass(RuntimeProjectEvalSettingEntity.class);
        verify(mapper).insert(row.capture());
        assertEquals("erp", row.getValue().getProjectCode());
        assertTrue(row.getValue().getAutoDraftReadonlyFlows());
        assertEquals("reviewer", row.getValue().getUpdatedBy());
        assertNotNull(row.getValue().getUpdatedAt());
        assertThrows(IllegalStateException.class,
                () -> new RuntimeProjectEvalSettingLookup(mock(RuntimeProjectEvalSettingMapper.class))
                        .updateAutoDraftReadonlyFlows("erp", true, "reviewer"));
    }

    @Test
    void onlyOptedInSystemsAreQueriedForAutomaticFlowDrafts() {
        var row = new RuntimeProjectEvalSettingEntity();
        row.setProjectCode("erp");
        when(mapper.selectList(any())).thenAnswer(call -> {
            var query = call.getArgument(0, com.baomidou.mybatisplus.core.conditions.Wrapper.class);
            assertTrue(query.getSqlSegment().contains("auto_draft_readonly_flows"));
            return List.of(row);
        });
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), "project-eval-lookup"),
                RuntimeProjectEvalSettingEntity.class);

        assertEquals(List.of("erp"), lookup.autoDraftProjects());
    }
}
