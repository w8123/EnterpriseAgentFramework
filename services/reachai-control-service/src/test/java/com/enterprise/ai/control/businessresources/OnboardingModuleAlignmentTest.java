package com.enterprise.ai.control.businessresources;

import com.enterprise.ai.common.capability.ProjectModuleCatalog.*;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingModulePort.Candidate;
import com.enterprise.ai.control.businessresources.BusinessResourceDirectory.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OnboardingModuleAlignmentTest {
    private static final String ORDERS = "m_" + "a".repeat(32);
    private static final String SHIPPING = "m_" + "b".repeat(32);
    private static final String OTHER = "m_" + "c".repeat(32);
    private static final Project PROJECT = new Project(7L, "shop", "商城", true, "REGISTERED", null, false);
    private static final Entry ORDER_ENTRY = new Entry(ORDERS, "订单", "", "ACTIVE", 1L);
    private static final Entry SHIPPING_ENTRY = new Entry(SHIPPING, "物流", "", "ACTIVE", 1L);
    private static final Candidate ORDER = new Candidate("order", null, "订单", "",
            List.of("order-list"), List.of("shop:list"));
    private final BusinessResourceDirectory directory = mock(BusinessResourceDirectory.class);
    private final ProjectModuleEpoch epochs = mock(ProjectModuleEpoch.class);
    private final OnboardingModuleAlignment aligner = new OnboardingModuleAlignment(directory, epochs);

    private static Item item(String type, String ref, long revision, String primary, String... refs) {
        return new Item(type, 2L, ref, "资源", "ACCEPTED", primary, List.of(refs), revision, revision > 0,
                null, null, null, null, null, null, null, null, null);
    }

    private static Directory view(List<Entry> modules, Item... entries) {
        return new Directory(7, "shop", "商城", true, "REGISTERED", null, false, modules, List.of(entries), null);
    }

    @Test
    void createsMissingModuleAndUsesTypedStableIdentitiesWithoutTouchingScannedOrHttpAssets() {
        when(directory.project("shop", true)).thenReturn(PROJECT);
        var page = item("PAGE", "order-list", 0L, null);
        var method = item("BUSINESS_METHOD", "shop:list", 0L, null);
        var before = view(List.of(ORDER_ENTRY), page, method, item("PAGE", "other", 0L, null),
                item("HTTP_API", "shop:list", 0L, null));
        var after = view(List.of(ORDER_ENTRY, SHIPPING_ENTRY),
                item("PAGE", "order-list", 1L, ORDERS, SHIPPING), item("BUSINESS_METHOD", "shop:list", 1L, ORDERS));
        var prepared = view(List.of(ORDER_ENTRY, SHIPPING_ENTRY), page, item("BUSINESS_METHOD", "shop:list", 1L, ORDERS));
        when(directory.get(PROJECT)).thenReturn(before, prepared, after);
        when(directory.create(PROJECT, new Create("物流", ""))).thenReturn(after);
        var selected = List.of(ORDER, new Candidate("ship", null, "物流", "", List.of("order-list"), List.of()));
        var alignment = aligner.align(7L, "shop", selected);
        assertEquals(Map.of("order", ORDERS, "ship", SHIPPING), alignment.bindings());
        verify(directory, never()).assignPages(any(), anyList(), anySet());
        alignment.lock().run();
        alignment.assignPages().run();
        verify(epochs).lock(7L, 0L);
        verify(directory).assignPages(PROJECT, List.of(new Assignment("PAGE", 2L, ORDERS, List.of(SHIPPING), 0L)),
                java.util.Set.of(ORDERS, SHIPPING));
        verify(directory).assign(PROJECT, new Assignments(List.of(new Assignment("BUSINESS_METHOD", 2L, ORDERS, List.of(), 0L))));
        // Retry after a lost response must not reset ownership or emit more writes.
        aligner.align(7L, "shop", selected);
        verify(directory).assign(any(), any());
        verify(directory, times(1)).create(any(), any());
    }

    @Test
    void followsRenamedBindingAndPreservesManualPrimaryReferencesAndExplicitUnassignment() {
        when(directory.project("shop", true)).thenReturn(PROJECT);
        var before = view(List.of(ORDER_ENTRY, SHIPPING_ENTRY, new Entry(OTHER, "库存", "", "ACTIVE", 2)),
                item("PAGE", "order-list", 2L, SHIPPING, OTHER), item("BUSINESS_METHOD", "shop:list", 1L, null));
        when(directory.get(PROJECT)).thenReturn(before);
        var source = new Candidate("order", ORDERS, "旧名称", "", ORDER.pageKeys(), ORDER.methodRefs());
        assertEquals(ORDERS, aligner.align(7L, "shop", List.of(source)).bindings().get("order"));
        verify(directory, never()).create(any(), any());
        verify(directory, never()).assign(any(), any());
    }

    @Test
    void readbackRejectsDroppedWritesAndNewArchiveReservations() {
        when(directory.project("shop", true)).thenReturn(PROJECT);
        var page = item("PAGE", "order-list", 0L, null);
        var method = item("BUSINESS_METHOD", "shop:list", 0L, null);
        var before = view(List.of(ORDER_ENTRY), page, method);
        var reserved = new Entry(ORDERS, "订单", "", "ARCHIVING", 2L);
        when(directory.get(PROJECT)).thenReturn(before, before, before, view(List.of(reserved),
                item("PAGE", "order-list", 1L, ORDERS), item("BUSINESS_METHOD", "shop:list", 1L, ORDERS)));
        assertThrows(IllegalStateException.class, () -> aligner.align(7L, "shop", List.of(ORDER)));
        assertThrows(IllegalStateException.class, () -> aligner.align(7L, "shop", List.of(ORDER)));
    }

    @Test
    void rejectsForeignProjectMissingResourcesAndArchivedStaleOrAmbiguousBindings() {
        when(directory.project("shop", true)).thenReturn(PROJECT);
        assertThrows(IllegalStateException.class, () -> aligner.align(8L, "shop", List.of(ORDER)));
        when(directory.get(PROJECT)).thenReturn(view(List.of()));
        assertThrows(IllegalStateException.class, () -> aligner.align(7L, "shop", List.of(ORDER)));
        var source = new Candidate("order", ORDERS, "订单", "", List.of(), List.of());
        assertThrows(IllegalStateException.class, () -> aligner.align(7L, "shop", List.of(source)));
        when(directory.get(PROJECT)).thenReturn(view(List.of(new Entry(ORDERS, "订单", "", "ARCHIVING", 2))));
        assertThrows(IllegalStateException.class, () -> aligner.align(7L, "shop", List.of(source)));
        when(directory.get(PROJECT)).thenReturn(view(List.of(ORDER_ENTRY, new Entry(OTHER, "订单", "", "ACTIVE", 2))));
        assertThrows(IllegalStateException.class, () -> aligner.align(7L, "shop", List.of(ORDER)));
        verify(directory, never()).create(any(), any());
        verify(directory, never()).assign(any(), any());
    }
}
