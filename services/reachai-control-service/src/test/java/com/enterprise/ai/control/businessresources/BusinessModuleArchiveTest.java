package com.enterprise.ai.control.businessresources;

import com.enterprise.ai.common.capability.ProjectModuleCatalog.*;
import com.enterprise.ai.control.aicoding.onboarding.OnboardingModuleReferences;
import com.enterprise.ai.control.client.capability.ProjectModuleClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.enterprise.ai.control.pageworkbench.application.PageModuleAssignments;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BusinessModuleArchiveTest {
    private final ProjectModuleClient modules = mock(ProjectModuleClient.class);
    private final PageModuleAssignments pages = mock(PageModuleAssignments.class);
    private final OnboardingModuleReferences checkpoint = mock(OnboardingModuleReferences.class);
    private final RuntimeProxyClient runtime = mock(RuntimeProxyClient.class);
    private final ProjectModuleEpoch epochs = mock(ProjectModuleEpoch.class);
    private final BusinessModuleArchive service = new BusinessModuleArchive(modules, pages, checkpoint, runtime,
            mock(InternalServiceAuthSigner.class), new ObjectMapper(), epochs);
    private final String key = "m_" + "a".repeat(32);
    private final BusinessResourceDirectory.Project project = new BusinessResourceDirectory.Project(2L, "shop", "商城", true, "REGISTERED", null, false);
    private final ReferenceQuery query = new ReferenceQuery(2L, "shop", key);
    @BeforeEach void prepare() {
        when(modules.archive(2L, key, new Archive("PREPARE", 2L))).thenReturn(row("ARCHIVING", 3));
        when(modules.archive(2L, key, new Archive("CANCEL", 3L))).thenReturn(row("ACTIVE", 4));
        when(modules.archive(2L, key, new Archive("COMMIT", 3L))).thenReturn(row("ARCHIVED", 4));
    }
    private Entry row(String status, long revision) { return new Entry(key, "订单", "", status, revision); }
    private void archive() { service.archive(project, key, 2L, 4L); }
    private void rejected(int expected) {
        assertEquals(expected, assertThrows(ResponseStatusException.class, this::archive).getStatusCode().value());
        verify(modules).archive(2L, key, new Archive("CANCEL", 3L));
        verify(modules, never()).archive(2L, key, new Archive("COMMIT", 3L));
    }
    @Test void referencedPage() {
        when(pages.inUse(2L, "shop", key)).thenReturn(true);
        rejected(409);
        verifyNoInteractions(runtime);
    }
    @Test void openCheckpoint() {
        when(checkpoint.isOpen(2L, "shop", key)).thenReturn(true);
        rejected(409);
        verifyNoInteractions(runtime);
    }
    @Test void referencedAgent() {
        when(runtime.projectModuleReferences(any(), any())).thenReturn(new References(query,true));
        rejected(409);
    }
    @Test void unavailableOrMissing() { rejected(502); }
    @Test void wrongScope() {
        when(runtime.projectModuleReferences(any(), any())).thenReturn(new References(new ReferenceQuery(3L,"other",key),false));
        rejected(502);
    }
    @Test void clear() {
        when(runtime.projectModuleReferences(any(), any())).thenReturn(new References(query,false));
        archive();
        var order = inOrder(modules, epochs, checkpoint, pages, runtime);
        order.verify(modules).archive(2L, key, new Archive("PREPARE", 2L));
        order.verify(epochs).advance(2L);
        order.verify(checkpoint).isOpen(2L, "shop", key);
        order.verify(pages).inUse(2L, "shop", key);
        order.verify(runtime).projectModuleReferences(any(), any());
        order.verify(modules).archive(2L, key, new Archive("COMMIT", 3L));
        verify(modules).archive(2L, key, new Archive("COMMIT", 3L));
        verify(modules, never()).archive(2L, key, new Archive("CANCEL", 3L));
    }
}
