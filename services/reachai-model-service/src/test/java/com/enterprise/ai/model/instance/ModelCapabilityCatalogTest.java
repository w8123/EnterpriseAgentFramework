package com.enterprise.ai.model.instance;

import com.enterprise.ai.model.runtime.UpstreamModelListParser;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModelCapabilityCatalogTest {
    static final String PLAN = "https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1";
    static final Map<String,Object> CONNECTION = Map.of("baseUrl",PLAN);
    private ModelInstanceEntity model(String id) {
        var item = new ModelInstanceEntity();
        item.setModelType("LLM");
        item.setModelName(id);
        item.setProtocol("OPENAI_COMPATIBLE");
        item.setProvider("tongyi");
        return item;
    }

    private ModelCapabilityCatalog.Profile profile(String id) {
        return ModelCapabilityCatalog.resolve(model(id), CONNECTION, Map.of(),Map.of(),Map.of(),Map.of());
    }

    @Test void planMatchesOnlyExactModelsAndSeparatesSpecialEndpoints() {
        for (String name : List.of("qwen4-max","qwen3.8-max","qwen3.8-flash","qwen3.7-plus","qwen3.6-flash",
                "deepseek-v4.1-flash","deepseek-v4.1-flash-1017","deepseek-v4.1-flash-1214","glm-5.4"))
            assertTrue(profile(name).capabilities().containsAll(Set.of("chat","vision","tools","reasoning")), name);
        for (String name : List.of("qwen3.7-max","deepseek-v4-pro","deepseek-v4-pro-0813",
                "deepseek-v4-flash-0731","glm-5.2","glm-5.3")) {
            assertFalse(profile(name).capabilities().contains("vision"));
            assertTrue(profile(name).capabilities().containsAll(Set.of("chat","tools","reasoning")));
        }
        assertEquals("DYNAMIC",profile("auto").mode());
        assertEquals(Set.of("decision"),profile("decision-model").capabilities());
        assertEquals(Set.of("chat"),profile("qwen3.8-flash-preview").capabilities());
        assertFalse(ModelCapabilityCatalog.workspace("tongyi",PLAN));
        assertFalse(ModelCapabilityCatalog.workspace("tongyi",PLAN.replace("token-plan","workspace") + ".local"));
        assertTrue(ModelCapabilityCatalog.workspace("tongyi",PLAN.replace("token-plan","sample")));
        var custom = ModelCapabilityCatalog.resolve(model("qwen4-max"),Map.of("baseUrl","https://proxy.example"),
                Map.of(),Map.of(),Map.of(),Map.of());
        assertEquals(Set.of("chat"),custom.capabilities());
    }

    @Test void combineDeclarationsTestsAndManualPolicy() {
        var model = model("qwen3.8-flash");
        var result = ModelCapabilityCatalog.resolve(model, CONNECTION,
                Map.of("reachai",Map.of("disable",List.of("tools","vision"),"enable",List.of("schema"))),
                Map.of("supportsVision",true), Map.of("supportsReasoning",false),
                Map.of("vision-check","OK","parallel-check","OK","stream-check","FAILED"));
        assertEquals(Set.of("chat","schema","stream","json"),result.capabilities());
        assertEquals("DISABLED",result.sources().get("vision"));
        assertEquals("MANUAL",result.sources().get("schema"));
        assertEquals("UNSUPPORTED",result.sources().get("reasoning"));
        assertEquals("BUILTIN",result.sources().get("stream"));
        var runtime = ModelInstanceRuntime.builder().capabilities(result.capabilities()).failedChecks(Set.of("stream")).build();
        assertFalse(ModelFeatures.accepts(runtime,Set.of("stream"),true));
        assertTrue(ModelFeatures.accepts(runtime,Set.of("stream"),false));
    }

    @Test void enrichesOnlyWhitelistedFieldsForTheSameAccount() throws Exception {
        var json = new ObjectMapper();
        var rows = UpstreamModelListParser.parse(json.readTree("""
            {"output":{"models":[{"model":"example","name":"display","features":["function-calling","structured-outputs"],
              "capabilities":["VU","Reasoning","TG"],"model_info":{"context_window":65536,"max_output_tokens":1000},
              "untrusted":"password"}]}}
            """));
        assertEquals("example",rows.get(0).id());
        var cache = new ProviderCapabilityCache(new ModelInstanceRuntimeCache(1000));
        cache.remember("tongyi",CONNECTION,rows);
        var metadata = cache.lookup("tongyi",CONNECTION,"example");
        assertFalse(metadata.containsKey("untrusted"));
        assertTrue(cache.lookup("tongyi",Map.of("baseUrl",PLAN,"apiKey","different"),"example").isEmpty());
        var result = ModelCapabilityCatalog.resolve(model("example"),CONNECTION,Map.of(),Map.of(),metadata,Map.of());
        assertEquals(Set.of("chat","tools","vision","reasoning","json"),result.capabilities());
        assertEquals(65536L,result.limits().get("contextWindow"));
        assertEquals("PROVIDER",result.sources().get("tools"));
    }
}
