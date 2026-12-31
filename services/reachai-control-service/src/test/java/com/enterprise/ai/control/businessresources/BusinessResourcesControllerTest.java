package com.enterprise.ai.control.businessresources;

import com.enterprise.ai.common.capability.ProjectModuleCatalog;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.client.capability.ProjectModuleClient;
import com.enterprise.ai.control.identity.*;
import com.enterprise.ai.control.pageworkbench.application.PageModuleAssignments;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class BusinessResourcesControllerTest {
    private static final String ORDERS = "m_" + "a".repeat(32);
    private static final String SALES = "m_" + "b".repeat(32);
    private static final String PATH = "/api/registry/projects/shop/business-resources";
    private static final String SESSION = PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE;
    private final CapabilityProjectOnboardingClient projects = mock(CapabilityProjectOnboardingClient.class);
    private final ProjectModuleClient client = mock(ProjectModuleClient.class);
    private final PageModuleAssignments pages = mock(PageModuleAssignments.class);
    private final InternalToolReleaseService releases = mock(InternalToolReleaseService.class);
    private final com.enterprise.ai.control.pageworkbench.application.PageCatalogApplicationService pageCatalog =
            mock(com.enterprise.ai.control.pageworkbench.application.PageCatalogApplicationService.class);
    private final com.enterprise.ai.control.pageworkbench.application.PageReviewStatusPort pageReviews =
            mock(com.enterprise.ai.control.pageworkbench.application.PageReviewStatusPort.class);
    private final BusinessResourceDirectory directory = new BusinessResourceDirectory(projects, client, pages,
            new ModuleSuggestions(mock(com.enterprise.ai.control.aicoding.onboarding.OnboardingModuleEvidence.class),
                    new com.fasterxml.jackson.databind.ObjectMapper()), mock(ProjectModuleEpoch.class),
            org.springframework.transaction.support.TransactionOperations.withoutTransaction());
    private final BusinessModuleArchive archive = mock(BusinessModuleArchive.class);
    private final BusinessResourceGovernance governance = new BusinessResourceGovernance(releases, pageCatalog, pageReviews);
    private MockMvc mvc;

    @BeforeEach void setUp() {
        var auth = new PlatformRequestAuthorization(new PlatformAuthorizationService(mock(PlatformUserRoleMapper.class),
                mock(PlatformRoleMapper.class), mock(PlatformRolePermissionMapper.class), mock(PlatformPermissionMapper.class)));
        mvc = MockMvcBuilders.standaloneSetup(new BusinessResourcesController(auth, directory, archive,
                new ModuleSuggestionConfirmation(directory), governance)).build();
        when(projects.getProjectByCode("shop")).thenReturn(Map.of(
                "projectId", 7L, "projectCode", "shop", "name", "商城",
                "projectKind", "REGISTERED", "businessPageUrl", "http://localhost:5173", "openapiDocumentUploaded", false));
        when(client.get(7L)).thenReturn(catalog(7L));
        when(pages.list(7L,"shop")).thenReturn(List.of(new PageModuleAssignments.Page(4,"admin","订单列表","ACTIVE",
                "/order","order.vue","legacy","旧分类",ORDERS,List.of(SALES),2,1)));
    }

    private ProjectModuleCatalog catalog(long id) {
        return new ProjectModuleCatalog(id, List.of(
                new ProjectModuleCatalog.Entry(ORDERS,"订单履约","","ACTIVE",1L),
                new ProjectModuleCatalog.Entry(SALES,"销售","","ACTIVE",1L)),
                List.of(new ProjectModuleCatalog.Resource("HTTP_API",4L,"http-api:shop:list","订单","ACCEPTED",
                        ORDERS,List.of(SALES),1,true,"READ",null,null,null),
                        new ProjectModuleCatalog.Resource("BUSINESS_METHOD",8L,"shop:read","读取订单","ACCEPTED",
                                null,List.of(),0,false,"READ",
                                false,"查询订单摘要","CONTRACT_DRIFT")), List.of());
    }

    @Test void confirmedRemovalsAreAbsentFromDirectoryAndSuggestionsButMissingSourcesRemainReviewable() throws Exception {
        var catalog = catalog(7L);
        var resources = new java.util.ArrayList<>(catalog.resources());
        for (String state : List.of("REMOVED", "ACCEPTED")) {
            resources.add(new ProjectModuleCatalog.Resource("BUSINESS_METHOD", (long) resources.size() + 12,
                    "shop:" + state, state, state, null, List.of(), 0, false, "READ", false, null, "SOURCE_MISSING"));
        }
        when(client.get(7L)).thenReturn(new ProjectModuleCatalog(7L, catalog.modules(), resources, List.of()));
        var result = mvc.perform(get(PATH).requestAttr(SESSION, user("shop", true)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.resources.length()").value(4))
                .andExpect(jsonPath("$.resources[2].qualifiedName").value("shop:ACCEPTED")).andReturn();
        assertFalse(result.getResponse().getContentAsString().contains("REMOVED"));
    }

    private static PlatformAuthenticatedSession user(String code, boolean manage) {
        var user = new PlatformUserEntity(); user.setId(7L); user.setUsername("reviewer");
        var permissions = Stream.of(PlatformPermissions.PLATFORM_READ,PlatformPermissions.PLATFORM_WRITE)
                .limit(manage?2:1).toList();
        return new PlatformAuthenticatedSession(PlatformPrincipal.fromUser(user), "test", LocalDateTime.now().plusHours(1),
                List.of(), permissions, permissions.stream().map(p -> new PlatformPermissionGrant(p,"PROJECT",code)).toList());
    }

    @Test void allRoutesCarryTheProjectPermissionBoundary() throws Exception {
        for (var path : List.of(PATH, PATH+"/modules", PATH+"/modules/m_abc", PATH+"/assignments",
                PATH+"/module-suggestions/confirm")) {
            assertEquals("PLATFORM_SESSION", PlatformConsoleRoutePolicy.credentialDomainFor(path).name());
            var rule = PlatformConsolePermissionPolicy.ruleFor(path).orElseThrow();
            assertEquals("shop", rule.projectCode(path));
            assertFalse(PlatformConsolePermissionPolicy.admits(rule, "PUT", path, user("other",true)));
            assertFalse(PlatformConsolePermissionPolicy.admits(rule, "POST", path, user("shop",false)));
            assertTrue(PlatformConsolePermissionPolicy.admits(rule, "GET", path, user("shop",false)));
        }
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mvc.perform(post(PATH+"/module-suggestions/confirm").requestAttr(SESSION,user("shop",false))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        mvc.perform(get(PATH).requestAttr(SESSION,user("other",true))).andExpect(status().isForbidden());
        verifyNoInteractions(projects,client,pages);
    }

    @Test void onlyAProjectMaintainerCanStartArchiveAndNoRenameIsForwarded() throws Exception {
        String key = "m_" + "a".repeat(32);
        String body = "{\"status\":\"ARCHIVED\",\"expectedRevision\":3}";
        mvc.perform(put(PATH+"/modules/"+key).requestAttr(SESSION,user("shop", false))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        verifyNoInteractions(archive);
        mvc.perform(put(PATH+"/modules/"+key).requestAttr(SESSION,user("shop", true))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
        verify(archive).archive(new BusinessResourceDirectory.Project(7L,"shop","商城",true,"REGISTERED","http://localhost:5173",false), key,3L,7L);
        verify(client,never()).update(any(),any(),any());
    }

    @Test void readOnlyAggregatesTypedResourcesAndProjectMetadata() throws Exception {
        mvc.perform(get(PATH+"?projectId=9").requestAttr(SESSION,user("shop",false))).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control","no-store")).andExpect(jsonPath("$.projectId").value(7))
                .andExpect(jsonPath("$.canManage").value(false))
                .andExpect(jsonPath("$.projectKind").value("REGISTERED"))
                .andExpect(jsonPath("$.businessPageUrl").value("http://localhost:5173"))
                .andExpect(jsonPath("$.resources[0].subjectType").value("HTTP_API"))
                .andExpect(jsonPath("$.resources[0].methodEnabled").doesNotExist())
                .andExpect(jsonPath("$.resources[0].sourceAvailability").doesNotExist())
                .andExpect(jsonPath("$.resources[1].subjectType").value("BUSINESS_METHOD"))
                .andExpect(jsonPath("$.resources[1].methodEnabled").value(false))
                .andExpect(jsonPath("$.resources[1].methodDescription").value("查询订单摘要"))
                .andExpect(jsonPath("$.resources[1].sourceAvailability").value("CONTRACT_DRIFT"))
                .andExpect(jsonPath("$.resources[2].subjectType").value("PAGE"))
                .andExpect(jsonPath("$.resources[2].legacyModuleKey").value("legacy"))
                .andExpect(jsonPath("$.resources[2].methodDescription").doesNotExist())
                .andExpect(jsonPath("$.resources[2].sourceAvailability").doesNotExist());
    }

    @Test void mixedOwnerBatchRefusedBeforeWritesAndPagesUseTheLocalTransaction() throws Exception {
        var actor = user("shop",true);
        String row = """
                {"subjectType":"PAGE","subjectId":4,"primaryModuleKey":"%s","referenceModuleKeys":[],"expectedRevision":2}
                """.formatted(ORDERS);
        mvc.perform(put(PATH+"/assignments").requestAttr(SESSION,actor).contentType(MediaType.APPLICATION_JSON)
                .content("{\"items\":["+row+","+row.replace("PAGE","HTTP_API")+"]}")).andExpect(status().isBadRequest());
        verifyNoInteractions(client,pages);
        mvc.perform(put(PATH+"/assignments").requestAttr(SESSION,actor).contentType(MediaType.APPLICATION_JSON)
                .content("{\"items\":["+row+"]}")).andExpect(status().isOk()).andExpect(jsonPath("$.canManage").value(true));
        verify(pages).assign(eq(7L),eq("shop"),anyList(),eq(java.util.Set.of(ORDERS,SALES)));
        verify(client, never()).assign(anyLong(),any());
    }

    @Test void allManagedProjectsOfferSuggestionsAndConfirmationRequiresFreshEvidence() throws Exception {
        when(pages.list(7L, "shop")).thenReturn(List.of(new PageModuleAssignments.Page(4,"admin","订单列表","ACTIVE",
                "/order","order.vue","order","订单履约",null,List.of(),0,1)));
        mvc.perform(get(PATH).requestAttr(SESSION,user("shop",false)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.moduleSuggestions").doesNotExist());
        mvc.perform(get(PATH).requestAttr(SESSION,user("shop",true)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.moduleSuggestions.groups[0].moduleKey").value(ORDERS))
                .andExpect(jsonPath("$.moduleSuggestions.groups[0].items[0].subjectType").value("PAGE"));
        mvc.perform(post(PATH+"/module-suggestions/confirm").requestAttr(SESSION,user("shop",true))
                .contentType(MediaType.APPLICATION_JSON).content("{\"token\":\"stale\",\"groups\":[]}"))
                .andExpect(status().isConflict());
        verify(client, never()).create(anyLong(),any());
    }

    @Test void browserCanConfirmOneSuggestionAndReplayCannotMutateItAgain() throws Exception {
        var actor = user("shop", true);
        var source = new PageModuleAssignments.Page(4,"admin","订单列表","ACTIVE",
                "/order","order.vue","order","订单履约",null,List.of(),0,1);
        var assigned = new PageModuleAssignments.Page(4,"admin","订单列表","ACTIVE",
                "/order","order.vue","order","订单履约",ORDERS,List.of(),1,1);
        when(pages.list(7L, "shop")).thenReturn(List.of(source));
        var response = mvc.perform(get(PATH).requestAttr(SESSION, actor)).andExpect(status().isOk()).andReturn();
        var token = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getResponse().getContentAsByteArray())
                .at("/moduleSuggestions/token").asText();
        var body = """
                {"token":"%s","groups":[{"name":"订单履约","moduleKey":"%s",
                  "items":[{"subjectType":"PAGE","subjectId":4}]}]}
                """.formatted(token, ORDERS);
        doAnswer(call -> {
            when(pages.list(7L, "shop")).thenReturn(List.of(assigned));
            return null;
        }).when(pages).assign(eq(7L), eq("shop"), anyList(), anySet());
        var path = PATH + "/module-suggestions/confirm";
        mvc.perform(post(path).requestAttr(SESSION, actor).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.moduleSuggestions.groups").isEmpty())
                .andExpect(jsonPath("$.resources[2].primaryModuleKey").value(ORDERS));
        mvc.perform(post(path).requestAttr(SESSION, actor).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict());
        verify(pages).assign(eq(7L), eq("shop"), eq(List.of(new ProjectModuleCatalog.Assignment(
                "PAGE", 4L, ORDERS, List.of(), 0L))), anySet());
        verify(client, never()).create(anyLong(), any());
        verify(client, never()).assign(anyLong(), any());
    }

    @Test void membershipNeverTreatsLegacyGroupsOrSecondaryReferencesAsGrants() {
        when(client.scope(7L)).thenReturn(new ProjectModuleCatalog.Scope(7L, catalog(7L).modules(),
                List.of(new ProjectModuleCatalog.Member("http-api:shop:list", ORDERS))));
        when(pages.primary(7L,"shop")).thenReturn(Map.of("admin",ORDERS));
        var primary = Map.of("project-module:" + ORDERS,"订单履约");
        assertEquals(Map.of("CAPABILITY:http-api:shop:list",primary,"PAGE:admin",primary), directory.groups(7L,"shop"));
        assertThrows(IllegalStateException.class, () -> directory.groups(9L,"shop"));
        when(client.scope(7L)).thenReturn(new ProjectModuleCatalog.Scope(9L,List.of(),List.of()));
        assertThrows(ResponseStatusException.class, () -> directory.groups(7L,"shop"));
    }

    @Test void enrichesCapabilitiesAndPagesWithSupplySideThreeStageReadiness() throws Exception {
        var catalog = new ProjectModuleCatalog(7L, catalog(7L).modules(), List.of(
                new ProjectModuleCatalog.Resource("HTTP_API", 4L, "http-api:shop:list", "订单", "ACCEPTED",
                        ORDERS, List.of(), 1, true, "READ", null, null, null),
                new ProjectModuleCatalog.Resource("BUSINESS_METHOD", 8L, "shop:write", "更新订单", "ACCEPTED",
                        ORDERS, List.of(), 1, true, "WRITE", true, null, "READY"),
                new ProjectModuleCatalog.Resource("BUSINESS_METHOD", 9L, "shop:drift", "过期方法", "ACCEPTED",
                        ORDERS, List.of(), 1, true, "READ", true, null, "CONTRACT_DRIFT"),
                new ProjectModuleCatalog.Resource("BUSINESS_METHOD", 10L, "shop:drop", "彻底删除", "ACCEPTED",
                        ORDERS, List.of(), 1, true, "IRREVERSIBLE", true, null, "READY")), List.of());
        when(client.get(7L)).thenReturn(catalog);
        when(releases.get("shop")).thenReturn(new InternalToolReleaseService.View(7L, "shop", 3, true, true, true,
                List.of(new InternalToolReleaseService.Operation("HTTP_API", "http-api:shop:list", "订单", "READ",
                        "a".repeat(64), true, null)), true, List.of(), List.of()));
        var action = new com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.ActionView(
                11L, 4L, 7L, "shop", "admin", "read", "读取", null, "PAGE_ACTION", "READ", false, null,
                null, null, null, List.of(), null, "SDK", "ACTIVE", null, null, null);
        var pageView = new com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.PageView(
                4L, 7L, "shop", "admin", "legacy", "旧分类", "订单列表", null, "/order", null, "order.vue",
                "SDK", "ACTIVE", null, null, List.of(), List.of(action));
        when(pageCatalog.listPages("shop", false)).thenReturn(List.of(pageView));
        when(pageReviews.withReviewStatuses("shop", List.of(pageView))).thenReturn(List.of(
                new com.enterprise.ai.control.pageworkbench.application.PageReviewStatusPort.ReviewedPage(
                        pageView,
                        Map.of(11L, com.enterprise.ai.control.pageworkbench.application.PageReviewStatusPort.Status.APPROVED),
                        Map.of())));

        mvc.perform(get(PATH).requestAttr(SESSION, user("shop", false))).andExpect(status().isOk())
                .andExpect(jsonPath("$.release.enabled").value(true))
                .andExpect(jsonPath("$.release.pagesEnabled").value(true))
                .andExpect(jsonPath("$.resources[0].stage").value("OPEN"))
                .andExpect(jsonPath("$.resources[0].stageLabel").value("已开放"))
                .andExpect(jsonPath("$.resources[1].stage").value("CLOSED"))
                .andExpect(jsonPath("$.resources[1].stageLabel").value("未开放"))
                .andExpect(jsonPath("$.resources[2].stage").value("PENDING"))
                .andExpect(jsonPath("$.resources[2].stageLabel").value("契约已变化"))
                .andExpect(jsonPath("$.resources[3].stage").value("RESTRICTED"))
                .andExpect(jsonPath("$.resources[3].stageLabel").value("不可开放"))
                .andExpect(jsonPath("$.resources[4].stage").value("OPEN"))
                .andExpect(jsonPath("$.resources[4].stageLabel").value("已开放"));
    }
}
