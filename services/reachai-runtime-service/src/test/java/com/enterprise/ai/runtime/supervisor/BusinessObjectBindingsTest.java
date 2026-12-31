package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.execution.interaction.ReadArguments;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class BusinessObjectBindingsTest {
    private final BusinessObjectBindings objects = new BusinessObjectBindings();
    private static final String OWNER = "owner:erp";
    private static final Map<String,Object> INTEGER = Map.of("type","integer");
    private static final Map<String,Object> ARRAY = Map.of("type","array","items",INTEGER);
    private static final Map<String,Object> SPEC = Map.of("from","read-1","object","product","identifier","id");
    private static final Map<String,Object> PROVIDES = Map.of("object","product","identifier","id",
            "path","data.list[].id","labelPath","detail.name");

    private Map<String,Object> register(List<?> list) {
        objects.remember("products",Map.of("provides",List.of(PROVIDES)));
        var payload = new LinkedHashMap<String,Object>();
        objects.register("products",null,OWNER,Map.of("data",Map.of("list",list)),true,null,payload);
        return payload;
    }

    private BusinessObjectBindings.Plan plan(Map<String,Object> spec, String scope, boolean multiple) {
        var input = Map.of("parameter","query.id","object","product","identifier","id","multiple",multiple);
        objects.remember("detail",Map.of("accepts",List.of(input)));
        var schema = Map.<String,Object>of("type","object","properties",Map.of("query",Map.of("type","object",
                "required",List.of("id"),"properties",Map.of("id",multiple ? ARRAY : INTEGER))));
        return objects.resolve("detail",scope,new BusinessReadFilters.Bound(Map.of(),null,false),
                BusinessObjectBindings.requests(Map.of("query.id",spec)),schema,true,true,false,12);
    }

    @Test void selectedUsageNarrowsOnlyTheOverriddenParameterAndStillMergesOutputs() {
        var purchase = Map.of("object","purchase_in_order","identifier","id","path","incoming.id");
        objects.remember("source",Map.of("provides",List.of(PROVIDES),"usages",List.of(
                Map.of("key","in","provides",List.of(purchase)))));
        var payload = new LinkedHashMap<String,Object>();
        objects.register("source","in",OWNER,Map.of("data",Map.of("list",List.of(Map.of("id",7))),
                "incoming",Map.of("id",9)),true,null,payload);
        assertEquals(2,((List<?>)payload.get("_providedObjects")).size());
        var generic = Map.of("parameter","bizId","object","product","identifier","id");
        var specific = Map.of("parameter","bizId","object","purchase_in_order","identifier","id");
        var shared = Map.of("parameter","productId","object","product","identifier","id");
        objects.remember("details",Map.of("accepts",List.of(generic,shared),"usages",List.of(
                Map.of("key","in","accepts",List.of(specific)))));
        var schema = Map.<String,Object>of("type","object","properties",Map.of("bizId",INTEGER,"productId",INTEGER));
        var base = new BusinessReadFilters.Bound(Map.of(),"in",false);
        var wrong = BusinessObjectBindings.requests(Map.of("bizId",SPEC));
        var error = assertThrows(BusinessObjectBindings.Rejection.class,
                () -> objects.resolve("details",OWNER,base,wrong,schema,true,true,false,12));
        assertEquals("OBJECT_BINDING_TYPE_MISMATCH",error.details.get("code"));
        var right = BusinessObjectBindings.requests(Map.of("bizId",Map.of("from","read-1",
                "object","purchase_in_order","identifier","id"),"productId",SPEC));
        assertEquals(Map.of("bizId",9,"productId",7),objects.resolve("details",OWNER,base,right,schema,
                true,true,false,12).calls().get(0).arguments());
        assertEquals(Map.of("bizId",7),objects.resolve("details",OWNER,
                new BusinessReadFilters.Bound(Map.of(),null,false),wrong,schema,true,true,false,12).calls().get(0).arguments());
    }

    @Test void exactMatchUsesTheOriginalRowAndComparesNumbersWithoutConvertingText() {
        var detail = new HashMap<>(Map.of("name","红色","size",new BigDecimal("1.0")));
        register(List.of(Map.of("id",7,"detail",detail),Map.of("id",8,"detail",Map.of("name","蓝色","size","1"))));
        detail.put("name","蓝色");
        var spec = new HashMap<>(SPEC);
        for (var match : List.of(Map.of("field","detail.name","equals","红色"),Map.of("rowIndex",0),
                Map.of("field","detail.size","equals",1))) {
            spec.put("match",match);
            assertEquals(Map.of("query",Map.of("id",List.of(7))),plan(spec,OWNER,true).calls().get(0).arguments());
        }
        spec.put("match",Map.of("rowIndex",1,"field","detail.name","equals","红色"));
        var none = assertThrows(BusinessObjectBindings.Rejection.class, () -> plan(spec,OWNER,false));
        assertEquals("OBJECT_BINDING_NO_MATCH",none.details.get("code"));
    }

    @Test void rejectsCrossSystemHandlesPrivatePathsAndMalformedMatchWithoutFallback() {
        register(List.of(Map.of("id",1)));
        var mismatch = assertThrows(BusinessObjectBindings.Rejection.class, () -> plan(SPEC,"linked:2:erp",false));
        assertEquals("OBJECT_BINDING_TYPE_MISMATCH",mismatch.details.get("code"));
        var spec = new HashMap<>(SPEC);
        for (var match : List.of(Map.of("field","id"),Map.of("equals",1),Map.of("rowIndex",800),
                Map.of("rowIndex",0.5),Map.of("rowIndex",0,"extra","bad"),Map.of("field","_meta","equals",1),
                Map.of("field","data.credential","equals",1),Map.of("field","constructor","equals",1))) {
            spec.put("match",match);
            assertThrows(IllegalArgumentException.class, () -> plan(spec,OWNER,false));
        }
        spec.put("selectAll","true");
        assertThrows(IllegalArgumentException.class, () -> plan(spec,OWNER,false));
        assertThrows(IllegalArgumentException.class, () -> BusinessObjectBindings.requests(Map.of("a.prototype",SPEC)));
    }

    @Test void extractionIsBoundedAndAmbiguityExposesOnlyTwelveLabelsAndIndices() {
        var rows = IntStream.range(0,801).mapToObj(i -> Map.of("id",i,"detail",Map.of("name","商品"+i))).toList();
        var payload = register(rows);
        assertEquals(List.of(Map.of("object","product","identifier","id","count",800L,"complete",false)),
                payload.get("_providedObjects"));
        var ambiguous = assertThrows(BusinessObjectBindings.Rejection.class, () -> plan(SPEC,OWNER,false));
        var choices = (List<?>) ambiguous.details.get("candidates");
        assertEquals(12,choices.size());
        assertEquals(Map.of("rowIndex",0,"label","商品0"),choices.get(0));
        var all = new HashMap<>(SPEC);
        all.put("selectAll",true);
        assertThrows(IllegalArgumentException.class, () -> plan(all,OWNER,true));
        var plan = plan(all,OWNER,false);
        assertEquals(8,plan.calls().size());
        assertFalse(plan.sourceComplete());
    }

    @Test void deduplicationRetainsTheFirstNumericRepresentationAndArrayValidationIsOptIn() {
        register(List.of(Map.of("id",7),Map.of("id",7.0),Map.of("id","")));
        assertEquals(Map.of("query",Map.of("id",7)),plan(SPEC,OWNER,false).calls().get(0).arguments());
        var schema = Map.<String,Object>of("type","object","properties",Map.of("ids",ARRAY));
        var input = Map.<String,Object>of("ids",List.of(1,2));
        assertThrows(IllegalArgumentException.class, () -> ReadArguments.checked(input,schema));
        assertThrows(IllegalArgumentException.class, () -> ReadArguments.checkedBindings(input,schema,Set.of("other")));
        assertThrows(IllegalArgumentException.class, () -> ReadArguments.checkedBindings(
                Map.of("ids",List.of(1,"2")),schema,Set.of("ids")));
        assertEquals(input,ReadArguments.checkedBindings(input,schema,Set.of("ids")));
    }

    @Test void malformedOrPrivateOutputPathsNeverRegisterHandles() {
        var output = new LinkedHashMap<String,Object>();
        for (String path : List.of("data.list[0].id","data.api_key","_private.id","row.constructor","data..id")) {
            var spec = new HashMap<>(PROVIDES);
            spec.put("path",path);
            objects.remember("products",Map.of("provides",List.of(spec)));
            objects.register("products",null,OWNER,Map.of(),true,null,output);
            assertTrue(output.isEmpty());
        }
        var payload = register(new ArrayList<>());
        assertEquals("read-1",payload.get("_resultRef"));
        assertFalse(payload.containsKey("_providedObjects"));
        assertEquals("OBJECT_BINDING_NO_MATCH", assertThrows(BusinessObjectBindings.Rejection.class,
                () -> plan(SPEC,OWNER,false)).details.get("code"));
    }
}
