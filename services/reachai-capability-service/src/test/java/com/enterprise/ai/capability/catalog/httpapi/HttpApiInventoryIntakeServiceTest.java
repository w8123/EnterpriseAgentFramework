package com.enterprise.ai.capability.catalog.httpapi;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class HttpApiInventoryIntakeServiceTest {
    @BeforeAll
    static void mappingMetadata() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "inventory-test"),
                HttpApiSourceBindingEntity.class);
    }

    private final HttpApiAssetService assets = mock(HttpApiAssetService.class);
    private final HttpApiSourceBindingMapper bindings = mock(HttpApiSourceBindingMapper.class);
    private final HttpApiInventoryStateService inventories = mock(HttpApiInventoryStateService.class);
    private final HttpApiInventoryIntakeService intake = new HttpApiInventoryIntakeService(assets, bindings, inventories);
    private final HttpApiServiceScope scope = new HttpApiServiceScope(7L, "orders", "dev");

    @Test
    void missingInventoryRecordsUnknownWithoutReadingOrRemovingSources() {
        var summary = intake.observe(scope, HttpApiSourceKind.STARTER_MVC, false, false, List.of(), "未确认");
        assertFalse(summary.supported());
        assertFalse(summary.complete());
        assertEquals(0, summary.removed());
        verifyNoInteractions(assets, bindings);
        verify(inventories).record(scope, HttpApiSourceKind.STARTER_MVC, false, false, "未确认", List.of());
    }

    @Test
    void partialInventoryConfirmsReportedMembershipWithoutRemovingUnreportedBindings() {
        var request = request(scope, HttpApiSourceKind.OPENAPI_SCAN, "reported");
        var binding = new HttpApiSourceBindingEntity();
        binding.setId(19L);
        when(assets.observe(request)).thenReturn(new HttpApiAssetService.Observation(null, binding, false));

        var summary = intake.observe(scope, HttpApiSourceKind.OPENAPI_SCAN, true, false,
                List.of(request), "清单不完整");

        assertEquals(1, summary.observed());
        assertEquals(0, summary.removed());
        verifyNoInteractions(bindings);
        verify(assets, never()).remove(any());
        verify(inventories).record(scope, HttpApiSourceKind.OPENAPI_SCAN, true, false,
                "清单不完整", List.of(19L));
    }

    @ParameterizedTest
    @EnumSource(value = HttpApiSourceKind.class, names = {"STARTER_MVC", "OPENAPI_SCAN"})
    void completeEmptyInventoryUsesExactProjectEnvironmentAndSourceKind(HttpApiSourceKind kind) {
        var prior = new HttpApiSourceBindingEntity();
        prior.setSourceKey("prior");
        when(bindings.selectList(any())).thenReturn(List.of(prior));
        var removal = new HttpApiAssetService.RemoveRequest(scope, kind, "prior");
        when(assets.remove(removal)).thenReturn(new HttpApiAssetService.Removal(null, true));

        var summary = intake.observe(scope, kind, true, true, List.of(), null);

        assertEquals(1, summary.removed());
        ArgumentCaptor<Wrapper<HttpApiSourceBindingEntity>> query = ArgumentCaptor.captor();
        verify(bindings).selectList(query.capture());
        var wrapper = (com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<HttpApiSourceBindingEntity>) query.getValue();
        String sql = wrapper.getSqlSegment();
        assertTrue(sql.contains("project_id") && sql.contains("project_code") && sql.contains("environment")
                && sql.contains("source_kind") && sql.contains("status"));
        assertTrue(wrapper.getParamNameValuePairs().values().containsAll(List.of(7L, "orders", "dev", kind.name(), "REMOVED")));
        verify(assets).remove(removal);
        verify(inventories).record(scope, kind, true, true, null, List.of());
    }

    @Test
    void partitionChecksLiteralPrefixBeforeRemovingOnlyAbsentBindings() {
        var kind = HttpApiSourceKind.STARTER_MVC;
        var kept = binding(1L, "mvc@qa_1:kept");
        var removed = binding(2L, "mvc@qa_1:old");
        var wildcardMatch = binding(3L, "mvc@qax1:other");
        when(bindings.selectList(any())).thenReturn(List.of(kept, removed, wildcardMatch, binding(4L, null)));
        var operation = request(scope, kind, kept.getSourceKey());
        when(assets.observe(operation)).thenReturn(new HttpApiAssetService.Observation(null, kept, false));
        var removal = new HttpApiAssetService.RemoveRequest(scope, kind, removed.getSourceKey());
        when(assets.remove(removal)).thenReturn(new HttpApiAssetService.Removal(null, true));

        var summary = intake.observePartition(scope, kind, "mvc@qa_1:", true, List.of(operation), null);

        assertEquals(new HttpApiInventoryIntakeService.Summary(true, true, 1, 1), summary);
        ArgumentCaptor<Wrapper<HttpApiSourceBindingEntity>> query = ArgumentCaptor.captor();
        verify(bindings).selectList(query.capture());
        var wrapper = (com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<?>) query.getValue();
        assertTrue(wrapper.getSqlSegment().contains("source_key LIKE"));
        assertTrue(wrapper.getParamNameValuePairs().values().containsAll(
                List.of(7L, "orders", "dev", "STARTER_MVC", "REMOVED", "mvc@qa_1:%")));
        verify(assets).observe(operation);
        verify(assets).remove(removal);
        verifyNoMoreInteractions(assets);
        verify(inventories).recordPartition(scope, kind, true, List.of(1L), List.of(), null);
    }

    @Test
    void missingPartitionInventoryOnlyUnconfirmsItsOwnBindings() {
        var kind = HttpApiSourceKind.STARTER_MVC;
        when(bindings.selectList(any())).thenReturn(List.of(binding(11L, "mvc@qa_1:old"),
                binding(12L, "mvc@qax1:other"), binding(13L, "mvc:legacy")));
        var summary = intake.observePartition(scope, kind, "mvc@qa_1:", false, List.of(), "missing");
        assertEquals(new HttpApiInventoryIntakeService.Summary(false, false, 0, 0), summary);
        verifyNoInteractions(assets);
        verify(inventories).recordPartition(scope, kind, false, List.of(), List.of(11L), "missing");
    }

    @Test
    void invalidPartitionPlanFailsBeforeAnyObservation() {
        var kind = HttpApiSourceKind.STARTER_MVC;
        var valid = request(scope, kind, "mvc@qa:one");
        assertThrows(IllegalArgumentException.class, () ->
                intake.observePartition(scope, kind, " ", true, List.of(), null));
        assertThrows(IllegalArgumentException.class, () ->
                intake.observePartition(scope, kind, "mvc@qa:", false, List.of(valid), null));
        for (var invalid : List.of(request(scope, kind, "mvc@qa2:two"),
                request(scope, kind, null), request(scope, HttpApiSourceKind.OPENAPI_SCAN, "mvc@qa:two"),
                request(new HttpApiServiceScope(8L, "other", "dev"), kind, "mvc@qa:two"))) {
            assertThrows(IllegalArgumentException.class, () ->
                    intake.observePartition(scope, kind, "mvc@qa:", true, List.of(valid, invalid), null));
        }
        verifyNoInteractions(assets, bindings, inventories);
    }

    private HttpApiSourceBindingEntity binding(long id, String key) {
        var binding = new HttpApiSourceBindingEntity();
        binding.setId(id);
        binding.setSourceKey(key);
        return binding;
    }

    @Test
    void mixedScopeIsRejectedBeforeTheFirstObservationOrLedgerWrite() {
        var valid = request(scope, HttpApiSourceKind.OPENAPI_SCAN, "first");
        var foreign = request(new HttpApiServiceScope(8L, "other", "dev"), HttpApiSourceKind.OPENAPI_SCAN, "second");
        assertThrows(IllegalArgumentException.class, () -> intake.observe(scope, HttpApiSourceKind.OPENAPI_SCAN,
                true, true, List.of(valid, foreign), null));
        assertThrows(IllegalArgumentException.class, () -> intake.observe(scope, HttpApiSourceKind.OPENAPI_SCAN,
                true, true, List.of(request(scope, HttpApiSourceKind.STARTER_MVC, "wrong-kind")), null));
        verifyNoInteractions(assets, bindings, inventories);
    }

    @Test
    void oversizedInventoryIsRejectedBeforeDecodingOrSourceValidation() {
        assertThrows(IllegalArgumentException.class, () -> intake.prepare(scope, HttpApiSourceKind.OPENAPI_SCAN,
                Collections.nCopies(5001, "item"), "清单", item -> {
                    fail("Oversized inventories must not be decoded");
                    return null;
                }));
        verifyNoInteractions(assets, bindings, inventories);
    }

    @Test
    void sharedObservationRequiresTheExistingOuterTransaction() throws Exception {
        Transactional boundary = HttpApiInventoryIntakeService.class.getMethod("observe",
                HttpApiServiceScope.class, HttpApiSourceKind.class, boolean.class, boolean.class,
                List.class, String.class).getAnnotation(Transactional.class);
        assertNotNull(boundary);
        assertEquals(Propagation.MANDATORY, boundary.propagation());
    }

    private HttpApiAssetService.ObserveRequest request(HttpApiServiceScope sourceScope, HttpApiSourceKind kind, String key) {
        return new HttpApiAssetService.ObserveRequest(sourceScope, kind, key, "source", "revision", null);
    }
}
