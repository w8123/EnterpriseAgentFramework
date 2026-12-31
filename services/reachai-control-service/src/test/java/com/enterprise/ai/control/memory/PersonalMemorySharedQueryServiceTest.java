package com.enterprise.ai.control.memory;

import com.enterprise.ai.control.memory.PersonalMemoryIdentityLinkLookup.LinkedOwner;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.memory.PersonalMemoryService.QueryCommand;
import com.enterprise.ai.control.memory.PersonalMemoryService.QueryHit;
import com.enterprise.ai.control.memory.PersonalMemoryService.QueryResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class PersonalMemorySharedQueryServiceTest {
    private final PersonalMemoryService memories = mock(PersonalMemoryService.class);
    private final PersonalMemoryIdentityLinkLookup links = mock(PersonalMemoryIdentityLinkLookup.class);
    private final PersonalMemorySharedQueryService service = new PersonalMemorySharedQueryService(memories, links);
    private final PersonalMemoryPrincipal own = PersonalMemoryPrincipal.business("tenant", "Alice", "erp");
    private final PersonalMemoryPrincipal peer = PersonalMemoryPrincipal.business("tenant", "bob", "crm");
    private final LinkedOwner link = new LinkedOwner(9, 12, peer);

    @Test void sharesOnlyPersonalLayerAndKeepsCurrentProjectForOwner() {
        when(links.linkedOwners(own)).thenReturn(List.of(link));
        when(memories.queryCandidates(eq(own), any(), any())).thenReturn(result(hit(1, "自有项目", 3, "erp")));
        peerHits(hit(2, "共享偏好", 5, null), hit(3, "对方项目", 9, "crm"));
        var result = service.query(own, new QueryCommand("偏好", null, 8, 6000, null, null, null, "erp"));
        assertEquals(List.of(2L, 1L), result.hits().stream().map(h -> h.hit().id()).toList());
        assertEquals(peer, result.hits().get(0).owner());
        verify(memories).linkedCandidates(eq(List.of(peer)), any(), any());
        verify(memories).queryCandidates(eq(own), argThat(q -> "erp".equals(q.projectCode())), any());
    }

    @Test void conflictsNeverOverrideOwnSettingOrPickArbitraryPeerWhenNoOwnerValue() {
        var other = PersonalMemoryPrincipal.business("tenant", "Carol", "docs");
        var second = new LinkedOwner(10, 13, other);
        when(links.linkedOwners(own)).thenReturn(List.of(link, second));
        var ownValue = new QueryHit(1L,"PREFERENCE",null,"中文",1.0,null,null,"v1","language");
        var peerValue = new QueryHit(2L,"PREFERENCE",null,"法语",4.0,null,null,"v2","language");
        var otherValue = new QueryHit(3L,"PREFERENCE",null,"英语",9.0,null,null,"v3","language");
        when(memories.queryCandidates(eq(own), any(), any())).thenReturn(result(ownValue),result());
        when(memories.linkedCandidates(eq(List.of(peer, other)), any(), any()))
                .thenReturn(Map.of(peer, List.of(peerValue), other, List.of(otherValue)));
        var query = new QueryCommand("语言", null, 8, 6000, null, null, null, null);
        var selected = service.query(own, query).hits();
        assertEquals(1, selected.size());
        assertEquals(ownValue, selected.get(0).hit());
        assertTrue(service.query(own, query).hits().isEmpty());
    }

    @Test void revokedLinkIsRecheckedBeforeAnyPeerContentIsReturned() {
        when(links.linkedOwners(own)).thenReturn(List.of(link), List.of());
        when(memories.queryCandidates(eq(own), any(), any())).thenReturn(result(hit(1, "自有", 1, null)));
        peerHits(hit(2, "撤销后不返回", 3, null));
        var result = service.query(own, new QueryCommand("", null, 8, 6000, null, null, null, null));
        assertEquals(List.of(1L), result.hits().stream().map(h -> h.hit().id()).toList());
    }

    @Test void failedLinkRevalidationKeepsOwnMemoryButNeverReturnsUnverifiedPeerData() {
        when(links.linkedOwners(own)).thenReturn(List.of(link)).thenThrow(new IllegalStateException("unavailable"));
        when(memories.queryCandidates(eq(own), any(), any())).thenReturn(result(hit(1, "自有", 1, null)));
        peerHits(hit(2, "不能确认", 3, null));
        var result = service.query(own, new QueryCommand("", null, 8, 6000, null, null, null, null));
        assertEquals(List.of(1L), result.hits().stream().map(h -> h.hit().id()).toList());
        assertTrue(result.sharingUnavailable());
    }

    @Test void mergedResultsRespectGlobalLimitAndLegacyNeverLooksUpLinks() {
        when(links.linkedOwners(own)).thenReturn(List.of(link));
        when(memories.queryCandidates(eq(own), any(), any())).thenReturn(result(hit(1, "a".repeat(200), 2, null)));
        peerHits(hit(2, "b".repeat(100), 1, null));
        var result = service.query(own, new QueryCommand("", null, 8, 256, null, null, null, null));
        assertEquals(2, result.hits().size());
        assertEquals(256, result.usedChars());
        assertTrue(result.truncated());
        reset(links);
        var unverified = new PersonalMemoryPrincipal("tenant", "Alice", null, null, null);
        when(memories.queryCandidates(eq(unverified), any(), any())).thenReturn(result(hit(4, "own", 1, null)));
        assertEquals(1, service.query(unverified, new QueryCommand("", null, 8, 256, null, null, null, null)).hits().size());
        verifyNoInteractions(links);
    }

    @Test void failingBatchKeepsVerifiedNotesButCannotResolvePeerSettings() {
        var many = LongStream.range(1, 10).mapToObj(i -> new LinkedOwner(i, i,
                PersonalMemoryPrincipal.business("tenant", "peer-" + i, "other"))).toList();
        when(links.linkedOwners(own)).thenReturn(many);
        when(memories.queryCandidates(eq(own), any(), any())).thenReturn(result(hit(1, "自有", 1, null)));
        var batch = new java.util.HashMap<PersonalMemoryPrincipal, List<QueryHit>>();
        many.subList(0, 8).forEach(l -> batch.put(l.owner(), List.of()));
        batch.put(many.get(0).owner(), List.of(hit(2, "复核通过", 3, null),
                new QueryHit(3L, "PREFERENCE", null, "冲突未知", 7, null, null, "v3", "language")));
        when(memories.linkedCandidates(any(), any(), any()))
                .thenReturn(batch).thenThrow(new IllegalStateException("timeout"));
        var result = service.query(own, new QueryCommand("", null, 8, 6000, null, null, null, null));
        verify(memories, times(2)).linkedCandidates(any(), any(), any());
        assertTrue(result.sharingUnavailable());
        assertTrue(result.truncated());
        assertEquals(List.of(2L, 1L), result.hits().stream().map(h -> h.hit().id()).toList());
    }

    private void peerHits(QueryHit... hits) {
        when(memories.linkedCandidates(eq(List.of(peer)), any(), any())).thenReturn(Map.of(peer, List.of(hits)));
    }

    private static QueryHit hit(long id, String content, double score, String project) {
        return new QueryHit(id, "NOTE", null, content, score, null, project, "r" + id, null);
    }
    private static QueryResult result(QueryHit... hits) {
        return new QueryResult(List.of(hits), hits.length, 0, 6000, false);
    }
}
