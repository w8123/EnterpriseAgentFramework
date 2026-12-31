package com.enterprise.ai.bizindex.service;

import com.enterprise.ai.bizindex.domain.dto.BizSearchRequest;
import com.enterprise.ai.bizindex.domain.dto.BizSearchResponse.BizSearchItem;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BizIndexBm25Test extends BizIndexFixture {
    @Test
    void keywordRankingUsesSaturatedFrequencyLengthAndRarityWithinTheFilteredCorpus() {
        service.create(TENANT, request());
        assertEquals(5, write(
                row("A", 1, "钢管钢管", 1),
                row("B", 1, "钢管通用", 2),
                row("C", 1, "钢管通用" + "冗余".repeat(20), 3),
                row("D", 1, "稀钛通用", 4),
                row("E", 1, "钢管常用", 5)).accepted());
        when(embeddings.embedBatch(anyString(), anyList())).thenReturn(Collections.nCopies(5, List.of(1f, 0f)));
        worker.tick();

        var single = scores("钢管", null);
        assertEquals(4, single.size());
        assertTrue(single.get("A") > single.get("B"), "repeated term outranks equal-length singleton");
        assertTrue(single.get("B") > single.get("C"), "same frequency favors a shorter record");
        assertEquals(single.get("B"), single.get("E"));
        for (String query : List.of("钢管 稀钛", "钢管稀钛")) {
            var multiple = scores(query, null);
            assertTrue(multiple.get("D") > multiple.get("A"), "rare term beats a repeated common term");
        }
        var filtered = scores("钢管 稀钛", List.of(new BizSearchRequest.Condition("price", "IN", List.of(2, 4))));
        assertEquals(2, filtered.size());
        assertEquals(filtered.get("B"), filtered.get("D"), "filters change corpus statistics");

        // Title weight is four. A and B have four characters in the title plus five in the keyword SKU.
        double inverseFrequency = Math.log1p(1.5 / 4.5);
        double averageLength = (9 * 5 + 40) / 5.0;
        double bm25 = inverseFrequency * (4 * 2.2) / (4 + 1.2 * (.25 + .75 * 9 / averageLength));
        assertEquals(.35 + .5 * bm25 / (1 + bm25), single.get("B"), .0001);
        verify(embeddings, never()).embed(anyString(), anyString());
    }

    private Map<String, Float> scores(String query, List<BizSearchRequest.Condition> conditions) {
        var req = new BizSearchRequest();
        req.setMode("KEYWORD");
        req.setQuery(query);
        req.setConditions(conditions);
        return search.search(TENANT, CODE, req).getResults().stream()
                .collect(Collectors.toMap(BizSearchItem::getBizId, BizSearchItem::getScore));
    }
}
