package com.enterprise.ai.control.resources;

import com.enterprise.ai.common.resources.SdkResourceBinding;
import com.enterprise.ai.control.internalauth.ControlInternalServiceAuthVerifier;
import com.enterprise.ai.control.resources.ProjectResourceGrants.KnowledgeGrant;
import com.enterprise.ai.control.resources.ProjectResourceGrants.ModelGrant;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SdkResourceGrantInternalControllerTest {
    private final ObjectMapper json = new ObjectMapper();
    private final ProjectResourceGrants grants = new ProjectResourceGrants();
    private final GrantedProjectModelCatalog models = mock(GrantedProjectModelCatalog.class);
    private final ControlInternalServiceAuthVerifier auth = mock(ControlInternalServiceAuthVerifier.class);
    private final SdkResourceGrantInternalController api = new SdkResourceGrantInternalController(auth, grants, models, json);
    private final SdkResourceBinding model = SdkResourceBinding.model("summary", "m1");
    private final SdkResourceBinding base = SdkResourceBinding.knowledge("rules", 42, "sales");
    private final SdkResourceBinding executor = SdkResourceBinding.executor("order-analysis");

    @Test
    void mediaPinsAreRecheckedAgainstTheCorrectOwnerTypeAndCurrentAlias() throws Exception {
        var grant = new ProjectResourceGrants.Project();
        grant.setProjectId(7L);
        grant.setModels(Map.of("scan", new ModelGrant("m2", true, false)));
        grants.getProjects().put("orders", grant);
        var pin = new SdkResourceBinding("MODEL_OCR", "scan", "m2", null);
        when(models.resolve("orders", "m2", "OCR")).thenReturn("m2");
        assertTrue(api.check(request(7L, List.of(pin))).getBody().allowed());
        verify(models).resolve("orders", "m2", "OCR");
        verify(models, never()).resolveGrantedProjectModel(anyString(), anyString());
        grant.setModels(Map.of("scan", new ModelGrant("m2", false, true)));
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> api.check(request(7L, List.of(pin)))).getStatusCode().value());
        grant.setModels(Map.of("scan", new ModelGrant("other", true, false)));
        assertThrows(ResponseStatusException.class, () -> api.check(request(7L, List.of(pin))));
    }

    @Test
    void pinnedAssetsStopAfterRevocationOrAliasReassignment() throws Exception {
        var grant = new ProjectResourceGrants.Project();
        grant.setProjectId(7L);
        grant.setWorkspaceId("sales");
        var grantedModel = new ModelGrant("m1", true, false);
        var grantedKnowledge = new KnowledgeGrant(42L, true, false);
        grant.setModels(Map.of("summary", grantedModel, "alternate", grantedModel));
        grant.setKnowledge(Map.of("rules", grantedKnowledge));
        grant.setExecutors(Map.of("order-analysis", "ANALYZE_READONLY"));
        grants.getProjects().put("orders", grant);
        assertTrue(api.check(request(7L, List.of(model, base, executor))).getBody().allowed());
        verify(models).resolveGrantedProjectModel("orders", "m1");
        assertThrows(ResponseStatusException.class, () -> api.check(request(8L, List.of(model))));
        grant.setModels(Map.of("summary", new ModelGrant("m2", true, false), "alternate", grantedModel));
        assertThrows(ResponseStatusException.class, () -> api.check(request(7L, List.of(model))));
        grant.setModels(Map.of("alternate", grantedModel));
        assertThrows(ResponseStatusException.class, () -> api.check(request(7L, List.of(model))));
        grant.setKnowledge(Map.of("rules", new KnowledgeGrant(43L, true, false)));
        assertThrows(ResponseStatusException.class, () -> api.check(request(7L, List.of(base))));
        grant.setKnowledge(Map.of("rules", grantedKnowledge));
        grant.setWorkspaceId("finance");
        assertThrows(ResponseStatusException.class, () -> api.check(request(7L, List.of(base))));
        grant.setExecutors(Map.of());
        assertThrows(ResponseStatusException.class, () -> api.check(request(7L, List.of(executor))));
        grant.setModels(Map.of("summary", grantedModel));
        doThrow(new IllegalArgumentException()).when(models).resolveGrantedProjectModel("orders", "m1");
        assertThrows(ResponseStatusException.class, () -> api.check(request(7L, List.of(model))));
    }

    @Test
    void removingOnlyDefinitionUsageInvalidatesTheOriginalPinsEvenWhenOtherAliasesStillGrantTheTarget() throws Exception {
        var grant = new ProjectResourceGrants.Project();
        grant.setProjectId(7L);
        grant.setWorkspaceId("sales");
        var sharedModel = new ModelGrant("m1", true, true);
        var sharedKnowledge = new KnowledgeGrant(42L, true, true);
        grant.setModels(Map.of("summary", sharedModel, "other", sharedModel));
        grant.setKnowledge(Map.of("rules", sharedKnowledge, "other", sharedKnowledge));
        grants.getProjects().put("orders", grant);
        assertTrue(api.check(request(7L, List.of(model, base))).getBody().allowed());

        grant.setModels(Map.of("summary", new ModelGrant("m1", false, true), "other", sharedModel));
        grant.setKnowledge(Map.of("rules", new KnowledgeGrant(42L, false, true), "other", sharedKnowledge));
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> api.check(request(7L, List.of(model)))).getStatusCode().value());
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> api.check(request(7L, List.of(base)))).getStatusCode().value());
        verify(models, times(1)).resolveGrantedProjectModel("orders", "m1");
    }

    @Test
    void unsignedRequestIsRejectedBeforeAnyResourceLookup() throws Exception {
        var req = request(7L, List.of(model));
        doThrow(new ResponseStatusException(org.springframework.http.HttpStatus.UNAUTHORIZED))
                .when(auth).requireRuntime(eq(req), any());
        assertEquals(401, assertThrows(ResponseStatusException.class, () -> api.check(req)).getStatusCode().value());
        verifyNoInteractions(models);
    }

    private MockHttpServletRequest request(long projectId, List<SdkResourceBinding> pins) throws Exception {
        var http = new MockHttpServletRequest("POST", "/internal/control/sdk-resource-grants/check");
        http.setContent(json.writeValueAsBytes(new SdkResourceBinding.Check(projectId, "orders", pins)));
        return http;
    }
}
