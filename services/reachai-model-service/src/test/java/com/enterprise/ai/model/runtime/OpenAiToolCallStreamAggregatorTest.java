package com.enterprise.ai.model.runtime;

import com.enterprise.ai.model.service.ModelStreamEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class OpenAiToolCallStreamAggregatorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void aggregatesFragmentedToolCallNameAndArgumentsByIndex() throws Exception {
        OpenAiToolCallStreamAggregator aggregator = new OpenAiToolCallStreamAggregator();

        var first = aggregator.accept(objectMapper.readTree("""
                {"index":0,"id":"call_1","type":"function","function":{"name":"look","arguments":""}}
                """));
        var second = aggregator.accept(objectMapper.readTree("""
                {"index":0,"function":{"name":"up","arguments":"{\\"q\\":"}}
                """));
        var last = aggregator.accept(objectMapper.readTree("""
                {"index":0,"function":{"arguments":"\\"demo\\"}"}}
                """));

        assertEquals("call_1", last.getId());
        assertEquals("lookup", first.getName() + second.getName());
        assertEquals("{\"q\":\"demo\"}", first.getArguments() + second.getArguments() + last.getArguments());
    }

    @Test
    void emitsToolCallDeltaFragments() throws Exception {
        OpenAiToolCallStreamAggregator aggregator = new OpenAiToolCallStreamAggregator();
        ModelStreamEvent.ToolCallDelta delta = aggregator.accept(objectMapper.readTree("""
                {"index":1,"id":"c2","function":{"name":"plan","arguments":"{"}}
                """));
        assertEquals(1, delta.getIndex());
        assertEquals("c2", delta.getId());
        assertEquals("plan", delta.getName());
        assertEquals("{", delta.getArguments());
    }

    @Test
    void ignoresJavaNullAndJsonNullWithoutCreatingState() {
        OpenAiToolCallStreamAggregator aggregator = new OpenAiToolCallStreamAggregator();

        assertNull(aggregator.accept(null));
        assertNull(aggregator.accept(objectMapper.nullNode()));

    }

    @Test
    void defaultsMissingTypeToFunctionInDelta() throws Exception {
        OpenAiToolCallStreamAggregator aggregator = new OpenAiToolCallStreamAggregator();

        ModelStreamEvent.ToolCallDelta delta = aggregator.accept(objectMapper.readTree("""
                {"index":0,"id":"c3","function":{"name":"do","arguments":""}}
                """));

        assertEquals("function", delta.getType());
    }

    @Test
    void emitsOnlyCurrentFragmentsAndRetainsCallIdentity() throws Exception {
        OpenAiToolCallStreamAggregator aggregator = new OpenAiToolCallStreamAggregator();

        ModelStreamEvent.ToolCallDelta first = aggregator.accept(objectMapper.readTree("""
                {"index":0,"id":"call_9","type":"function","function":{"name":"get","arguments":"{\\"a\\":"}}
                """));
        ModelStreamEvent.ToolCallDelta second = aggregator.accept(objectMapper.readTree("""
                {"index":0,"function":{"name":"User","arguments":"1}"}}
                """));

        assertNotNull(first);
        assertEquals("User", second.getName());
        assertEquals("1}", second.getArguments());
        assertEquals("call_9", second.getId());

        assertEquals("getUser", first.getName() + second.getName());
        assertEquals("{\"a\":1}", first.getArguments() + second.getArguments());
    }

    @Test
    void keepsInterleavedIndicesIndependent() throws Exception {
        OpenAiToolCallStreamAggregator aggregator = new OpenAiToolCallStreamAggregator();

        var first = aggregator.accept(objectMapper.readTree("{\"index\":0,\"id\":\"c0\",\"function\":{\"name\":\"a\",\"arguments\":\"left-\"}}"));
        var second = aggregator.accept(objectMapper.readTree("{\"index\":1,\"id\":\"c1\",\"function\":{\"name\":\"x\",\"arguments\":\"right-\"}}"));
        var left = aggregator.accept(objectMapper.readTree("{\"index\":0,\"function\":{\"name\":\"b\",\"arguments\":\"0\"}}"));
        var right = aggregator.accept(objectMapper.readTree("{\"index\":1,\"function\":{\"name\":\"y\",\"arguments\":\"1\"}}"));

        assertEquals("c0", left.getId());
        assertEquals("c1", right.getId());
        assertEquals("ab", first.getName() + left.getName());
        assertEquals("xy", second.getName() + right.getName());
        assertEquals("left-0", first.getArguments() + left.getArguments());
        assertEquals("right-1", second.getArguments() + right.getArguments());
    }

    @Test
    void reflectsLaterIdAndTypeUpdatesWithoutLosingFunctionFragments() throws Exception {
        OpenAiToolCallStreamAggregator aggregator = new OpenAiToolCallStreamAggregator();

        var first = aggregator.accept(objectMapper.readTree("{\"index\":0,\"id\":\"old_id\",\"type\":\"function\",\"function\":{\"name\":\"get\",\"arguments\":\"x\"}}"));
        var second = aggregator.accept(objectMapper.readTree("{\"index\":0,\"id\":\"new_id\",\"type\":\"code_interpreter\"}"));

        assertEquals("old_id", first.getId());
        assertEquals("get", first.getName());
        assertEquals("x", first.getArguments());
        assertEquals("new_id", second.getId());
        assertEquals("code_interpreter", second.getType());
        assertNull(second.getName());
        assertNull(second.getArguments());
    }

    @Test
    void missingFieldsDoNotInventNameOrArguments() throws Exception {
        OpenAiToolCallStreamAggregator aggregator = new OpenAiToolCallStreamAggregator();

        var delta = aggregator.accept(objectMapper.readTree("{\"index\":0,\"id\":\"c7\",\"type\":\"function\"}"));

        assertEquals("c7", delta.getId());
        assertNull(delta.getName());
        assertNull(delta.getArguments());
    }

    @Test
    void doesNotMutatePreviouslyReturnedDeltaWhenLaterFragmentsArrive() throws Exception {
        OpenAiToolCallStreamAggregator aggregator = new OpenAiToolCallStreamAggregator();

        ModelStreamEvent.ToolCallDelta first = aggregator.accept(objectMapper.readTree("""
                {"index":0,"id":"c8","type":"function","function":{"name":"get","arguments":"{\\"a\\":"}}
                """));
        aggregator.accept(objectMapper.readTree("""
                {"index":0,"function":{"name":"User","arguments":"1}"}}
                """));

        assertEquals(0, first.getIndex());
        assertEquals("c8", first.getId());
        assertEquals("function", first.getType());
        assertEquals("get", first.getName());
        assertEquals("{\"a\":", first.getArguments());
    }
}
