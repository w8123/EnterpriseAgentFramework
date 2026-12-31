package com.enterprise.ai.control.compat;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class ModelMcpPlatformWriteAdapterTest {
    private final ObjectMapper json = new ObjectMapper();
    private final KnowledgeModelConsoleProxyController proxy = mock(KnowledgeModelConsoleProxyController.class);
    private final ModelMcpPlatformWriteAdapter adapter = new ModelMcpPlatformWriteAdapter(proxy, json);

    @Test void modelOperationsShareTheOwnerEnvelopeAndKeepTheSignedProxyRoutes() throws Exception {
        var data = Map.of("id", "model-a");
        var envelope = ResponseEntity.ok(json.writeValueAsBytes(Map.of("code", 200, "data", data)));
        var payload = json.writeValueAsBytes(data);
        when(proxy.modelSend(HttpMethod.GET, "/model/templates/t", null)).thenReturn(envelope);
        when(proxy.modelSend(HttpMethod.GET, "/model/instances/m/price", null)).thenReturn(envelope);
        when(proxy.modelSend(HttpMethod.PUT, "/model/instances/m/price", payload)).thenReturn(envelope);
        when(proxy.modelSend(HttpMethod.POST, "/model/instances/m/test-connection-model", payload)).thenReturn(envelope);
        when(proxy.modelSend(HttpMethod.POST, "/model/instances/m/connection-models", payload)).thenReturn(envelope);
        when(proxy.modelSend(HttpMethod.POST, "/model/instances/from-template/t", payload)).thenReturn(envelope);
        Map<String, Object> body = Map.copyOf(data);
        var expected = ResponseEntity.ok(json.valueToTree(data));
        assertEquals(expected, adapter.template("t"));
        assertEquals(expected, adapter.price("m"));
        assertEquals(expected, adapter.updateModelPrice("m", body));
        assertEquals(expected, adapter.testConnectionModel("m", body));
        assertEquals(expected, adapter.createConnectionModel("m", body));
        assertEquals(expected, adapter.createModelFromTemplate("t", body));
    }

    @Test void missingEnvelopeCannotConfirmAnOperationOrCauseARetry() throws Exception {
        when(proxy.modelSend(HttpMethod.POST, "/model/instances/m/connection-models", json.writeValueAsBytes(Map.of())))
                .thenReturn(ResponseEntity.ok(json.writeValueAsBytes(Map.of("id", "model-a"))));
        assertEquals(503, adapter.createConnectionModel("m", Map.of()).getStatusCode().value());
        verify(proxy, times(1)).modelSend(any(), any(), any());
    }
}
