package com.enterprise.ai.runtime.execution.http;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeHttpEgressHostServiceTest {
    @Test
    void failedRefreshCannotReuseARevokedConsoleRule() {
        var mapper = mock(RuntimeHttpEgressHostMapper.class);
        var row = new RuntimeHttpEgressHostEntity();
        row.setHost("private.example");
        when(mapper.selectList(any())).thenReturn(List.of(row)).thenThrow(new IllegalStateException("unavailable"));
        var service = new RuntimeHttpEgressHostService(mapper);
        assertEquals(1, service.rules().size());
        service.remove(7L);
        assertEquals(List.of(), service.rules());
        assertEquals(Set.of(), service.hosts());
    }


    @Test
    void reducesWhatAnAdminPastesToAHostAndRefusesMetadataAddresses() {
        assertEquals("erp.corp.local", RuntimeHttpEgressHostService.parseHostAndPort(" http://ERP.corp.local:8080/api/login ", null).host());
        assertEquals("192.168.1.20", RuntimeHttpEgressHostService.parseHostAndPort("192.168.1.20:8443", null).host());
        assertEquals("localhost", RuntimeHttpEgressHostService.parseHostAndPort("localhost", null).host());
        assertThrows(IllegalArgumentException.class, () -> RuntimeHttpEgressHostService.parseHostAndPort("169.254.169.254", null).host());
        assertThrows(IllegalArgumentException.class, () -> RuntimeHttpEgressHostService.parseHostAndPort("metadata.google.internal", null).host());
        assertThrows(IllegalArgumentException.class, () -> RuntimeHttpEgressHostService.parseHostAndPort("http://user:pw@erp", null).host());
        assertThrows(IllegalArgumentException.class, () -> RuntimeHttpEgressHostService.parseHostAndPort("*.corp.local", null).host());
        assertThrows(IllegalArgumentException.class, () -> RuntimeHttpEgressHostService.parseHostAndPort("", null).host());
    }

    @Test
    void addedHostAppliesAtOnceAndIsStoredNormalized() {
        RuntimeHttpEgressHostMapper mapper = mock(RuntimeHttpEgressHostMapper.class);
        RuntimeHttpEgressHostService service = new RuntimeHttpEgressHostService(mapper);
        assertEquals(Set.of(), service.hosts());
        RuntimeHttpEgressHostEntity row = new RuntimeHttpEgressHostEntity();
        row.setHost("erp.corp.local");
        when(mapper.selectList(any())).thenReturn(List.of(row));

        assertEquals("erp.corp.local", service.add("https://ERP.corp.local/", null, null, "ERP", "platform:1:admin").getHost());

        verify(mapper).insert(any(RuntimeHttpEgressHostEntity.class));
        assertEquals(Set.of("erp.corp.local"), service.hosts());
    }

    @Test
    void consoleAllowedHostMayBePrivateOrLoopbackButNeverMetadata() throws Exception {
        WorkflowDnsResolver resolver = host -> new InetAddress[]{InetAddress.getByName(switch (host) {
            case "erp.corp.local" -> "192.168.1.20";
            case "same-box" -> "127.0.0.1";
            case "sneaky" -> "169.254.169.254";
            default -> "10.0.0.5";
        })};
        WorkflowHttpEgressPolicy policy = new WorkflowHttpEgressPolicy(false, "", 3, resolver);
        assertEquals(WorkflowHttpEgressPolicy.ERROR_DNS, assertThrows(WorkflowHttpEgressPolicy.WorkflowHttpEgressException.class,
                () -> policy.validateUri("http://erp.corp.local/api")).code());

        var hosts = mock(RuntimeHttpEgressHostService.class);
        when(hosts.rules()).thenReturn(List.of("erp.corp.local", "same-box", "sneaky").stream()
                .map(host -> new com.enterprise.ai.common.net.EgressIpPolicy.EgressAllowRule(host, 0, "")).toList());
        policy.setConsoleAllowlist(hosts);

        assertEquals("192.168.1.20", policy.validateUri("http://erp.corp.local/api").primaryAddress().getHostAddress());
        assertEquals("127.0.0.1", policy.validateUri("http://same-box:8080/api").primaryAddress().getHostAddress());
        assertThrows(WorkflowHttpEgressPolicy.WorkflowHttpEgressException.class, () -> policy.validateUri("http://sneaky/latest"));
        assertThrows(WorkflowHttpEgressPolicy.WorkflowHttpEgressException.class, () -> policy.validateUri("http://other/api"));
    }

    @Test
    void supportsOptionalPortAndProjectScopingAndRejectsReachAiInternalPorts() throws Exception {
        var parsed = RuntimeHttpEgressHostService.parseHostAndPort("http://127.0.0.1:48080/admin-api", null);
        assertEquals("127.0.0.1", parsed.host());
        assertEquals(48080, parsed.port());

        RuntimeHttpEgressHostMapper mapper = mock(RuntimeHttpEgressHostMapper.class);
        RuntimeHttpEgressHostService service = new RuntimeHttpEgressHostService(mapper);
        assertThrows(IllegalArgumentException.class,
                () -> service.add("127.0.0.1:18604", null, "orders", "bad", "admin"));
        assertThrows(IllegalArgumentException.class,
                () -> service.add("localhost", 18601, null, "bad", "admin"));

        RuntimeHttpEgressHostEntity saved = service.add("127.0.0.1:48080", null, "yudao-erp", "ERP", "admin");
        assertEquals("127.0.0.1", saved.getHost());
        assertEquals(48080, saved.getPort());
        assertEquals("yudao-erp", saved.getProjectCode());

        WorkflowDnsResolver resolver = host -> new InetAddress[]{InetAddress.getByName("127.0.0.1")};
        WorkflowHttpEgressPolicy policy = new WorkflowHttpEgressPolicy(false, "", 3, resolver);
        when(mapper.selectList(any())).thenReturn(List.of(saved));
        policy.setConsoleAllowlist(service);

        assertEquals("127.0.0.1",
                policy.validateUri("http://127.0.0.1:48080/api", "yudao-erp").primaryAddress().getHostAddress());
        assertThrows(WorkflowHttpEgressPolicy.WorkflowHttpEgressException.class,
                () -> policy.validateUri("http://127.0.0.1:48080/api", "other-project"));
        assertThrows(WorkflowHttpEgressPolicy.WorkflowHttpEgressException.class,
                () -> policy.validateUri("http://127.0.0.1:48080/api", null));
        assertThrows(WorkflowHttpEgressPolicy.WorkflowHttpEgressException.class,
                () -> policy.validateUri("http://127.0.0.1:8080/api", "yudao-erp"));
    }
}
