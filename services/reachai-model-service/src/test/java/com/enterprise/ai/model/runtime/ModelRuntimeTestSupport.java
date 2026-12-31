package com.enterprise.ai.model.runtime;

import com.enterprise.ai.model.instance.ProviderCapabilityCache;
import com.enterprise.ai.model.service.ModelMeter;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.function.Supplier;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Transport fixtures exercise the normal metering boundary without writing a usage ledger. */
public final class ModelRuntimeTestSupport {
    private ModelRuntimeTestSupport() {}

    static ModelMeter meter() {
        var meter = mock(ModelMeter.class);
        doAnswer(call -> call.getArgument(3, Supplier.class).get())
                .when(meter).measure(any(), anyString(), anyLong(), any());
        doAnswer(call -> call.getArgument(2)).when(meter).stream(any(), any(), any());
        return meter;
    }

    public static OpenAiCompatibleRuntimeClient client(ObjectMapper json) {
        return new OpenAiCompatibleRuntimeClient(json, meter(), mock(ProviderCapabilityCache.class));
    }

    static OpenAiCompatibleRuntimeClient client(ObjectMapper json, OpenAiCompatibleRuntimeClient.DnsLookup dns) {
        return new OpenAiCompatibleRuntimeClient(json, meter(), mock(ProviderCapabilityCache.class), dns);
    }
}
