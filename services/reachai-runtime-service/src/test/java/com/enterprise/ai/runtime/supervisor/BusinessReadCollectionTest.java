package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.common.analytics.VerifiedReadPages;

import com.enterprise.ai.runtime.execution.AgentInputSessionService;
import com.enterprise.ai.runtime.interaction.a2ui.AgentUiTurn;
import com.enterprise.ai.runtime.memory.RuntimeSessionMemoryKey;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.state.JsonFileAgentStateStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BusinessReadCollectionTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String,Object> SCHEMA = Map.of("properties", Map.of(
            "current", Map.of("type","integer"), "size", Map.of("type","integer"), "region", Map.of("type","string")));
    private static final Map<String,Object> ARGS = Map.of("current",1,"size",1,"region","北");
    private static final BusinessReadCollection.Request SUM = new BusinessReadCollection.Request("SUM","amount",8);

    private static Map<String,Object> page(int id, String unit) {
        return Map.of("rows",List.of(Map.of("id",id,"currency",unit,"amount",new BigDecimal("0." + id))),"total",2);
    }

    @Test void serverCombinesOnlyConsistentUnitsAndChecksDeclaredMeasureSemantics() {
        var answer = BusinessReadCollection.collect(JSON,SUM,SCHEMA,ARGS,page(1,"CNY"), null, a -> page(2,"CNY"));
        assertEquals(Map.of("sum",new BigDecimal("0.3"),"unit","CNY"),answer.output());
        var mismatch = BusinessReadCollection.collect(JSON,SUM,SCHEMA,ARGS,page(1,"CNY"), null, a -> page(2,"USD"));
        assertFalse(mismatch.complete());
        assertTrue(mismatch.output().isEmpty());
        var denied = Map.<String,Object>of("rows",List.of(Map.of("currency","CNY","amount",4)),"total",1,
                "_measures",Map.of("/rows/amount",Map.of("comparable",true,"additive",false)));
        assertFalse(BusinessReadCollection.collect(JSON,SUM,SCHEMA,ARGS,denied,null, a -> fail()).complete());
    }

    @Test void stopsOnDuplicateInconsistentTotalsMissingEvidenceAndCallerLimits() {
        for (var invalid : List.of(page(1,"CNY"),Map.<String,Object>of("rows",List.of(Map.of("id",2)),"total",3),
                Map.<String,Object>of("rows",List.of(Map.of("id",2)),"total",2,"current",1),
                Map.<String,Object>of("rows",List.of(),"total",2),Map.<String,Object>of("rows",List.of(Map.of("id",2)),"total",2,"truncated",true))) {
            var result = BusinessReadCollection.collect(JSON,SUM,SCHEMA,ARGS,page(1,"CNY"), null, a -> invalid);
            assertFalse(result.complete());
            assertTrue(result.output().isEmpty());
        }
        var bound = BusinessReadCollection.request(Map.of("operation","LIST","maxPages",1));
        var result = BusinessReadCollection.collect(JSON,bound,SCHEMA,ARGS,page(1,"CNY"),null, a -> fail());
        assertEquals("PAGE_LIMIT",result.coverage().get("reason"));
        assertFalse(BusinessReadCollection.collect(JSON,SUM,SCHEMA,ARGS,Map.of("rows",List.of()),null, a -> fail()).complete());
        assertFalse(BusinessReadCollection.collect(JSON,SUM,SCHEMA,Map.of("current",2,"size",1),page(1,"CNY"),null, a -> fail()).complete());
        assertFalse(BusinessReadCollection.collect(JSON,SUM,Map.of(),ARGS,page(1,"CNY"),null, a -> fail()).complete());
        assertFalse(BusinessReadCollection.collect(JSON,SUM,SCHEMA,Map.of("current",1,"size",1,"offset",10),page(1,"CNY"),null, a -> fail()).complete());
        assertThrows(IllegalArgumentException.class, () -> BusinessReadCollection.request(Map.of("operation","LIST","maxPages",9)));
        assertThrows(IllegalArgumentException.class, () -> BusinessReadCollection.request(Map.of("operation","GROUP_COUNT","field","token")));
        assertThrows(IllegalArgumentException.class, () -> BusinessReadCollection.request(Map.of("operation","COUNT","tool","write")));
    }

    @Test void nestedPagingChangesOnlyTheDeclaredPageNumber() {
        var contract = Map.<String,Object>of("properties",Map.of("body",SCHEMA));
        var args = Map.<String,Object>of("body",ARGS);
        var distinct = BusinessReadCollection.request(Map.of("operation","DISTINCT_COUNT","field","currency"));
        var result = BusinessReadCollection.collect(JSON,distinct,contract,args,page(1,"CNY"),null, next -> {
            assertEquals(Map.of("body",Map.of("current",2,"size",1,"region","北")),next);
            return page(2,"CNY");
        });
        assertEquals(Map.of("distinctCount",1),result.output());
        assertEquals(1,ARGS.get("current"));
    }

    @Test void sessionScopeIsConsumedOnceAndAChangedVersionOrSensitiveFieldInvalidatesIt(@TempDir Path dir) {
        var key = new RuntimeSessionMemoryKey(true,"t","1","a","s","u","s","EMBED_SESSION");
        var store = new JsonFileAgentStateStore(dir);
        try {
            var first = new BusinessReadFilters();
            first.begin(store,key,1L);
            first.remember("listing","r1",null,ARGS,SCHEMA, Map.of());
            first.finish();
            var recovered = new BusinessReadFilters();
            recovered.begin(store,key,1L);
            var merged = recovered.resolve("listing","r1",Map.of(),SCHEMA,List.of(),null,true,Set.of());
            assertEquals(Map.of("region","北"),merged.args());
            var third = new BusinessReadFilters();
            third.begin(store,key,1L);
            assertThrows(IllegalArgumentException.class,() -> third.resolve("listing","r1",Map.of(),SCHEMA,List.of(),null,true,Set.of()));
            first.finish();
            var changed = new BusinessReadFilters();
            changed.begin(store,key,2L);
            assertThrows(IllegalArgumentException.class,() -> changed.resolve("listing","r1",Map.of(),SCHEMA,List.of(),null,true,Set.of()));
            changed.remember("listing","r1",null,Map.of("region","南","password","denied"), SCHEMA, Map.of());
            changed.finish();
            var next = new BusinessReadFilters();
            next.begin(store,key,2L);
            assertThrows(IllegalArgumentException.class,() -> next.resolve("listing","r1",Map.of(),SCHEMA,List.of(),null,true,Set.of()));
        } finally { store.close(); }
    }

    @Test void businessSizeIsNotAPagingParameterOnItsOwn() {
        var values = new java.util.LinkedHashMap<String,Object>(Map.of("size",36,"region","北"));
        VerifiedReadPages.removePaging(values,SCHEMA);
        assertEquals(Map.of("size",36,"region","北"),values);
    }

    @Test @SuppressWarnings("unchecked")
    void checkpointKeepsBudgetAndKnownFiltersAndDoesNotAllowTheBrowserToChangeTheCollection() throws Exception {
        var sessions = mock(AgentInputSessionService.class);
        var turn = new AgentUiTurn(sessions,null,null, null, null, false);
        var spec = JSON.readTree("""
                {"title":"查询地区","arguments":{"current":1,"size":1},"fields":[{"key":"region","label":"地区","type":"string"}]}
                """);
        var options = Map.<String,Object>of("operation","GROUP_COUNT","field","team");
        var ui = turn.ask("AGENTSCOPE","tr","分组统计",new AgentUiTurn.Target("CAPABILITY","listing","r1"),
                spec,0,SCHEMA,new AgentUiTurn.CollectionRead(options,SCHEMA,3));
        assertFalse(ui.toString().contains("GROUP_COUNT"));
        var checkpoint = ArgumentCaptor.forClass(Map.class);
        verify(sessions).create(isNull(),eq("tr"),any(),checkpoint.capture());
        var query = AgentUiTurn.restore(checkpoint.getValue(),Map.of("region","北"));
        assertEquals(ARGS,query.parameters());
        assertEquals(options,query.collection().options());
        assertEquals(3,query.collection().calls());
        assertThrows(IllegalArgumentException.class,() -> AgentUiTurn.restore(checkpoint.getValue(),Map.of("region","北","readCollection","other")));
    }
}
