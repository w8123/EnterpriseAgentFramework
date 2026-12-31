package com.enterprise.ai.common.net;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EgressIpPolicyTest {

    @Test
    void alwaysDeniesMetadataZeroCgnatMulticastAndIpv6MappedBypassAddresses() throws Exception {
        assertTrue(EgressIpPolicy.isAlwaysDeniedAddress(InetAddress.getByName("0.0.0.0")));
        assertTrue(EgressIpPolicy.isAlwaysDeniedAddress(InetAddress.getByName("0.1.2.3")));
        assertTrue(EgressIpPolicy.isAlwaysDeniedAddress(InetAddress.getByName("169.254.169.254")));
        assertTrue(EgressIpPolicy.isAlwaysDeniedAddress(InetAddress.getByName("100.100.100.200")));
        assertTrue(EgressIpPolicy.isAlwaysDeniedAddress(InetAddress.getByName("100.64.0.1")));
        assertTrue(EgressIpPolicy.isAlwaysDeniedAddress(InetAddress.getByName("224.0.0.1")));
        assertTrue(EgressIpPolicy.isAlwaysDeniedAddress(InetAddress.getByName("::")));
        assertTrue(EgressIpPolicy.isAlwaysDeniedAddress(InetAddress.getByName("fe80::1")));
        assertTrue(EgressIpPolicy.isAlwaysDeniedAddress(InetAddress.getByName("fd00:ec2::254")));
        assertTrue(EgressIpPolicy.isAlwaysDeniedAddress(InetAddress.getByName("::ffff:169.254.169.254")));
        assertTrue(EgressIpPolicy.isAlwaysDeniedAddress(InetAddress.getByName("64:ff9b::169.254.169.254")));
        assertTrue(EgressIpPolicy.isAlwaysDeniedAddress(InetAddress.getByName("2002:a9fe:a9fe::1")));

        assertFalse(EgressIpPolicy.isAlwaysDeniedAddress(InetAddress.getByName("127.0.0.1")));
        assertFalse(EgressIpPolicy.isAlwaysDeniedAddress(InetAddress.getByName("10.1.2.3")));
        assertFalse(EgressIpPolicy.isAlwaysDeniedAddress(InetAddress.getByName("93.184.216.34")));
    }

    @Test
    void detectsPrivateAndLoopbackAddressesAndProtectsPlatformPorts() throws Exception {
        assertTrue(EgressIpPolicy.isPrivateOrLoopback(InetAddress.getByName("127.0.0.1")));
        assertTrue(EgressIpPolicy.isPrivateOrLoopback(InetAddress.getByName("::1")));
        assertTrue(EgressIpPolicy.isPrivateOrLoopback(InetAddress.getByName("10.0.0.1")));
        assertTrue(EgressIpPolicy.isPrivateOrLoopback(InetAddress.getByName("172.16.0.1")));
        assertTrue(EgressIpPolicy.isPrivateOrLoopback(InetAddress.getByName("192.168.1.1")));
        assertTrue(EgressIpPolicy.isPrivateOrLoopback(InetAddress.getByName("fc00::1")));
        assertFalse(EgressIpPolicy.isPrivateOrLoopback(InetAddress.getByName("93.184.216.34")));

        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        InetAddress intranet = InetAddress.getByName("10.1.2.3");
        assertTrue(EgressIpPolicy.isDeniedLoopbackPlatformPort(URI.create("http://127.0.0.1:18601/api"), loopback));
        assertTrue(EgressIpPolicy.isDeniedLoopbackPlatformPort(URI.create("http://127.0.0.1:18602/internal"), loopback));
        assertTrue(EgressIpPolicy.isDeniedLoopbackPlatformPort(URI.create("http://127.0.0.1:18605/model"), loopback));
        assertTrue(EgressIpPolicy.isDeniedLoopbackPlatformPort(URI.create("http://127.0.0.1:18608/run"), loopback));
        assertFalse(EgressIpPolicy.isDeniedLoopbackPlatformPort(URI.create("http://127.0.0.1:48080/admin-api"), loopback));
        assertFalse(EgressIpPolicy.isDeniedLoopbackPlatformPort(URI.create("http://10.1.2.3:18601/api"), intranet));

        assertTrue(EgressIpPolicy.isDeniedLoopbackPlatformPort(URI.create("http://127.0.0.1:18609"), loopback));
        assertTrue(EgressIpPolicy.isDeniedPrivateOrLoopbackPlatformPort(
                URI.create("http://reachai-document-service:18609/internal/document"), intranet));
        assertTrue(EgressIpPolicy.isReachAiInternalPort(18608));
        assertTrue(EgressIpPolicy.isReachAiInternalPort(URI.create("http://reachai-sandbox:18608/v1/python/execute")));
        assertFalse(EgressIpPolicy.isReachAiInternalPort(URI.create("http://ollama.local:11434/v1/models")));
        assertTrue(EgressIpPolicy.isDeniedPrivateOrLoopbackPlatformPort(
                URI.create("http://10.1.2.3:18608/v1/python/execute"), intranet));
        assertTrue(EgressIpPolicy.isDeniedPrivateOrLoopbackPlatformPort(
                URI.create("http://10.1.2.3:18605/internal/capability/projects/by-id/1/onboarding"), intranet));
        assertFalse(EgressIpPolicy.isDeniedPrivateOrLoopbackPlatformPort(
                URI.create("http://10.1.2.3:11434/v1/models"), intranet));
        assertTrue(EgressIpPolicy.reachAiInternalPorts().containsAll(
                java.util.Set.of(18601, 18602, 18603, 18604, 18605, 18608, 18609)));
    }

    @Test
    void parsesFormatsAndMatchesScopedEgressAllowRules() {
        var globalHost = EgressIpPolicy.EgressAllowRule.parse("ERP.Corp.Local");
        assertTrue(globalHost != null && "erp.corp.local".equals(globalHost.format()));
        assertTrue(globalHost.matches("erp.corp.local", 48080, "yudao-erp"));
        assertTrue(globalHost.matches("erp.corp.local", 80, null));

        var portScoped = EgressIpPolicy.EgressAllowRule.parse("127.0.0.1:48080");
        assertTrue(portScoped != null && "127.0.0.1:48080".equals(portScoped.format()));
        assertTrue(portScoped.matches("127.0.0.1", 48080, "p1"));
        assertFalse(portScoped.matches("127.0.0.1", 8080, "p1"));

        var projectAndPort = EgressIpPolicy.EgressAllowRule.parse("127.0.0.1:48080@yudao-erp");
        assertTrue(projectAndPort != null && "127.0.0.1:48080@yudao-erp".equals(projectAndPort.format()));
        assertTrue(projectAndPort.matches("127.0.0.1", 48080, "yudao-erp"));
        assertTrue(projectAndPort.matches("127.0.0.1", 48080, "YUDAO-ERP"));
        assertFalse(projectAndPort.matches("127.0.0.1", 48080, "other-project"));
        assertFalse(projectAndPort.matches("127.0.0.1", 48080, null));
        assertFalse(projectAndPort.matches("127.0.0.1", 48081, "yudao-erp"));

        var projectOnly = EgressIpPolicy.EgressAllowRule.parse("erp.internal@yudao-erp");
        assertTrue(projectOnly != null && "erp.internal@yudao-erp".equals(projectOnly.format()));
        assertTrue(projectOnly.matches("erp.internal", 443, "yudao-erp"));
        assertFalse(projectOnly.matches("erp.internal", 443, "crm"));
    }
}
