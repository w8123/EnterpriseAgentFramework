package com.enterprise.ai.model.runtime;

import com.enterprise.ai.common.exception.BizException;
import com.enterprise.ai.model.service.*;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import static org.junit.jupiter.api.Assertions.*;

class CapabilityChallengeTest {
    private final ObjectMapper json = new ObjectMapper();

    private Map<String,Object> call(String name,String code) {
        return Map.of("id","id_"+code,"type","function","function",Map.of(
                "name",name,"arguments","{\"code\":\""+code+"\"}"));
    }

    @Test void toolChecksRequireActualMatchingStructuredCalls() {
        var probe = CapabilityChallenge.create("parallel",json);
        var first = call("report_code",probe.code());
        var second = call("report_code",probe.code()+"7");
        var response = ChatResponse.builder().content("ok").build();
        assertThrows(BizException.class,()->probe.validate(response,json));
        response.setToolCalls(json.valueToTree(List.of(first)));
        assertThrows(BizException.class,()->probe.validate(response,json));
        response.setToolCalls(json.valueToTree(List.of(first,call("delete_order",probe.code()+"7"))));
        assertThrows(BizException.class,()->probe.validate(response,json));
        response.setToolCalls(json.valueToTree(List.of(second,first)));
        assertEquals("验证通过",probe.validate(response,json).getContent());
        var single = CapabilityChallenge.create("tools",json);
        response.setToolCalls(json.valueToTree(List.of(call("report_code",single.code()))));
        assertNull(single.validate(response,json).getToolCalls());
    }

    @Test void schemaChecksValueNotDisclosedInThePrompt() {
        var probe = CapabilityChallenge.create("schema",json);
        assertFalse(probe.request().getMessages().get(0).getContent().contains(probe.code()));
        var reply = ChatResponse.builder().content("{\"code\":\""+probe.code()+"\"}").build();
        assertDoesNotThrow(()->probe.validate(reply,json));
        reply.setContent(reply.getContent()+"{}");
        assertThrows(BizException.class,()->probe.validate(reply,json));
        var reasoning = CapabilityChallenge.create("reasoning",json);
        assertThrows(BizException.class,()->reasoning.validate(reply,json));
        reply.setReasoningContent("text");
        assertNull(reasoning.validate(reply,json).getReasoningContent());
    }

    @Test void streamingRequiresActualContentAndCompletion() {
        var probe = CapabilityChallenge.create("stream",json);
        var event = ModelStreamEvent.contentDelta(probe.code());
        assertThrows(BizException.class,()->probe.readStream(Flux.just(event)));
        assertThrows(BizException.class,()->probe.readStream(Flux.just(event,ModelStreamEvent.error("failed"))));
        var response = probe.readStream(Flux.just(event,ModelStreamEvent.completed("stop")));
        assertDoesNotThrow(()->probe.validate(response,json));
    }
}
