package com.enterprise.ai.control.businessresources;

import com.enterprise.ai.common.capability.ProjectModuleCatalog;
import com.enterprise.ai.common.capability.ProjectModuleCatalog.*;
import com.enterprise.ai.control.aicoding.onboarding.OnboardingModuleEvidence;
import com.enterprise.ai.control.businessresources.BusinessResourceDirectory.*;
import com.enterprise.ai.control.businessresources.ModuleSuggestionConfirmation.Request;
import com.enterprise.ai.control.businessresources.ModuleSuggestionConfirmation.Target;
import com.enterprise.ai.control.businessresources.ModuleSuggestions.Subject;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ModuleSuggestionsTest {
    private static final Project PROJECT = new Project(9, "shop", "商城", true, "REGISTERED", null, false);
    private static final Entry ORDERS = new Entry("m_" + "a".repeat(32), "订单履约", "", "ACTIVE", 1);
    private final OnboardingModuleEvidence evidence = mock(OnboardingModuleEvidence.class);
    private final ModuleSuggestions service = new ModuleSuggestions(evidence, new ObjectMapper());
    private final BusinessResourceDirectory directory = mock(BusinessResourceDirectory.class);
    private final ModuleSuggestionConfirmation confirmation = new ModuleSuggestionConfirmation(directory);
    private static final Subject PAGE = new Subject("PAGE", 1);
    private static final Subject METHOD = new Subject("BUSINESS_METHOD", 1);

    private ProjectModuleCatalog catalog(List<Entry> modules, Hint... hints) {
        return new ProjectModuleCatalog(9L, modules, List.of(), List.of(hints));
    }
    private Item page(long id, String primary, long revision) {
        return new Item("PAGE", id, "order." + id, "订单列表", "ACTIVE", primary, List.of(), revision, revision > 0,
                null, "orders", "订单", "/orders/list", null, 2, null, null, null);
    }
    private Item asset(String type, long id, String ref, String status, String primary) {
        return new Item(type, id, ref, "GET /api/v1/orders/{id}", status, primary, List.of(),
                primary == null ? 0 : 1, primary != null, "READ", null, null,
                null, null, null, !"REMOVED".equals(status), null, "READY");
    }
    private static Hint hint(long id) { return new Hint("BUSINESS_METHOD", id, "orders", "订单"); }

    private Directory view(List<Entry> modules, List<Item> items, Hint... hints) {
        return new Directory(9, "shop", "商城", true, "REGISTERED", null, false, modules, items,
                service.preview(PROJECT, catalog(modules, hints), items));
    }

    @Test void everyManagedProjectCanPreviewButReadersCannot() {
        var empty = new ProjectModuleCatalog(9L, List.of(), List.of(), List.of());
        var rows = List.of(page(1, null, 0));
        assertNull(service.preview(new Project(9, "shop", "商城", false, "REGISTERED", null, false), catalog(List.of()), rows));
        verifyNoInteractions(evidence);
        assertNotNull(service.preview(PROJECT, empty, rows));
    }

    @Test void joinsPagesAndCapabilitiesByDomainAndKeepsManualClearsRemovedAndUnacceptedOut() {
        var rows = List.of(page(1, null, 0), page(2, null, 1),
                asset("BUSINESS_METHOD", 1, "shop:list", "ACCEPTED", null),
                asset("BUSINESS_METHOD", 2, "shop:retired", "REMOVED", null),
                asset("HTTP_API", 3, "http-api:shop:list", "DISCOVERED", null));
        var cat = catalog(List.of(), hint(1), hint(2));
        var plan = service.preview(PROJECT, cat, rows);
        assertEquals(1, plan.groups().size());
        assertEquals(2, plan.groups().get(0).items().size());
        assertTrue(plan.groups().get(0).items().stream().noneMatch(ModuleSuggestions.Suggestion::review));
        assertEquals(0, plan.unresolved());
        assertEquals(plan.token(), service.preview(PROJECT, cat, rows).token());
        assertNotEquals(plan.token(), service.preview(PROJECT, cat, rows.subList(0, 2)).token());
    }

    @Test void supportsIncrementalReuseAfterRenameWithoutChangingExistingAssignments() {
        var result = view(List.of(ORDERS), List.of(page(1, ORDERS.moduleKey(), 1), page(2, null, 0),
                asset("BUSINESS_METHOD", 1, "shop:search", "ACCEPTED", null)), hint(1)).moduleSuggestions();
        assertEquals(ORDERS.moduleKey(), result.groups().get(0).moduleKey());
        assertEquals(ORDERS.name(), result.groups().get(0).name());
        assertEquals(2, result.groups().get(0).items().size());
    }

    @Test void ambiguousSelectionsAreNotPreselected() {
        when(evidence.read(9L, "shop")).thenReturn(List.of(
                new OnboardingModuleEvidence.Hint("orders", "订单", null, "PAGE", "order.1"),
                new OnboardingModuleEvidence.Hint("supply", "供应", null, "PAGE", "order.1")));
        var plan = service.preview(PROJECT, catalog(List.of()), List.of(page(1, null, 0)));
        var item = plan.groups().get(0).items().get(0);
        assertTrue(item.review());
        assertTrue(item.evidence().contains("供应"));
    }

    @Test void differentPriorOwnersDoNotSilentlyDecideTheNextIncrement() {
        var other = new Entry("m_" + "b".repeat(32), "供货", "", "ACTIVE", 3);
        var result = view(List.of(ORDERS, other), List.of(page(1, ORDERS.moduleKey(), 1),
                page(2, other.moduleKey(), 2), page(3, null, 0))).moduleSuggestions();
        var proposed = result.groups().get(0);
        assertNull(proposed.moduleKey());
        assertEquals(1, proposed.items().size());
        assertTrue(proposed.items().get(0).review());
    }

    @Test void evenAnExactDomainMatchRequiresReviewAfterSourceDrift() {
        var row = new Item("BUSINESS_METHOD", 1L, "shop:orders.list", "订单查询", "ACCEPTED",
                null, List.of(), 0, false, "READ", null, null, null,
                null, null, true, null, "CONTRACT_DRIFT");
        var preview = service.preview(PROJECT, catalog(List.of(), hint(1)), List.of(row));
        var proposal = preview.groups().get(0).items().get(0);
        assertTrue(proposal.review());
        assertTrue(proposal.evidence().contains("契约"));
    }

    @Test void backendOnlySuggestionsAvoidTechnicalClassesAndFlagPathOrMethodGuessesForReview() {
        var cat = new ProjectModuleCatalog(9L, List.of(), List.of(), List.of());
        var plan = service.preview(PROJECT, cat, List.of(
                asset("BUSINESS_METHOD", 1, "shop:orders.list", "ACCEPTED", null),
                asset("HTTP_API", 1, "http-api:shop:get", "ACCEPTED", null),
                asset("BUSINESS_METHOD", 3, "shop:list", "ACCEPTED", null)));
        assertEquals(1, plan.groups().size());
        assertEquals("orders", plan.groups().get(0).name());
        assertEquals(2, plan.groups().get(0).items().size());
        assertTrue(plan.groups().get(0).items().stream().allMatch(ModuleSuggestions.Suggestion::review));
        assertEquals(List.of(new Subject("BUSINESS_METHOD", 3)), plan.unresolvedItems());
    }

    @Test void validatesAllGroupsBeforeAnyWriteAndRejectsStaleOrInventedSelections() {
        var before = view(List.of(), List.of(page(1, null, 0)));
        when(directory.get(PROJECT)).thenReturn(before);
        var target = new Target("订单", null, List.of(PAGE));
        var token = before.moduleSuggestions().token();
        for (var request : List.of(new Request("old", List.of(target)), new Request(token, List.of(target, target)),
                new Request(token, List.of(target, new Target("其他", null, List.of(METHOD)))),
                new Request(token, List.of(new Target("订单", "foreign", List.of(PAGE)))))) {
            assertThrows(ResponseStatusException.class, () -> confirmation.confirm(PROJECT, request));
        }
        verify(directory, never()).create(any(), any());
        verify(directory, never()).assign(any(), any());
    }

    @Test void mergesRenamedTargetsUsesTypedBatchesAndVerifiesTheResult() {
        var before = view(List.of(), List.of(page(1, null, 0), asset("BUSINESS_METHOD", 1, "shop:list", "ACCEPTED", null)), hint(1));
        var after = view(List.of(ORDERS), List.of(page(1, ORDERS.moduleKey(), 1),
                asset("BUSINESS_METHOD", 1, "shop:list", "ACCEPTED", ORDERS.moduleKey())), hint(1));
        when(directory.get(PROJECT)).thenReturn(before, after);
        when(directory.create(PROJECT, new Create("订单履约", ""))).thenReturn(after);
        var request = new Request(before.moduleSuggestions().token(), List.of(
                new Target("订单履约", null, List.of(PAGE)), new Target("订单履约", null, List.of(METHOD))));
        assertSame(after, confirmation.confirm(PROJECT, request));
        verify(directory, times(1)).create(any(), any());
        for (var type : List.of("PAGE", "BUSINESS_METHOD")) {
            verify(directory).assign(PROJECT, new Assignments(List.of(new Assignment(type, 1L, ORDERS.moduleKey(), List.of(), 0L))));
        }
        assertThrows(ResponseStatusException.class, () -> confirmation.confirm(PROJECT, request));
    }

    @Test void partialFailureStopsAndRequiresReloadInsteadOfAutomaticReplay() {
        var before = view(List.of(ORDERS), LongStream.rangeClosed(1, 201).mapToObj(i -> page(i, null, 0)).toList());
        when(directory.get(PROJECT)).thenReturn(before);
        when(directory.assign(eq(PROJECT), any())).thenReturn(before).thenThrow(new IllegalStateException());
        var request = new Request(before.moduleSuggestions().token(), List.of(new Target(ORDERS.name(), ORDERS.moduleKey(),
                before.resources().stream().map(Subject::of).toList())));
        var failure = assertThrows(ResponseStatusException.class, () -> confirmation.confirm(PROJECT, request));
        assertTrue(failure.getReason().contains("部分结果可能已保存"));
        verify(directory, times(2)).assign(eq(PROJECT), argThat(a -> a.items().size() == 100));
        verify(directory, never()).create(any(), any());
    }
}
