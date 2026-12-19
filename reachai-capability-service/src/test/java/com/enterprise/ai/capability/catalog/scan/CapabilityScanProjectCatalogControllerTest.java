package com.enterprise.ai.capability.catalog.scan;

import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectBlockers;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CapabilityScanProjectCatalogControllerTest {

    @Test
    void readsOptionalBusinessPageUrlFromJson() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var request = mapper.readValue("{\"name\":\"Orders\",\"baseUrl\":\"https://api.example.com\",\"businessPageUrl\":\"https://erp.example.com/\"}",
                CapabilityScanProjectCatalogController.ScanProjectUpsertRequest.class);
        assertEquals("https://erp.example.com/", request.toServiceRequest().businessPageUrl());
        assertNull(request.toServiceRequest().projectBackground());
        var legacy = mapper.readValue("{\"name\":\"Orders\",\"baseUrl\":\"https://api.example.com\"}",
                CapabilityScanProjectCatalogController.ScanProjectUpsertRequest.class);
        assertNull(legacy.toServiceRequest().businessPageUrl());
        assertNull(legacy.toServiceRequest().projectBackground());
    }

    @Test
    void readsOptionalProjectBackgroundFromJsonAndPreservesBlankClearIntent() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var withBackground = mapper.readValue(
                "{\"name\":\"Orders\",\"baseUrl\":\"https://api.example.com\",\"projectBackground\":\"# 订单中心\\n负责销售与履约\"}",
                CapabilityScanProjectCatalogController.ScanProjectUpsertRequest.class);
        assertEquals("# 订单中心\n负责销售与履约", withBackground.toServiceRequest().projectBackground());

        var explicitClear = mapper.readValue(
                "{\"name\":\"Orders\",\"baseUrl\":\"https://api.example.com\",\"projectBackground\":\"\"}",
                CapabilityScanProjectCatalogController.ScanProjectUpsertRequest.class);
        assertEquals("", explicitClear.toServiceRequest().projectBackground());

        var tenArg = new CapabilityScanProjectCatalogController.ScanProjectUpsertRequest(
                "Orders", "orders", "SCAN", "dev", null, "PRIVATE", "https://api.example.com", "", null, null);
        assertNull(tenArg.toServiceRequest().businessPageUrl());
        assertNull(tenArg.toServiceRequest().projectBackground());

        var elevenArg = new CapabilityScanProjectCatalogController.ScanProjectUpsertRequest(
                "Orders", "orders", "SCAN", "dev", null, "PRIVATE", "https://api.example.com", "", null, null,
                "https://erp.example.com/");
        assertEquals("https://erp.example.com/", elevenArg.toServiceRequest().businessPageUrl());
        assertNull(elevenArg.toServiceRequest().projectBackground());
    }

    @Test
    void exposesProjectBackgroundOnlyOnDetailResponsesAndKeepsDescriptionUnchanged() {
        CapabilityScanProjectCatalogService service = mock(CapabilityScanProjectCatalogService.class);
        CapabilityScanProjectCatalogController controller = new CapabilityScanProjectCatalogController(service);
        ScanProjectEntity project = project();
        project.setEnvironment("prod");
        project.setProjectBackground("# 订单系统\n核心交易与库存协同");

        when(service.list(null, null, null, null)).thenReturn(List.of(project));
        when(service.get(7L)).thenReturn(project);
        when(service.hasActiveRegistryCredential("orders")).thenReturn(true);

        CapabilityScanProjectCatalogController.ScanProjectDTO listed =
                controller.list(null, null, null, null).getBody().get(0);
        assertNull(listed.projectBackground(), "bulk list DTO must not leak projectBackground");
        assertEquals("prod environment", listed.description());

        CapabilityScanProjectCatalogController.ScanProjectDTO detail = controller.get(7L).getBody();
        assertEquals("# 订单系统\n核心交易与库存协同", detail.projectBackground());
        assertEquals("prod environment", detail.description());

        var upsert = new CapabilityScanProjectCatalogController.ScanProjectUpsertRequest(
                "Orders", "orders", "SCAN", "prod", null, "PRIVATE",
                "https://api.example.com", "", null, null, null, "# 订单系统\n核心交易与库存协同");
        when(service.create(upsert.toServiceRequest())).thenReturn(project);
        when(service.update(7L, upsert.toServiceRequest())).thenReturn(project);

        assertEquals("# 订单系统\n核心交易与库存协同", controller.create(upsert).getBody().projectBackground());
        assertEquals("prod environment", controller.create(upsert).getBody().description());
        assertEquals("# 订单系统\n核心交易与库存协同", controller.update(7L, upsert).getBody().projectBackground());
        assertEquals("prod environment", controller.update(7L, upsert).getBody().description());
    }

    @Test
    void keepsScanProjectCollectionRouteShapeOnCapabilityService() throws Exception {
        RequestMapping controllerMapping = CapabilityScanProjectCatalogController.class.getAnnotation(RequestMapping.class);
        Method create = CapabilityScanProjectCatalogController.class.getDeclaredMethod(
                "create", CapabilityScanProjectCatalogController.ScanProjectUpsertRequest.class);
        Method list = CapabilityScanProjectCatalogController.class.getDeclaredMethod(
                "list", String.class, String.class, String.class, String.class);
        Method get = CapabilityScanProjectCatalogController.class.getDeclaredMethod("get", Long.class);
        Method update = CapabilityScanProjectCatalogController.class.getDeclaredMethod(
                "update", Long.class, CapabilityScanProjectCatalogController.ScanProjectUpsertRequest.class);
        Method updateRegistryCredential = CapabilityScanProjectCatalogController.class.getDeclaredMethod(
                "updateRegistryCredential", Long.class, CapabilityScanProjectCatalogController.ScanProjectRegistryCredentialSaveRequest.class);
        Method sdkAccessCheck = CapabilityScanProjectCatalogController.class.getDeclaredMethod(
                "sdkAccessCheck", Long.class);
        Method delete = CapabilityScanProjectCatalogController.class.getDeclaredMethod("delete", Long.class);
        Method rescan = CapabilityScanProjectCatalogController.class.getDeclaredMethod("rescan", Long.class);
        Method triggerSdkScan = CapabilityScanProjectCatalogController.class.getDeclaredMethod(
                "triggerSdkScan", Long.class);
        Method operationBlockers = CapabilityScanProjectCatalogController.class.getDeclaredMethod("operationBlockers", Long.class, ScanProjectBlockers.Operation.class);

        assertArrayEquals(new String[] {"/api/scan-projects"}, controllerMapping.value());
        assertArrayEquals(new String[] {}, create.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {}, list.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/{id}"}, get.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/{id}"}, update.getAnnotation(PutMapping.class).value());
        assertArrayEquals(new String[] {"/{id}/registry-credential"}, updateRegistryCredential.getAnnotation(PatchMapping.class).value());
        assertArrayEquals(new String[] {"/{id}/sdk-access-check"}, sdkAccessCheck.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/{id}"}, delete.getAnnotation(DeleteMapping.class).value());
        assertArrayEquals(new String[] {"/{id}/rescan"}, rescan.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/{id}/sdk-sync/scan"},
                triggerSdkScan.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/{id}/operation-blockers"}, operationBlockers.getAnnotation(GetMapping.class).value());
    }

    @Test
    void hasNoIndependentScanAssetMutationOrExecutionRoutes() {
        java.util.Set<String> retiredRoutes = java.util.Set.of(
                "PATCH /{}/scan-settings",
                "POST /{}/sensitive-data/scan",
                "GET /{}/sensitive-data/status",
                "GET /{}/tools",
                "GET /{}/sources",
                "GET /{}/scan-tools/{}",
                "POST /{}/scan-tools/{}/rescan-from-source",
                "POST /{}/tools/reconcile",
                "PUT /{}/scan-tools/{}",
                "PUT /{}/scan-tools/{}/toggle",
                "POST /{}/scan-tools/{}/test",
                "POST /{}/scan-tools/{}/promote-to-tool",
                "POST /{}/scan-tools/{}/unpromote-from-global",
                "POST /{}/scan-tools/{}/push-to-global-tool",
                "POST /{}/scan-tools/promote-by-module");
        for (Method method : CapabilityScanProjectCatalogController.class.getDeclaredMethods()) {
            RequestMapping mapping = org.springframework.core.annotation.AnnotatedElementUtils
                    .findMergedAnnotation(method, RequestMapping.class);
            if (mapping == null) continue;
            for (String path : mapping.value()) {
                String normalized = path.replaceAll("\\{[^/{}]+\\}", "{}");
                for (var verb : mapping.method()) {
                    org.junit.jupiter.api.Assertions.assertFalse(retiredRoutes.contains(verb.name() + " " + normalized),
                            "retired source maintenance route reintroduced by " + method.getName());
                }
                org.junit.jupiter.api.Assertions.assertFalse(mapping.method().length == 0
                                && retiredRoutes.stream().anyMatch(route -> route.endsWith(" " + normalized)),
                        "retired source maintenance route reintroduced without a verb by " + method.getName());
            }
        }
    }

    @Test
    void listsScanProjectDtos() {
        CapabilityScanProjectCatalogService service = mock(CapabilityScanProjectCatalogService.class);
        CapabilityScanProjectCatalogController controller = new CapabilityScanProjectCatalogController(service);
        ScanProjectEntity project = project();
        when(service.list(null, null, null, null)).thenReturn(List.of(project));

        ResponseEntity<List<CapabilityScanProjectCatalogController.ScanProjectDTO>> response =
                controller.list(null, null, null, null);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        CapabilityScanProjectCatalogController.ScanProjectDTO dto = response.getBody().get(0);
        assertEquals(7L, dto.id());
        assertEquals("Orders", dto.name());
        assertEquals("orders", dto.projectCode());
        assertEquals(4, dto.toolCount());
        assertEquals(4, dto.apiCount());
        assertEquals("none", dto.authType());
        assertNull(dto.registryCredentialConfigured());
        verify(service, never()).hasActiveRegistryCredential(anyString());
    }

    @Test
    void forwardsListQueryParamsToService() {
        CapabilityScanProjectCatalogService service = mock(CapabilityScanProjectCatalogService.class);
        CapabilityScanProjectCatalogController controller = new CapabilityScanProjectCatalogController(service);
        ScanProjectEntity project = project();
        project.setSdkRegistrationStatus("PENDING");
        project.setSdkLanguage("php");
        when(service.list("班组", "REGISTERED", "scanned", "PENDING")).thenReturn(List.of(project));

        ResponseEntity<List<CapabilityScanProjectCatalogController.ScanProjectDTO>> response =
                controller.list("班组", "REGISTERED", "scanned", "PENDING");

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(1, response.getBody().size());
        assertEquals("PENDING", response.getBody().get(0).sdkRegistrationStatus());
        assertEquals("php", response.getBody().get(0).sdkLanguage());
        verify(service).list("班组", "REGISTERED", "scanned", "PENDING");
    }

    @Test
    void getsScanProjectDetailById() {
        CapabilityScanProjectCatalogService service = mock(CapabilityScanProjectCatalogService.class);
        CapabilityScanProjectCatalogController controller = new CapabilityScanProjectCatalogController(service);
        ScanProjectEntity project = project();
        when(service.get(7L)).thenReturn(project);
        when(service.hasActiveRegistryCredential("orders")).thenReturn(true);

        ResponseEntity<CapabilityScanProjectCatalogController.ScanProjectDTO> response = controller.get(7L);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(7L, response.getBody().id());
        assertEquals("orders", response.getBody().projectCode());
        assertEquals(Boolean.TRUE, response.getBody().registryCredentialConfigured());
        assertNull(response.getBody().registryAppKey());
        assertNull(response.getBody().registryAppSecret());
        verify(service).get(7L);
        verify(service).hasActiveRegistryCredential("orders");
    }

    @Test
    void triggerSdkScanDelegatesToSdkSyncTriggerService() {
        CapabilityScanProjectCatalogService service = mock(CapabilityScanProjectCatalogService.class);
        CapabilitySdkSyncTriggerService sdkSyncTriggerService = mock(CapabilitySdkSyncTriggerService.class);
        CapabilityScanProjectCatalogController controller =
                new CapabilityScanProjectCatalogController(service, sdkSyncTriggerService);
        CapabilitySdkSyncTriggerService.SdkSyncTriggerResponse delegated =
                new CapabilitySdkSyncTriggerService.SdkSyncTriggerResponse(
                7L,
                "orders",
                "dev-1",
                "https://orders.example.com/reachai/registry/capabilities/sync",
                3,
                Map.of("capabilityCount", 3)
        );
        when(sdkSyncTriggerService.triggerScan(7L)).thenReturn(delegated);

        ResponseEntity<?> response = controller.triggerSdkScan(7L);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(delegated, response.getBody());
        verify(sdkSyncTriggerService).triggerScan(7L);
    }

    @Test
    void triggerSdkScanReturnsActionableDownstreamDiagnostic() {
        CapabilityScanProjectCatalogService service = mock(CapabilityScanProjectCatalogService.class);
        CapabilitySdkSyncTriggerService sdkSyncTriggerService = mock(CapabilitySdkSyncTriggerService.class);
        CapabilityScanProjectCatalogController controller =
                new CapabilityScanProjectCatalogController(service, sdkSyncTriggerService);
        String targetUrl = "https://orders.example.com/reachai/registry/capabilities/sync";
        when(sdkSyncTriggerService.triggerScan(7L)).thenThrow(
                new CapabilitySdkSyncTriggerService.SdkSyncRequestException(
                        "SDK_SYNC_AUTH_REJECTED",
                        targetUrl,
                        "业务系统返回 HTTP 403",
                        null));

        ResponseEntity<?> response = controller.triggerSdkScan(7L);

        assertEquals(HttpStatus.BAD_GATEWAY, response.getStatusCode());
        CapabilityScanProjectCatalogController.SdkSyncErrorResponse body =
                (CapabilityScanProjectCatalogController.SdkSyncErrorResponse) response.getBody();
        assertEquals("SDK_SYNC_AUTH_REJECTED", body.code());
        assertEquals(targetUrl, body.targetUrl());
        assertEquals("业务系统返回 HTTP 403", body.message());
    }

    @Test
    void getReturnsNotFoundWhenProjectMissing() {
        CapabilityScanProjectCatalogService service = mock(CapabilityScanProjectCatalogService.class);
        CapabilityScanProjectCatalogController controller = new CapabilityScanProjectCatalogController(service);
        when(service.get(404L)).thenThrow(new IllegalArgumentException("missing"));

        ResponseEntity<CapabilityScanProjectCatalogController.ScanProjectDTO> response = controller.get(404L);

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
    }

    @Test
    void createDelegatesToService() {
        CapabilityScanProjectCatalogService service = mock(CapabilityScanProjectCatalogService.class);
        CapabilityScanProjectCatalogController controller = new CapabilityScanProjectCatalogController(service);
        ScanProjectEntity project = project();
        CapabilityScanProjectCatalogController.ScanProjectUpsertRequest request =
                new CapabilityScanProjectCatalogController.ScanProjectUpsertRequest(
                        "Orders",
                        null,
                        null,
                        null,
                        null,
                        null,
                        "https://api.example.com",
                        null,
                        null,
                        null
                );
        when(service.create(request.toServiceRequest())).thenReturn(project);

        ResponseEntity<CapabilityScanProjectCatalogController.ScanProjectDTO> response = controller.create(request);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("Orders", response.getBody().name());
        verify(service).create(request.toServiceRequest());
    }

    @Test
    void createReturnsBadRequestWhenValidationFails() {
        CapabilityScanProjectCatalogService service = mock(CapabilityScanProjectCatalogService.class);
        CapabilityScanProjectCatalogController controller = new CapabilityScanProjectCatalogController(service);
        CapabilityScanProjectCatalogController.ScanProjectUpsertRequest request =
                new CapabilityScanProjectCatalogController.ScanProjectUpsertRequest(
                        "",
                        null,
                        null,
                        null,
                        null,
                        null,
                        "https://api.example.com",
                        null,
                        null,
                        null
                );
        when(service.create(request.toServiceRequest())).thenThrow(new IllegalArgumentException("name required"));

        ResponseEntity<CapabilityScanProjectCatalogController.ScanProjectDTO> response = controller.create(request);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
    }

    @Test
    void updateDelegatesToService() {
        CapabilityScanProjectCatalogService service = mock(CapabilityScanProjectCatalogService.class);
        CapabilityScanProjectCatalogController controller = new CapabilityScanProjectCatalogController(service);
        ScanProjectEntity project = project();
        CapabilityScanProjectCatalogController.ScanProjectUpsertRequest request =
                new CapabilityScanProjectCatalogController.ScanProjectUpsertRequest(
                        "Orders",
                        "orders",
                        "REGISTERED",
                        "dev",
                        "jsh",
                        "PRIVATE",
                        "https://api.example.com",
                        "",
                        null,
                        null
                );
        when(service.update(7L, request.toServiceRequest())).thenReturn(project);

        ResponseEntity<CapabilityScanProjectCatalogController.ScanProjectDTO> response = controller.update(7L, request);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("Orders", response.getBody().name());
        verify(service).update(7L, request.toServiceRequest());
    }

    @Test
    void updateRegistryCredentialReturnsUpdatedProject() {
        CapabilityScanProjectCatalogService service = mock(CapabilityScanProjectCatalogService.class);
        CapabilityScanProjectCatalogController controller = new CapabilityScanProjectCatalogController(service);
        ScanProjectEntity project = project();
        CapabilityScanProjectCatalogController.ScanProjectRegistryCredentialSaveRequest request =
                new CapabilityScanProjectCatalogController.ScanProjectRegistryCredentialSaveRequest("app-orders", "secret");
        when(service.updateRegistryCredential(7L, request.toServiceRequest())).thenReturn(project);

        ResponseEntity<CapabilityScanProjectCatalogController.ScanProjectDTO> response =
                controller.updateRegistryCredential(7L, request);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        verify(service).updateRegistryCredential(7L, request.toServiceRequest());
    }

    @Test
    void sdkAccessCheckReturnsReadiness() {
        CapabilityScanProjectCatalogService service = mock(CapabilityScanProjectCatalogService.class);
        CapabilityScanProjectCatalogController controller = new CapabilityScanProjectCatalogController(service);
        CapabilityScanProjectReadinessService.SdkAccessCheckResponse check =
                new CapabilityScanProjectReadinessService.SdkAccessCheckResponse(
                        7L,
                        "orders",
                        "PASS",
                        List.of(new CapabilityScanProjectReadinessService.SdkAccessReadiness(
                                "CODE_READY", "代码接入", "PASS", "项目可读取")),
                        List.of(new CapabilityScanProjectReadinessService.SdkAccessCheckItem(
                                "PROJECT", "项目识别", "PASS", "已读取项目", null)));
        when(service.sdkAccessCheck(7L)).thenReturn(check);

        ResponseEntity<CapabilityScanProjectReadinessService.SdkAccessCheckResponse> response =
                controller.sdkAccessCheck(7L);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("PASS", response.getBody().overallStatus());
        verify(service).sdkAccessCheck(7L);
    }

    @Test
    void deleteDelegatesToService() {
        CapabilityScanProjectCatalogService service = mock(CapabilityScanProjectCatalogService.class);
        CapabilityScanProjectCatalogController controller = new CapabilityScanProjectCatalogController(service);

        ResponseEntity<?> response = controller.delete(7L);

        assertEquals(HttpStatus.NO_CONTENT, response.getStatusCode());
        verify(service).delete(7L);
    }

    @Test
    void deleteReturnsOwnerAssetBlockersForDirectCalls() {
        CapabilityScanProjectCatalogService service = mock(CapabilityScanProjectCatalogService.class);
        var controller = new CapabilityScanProjectCatalogController(service);
        var blockers = new ScanProjectBlockers(true, List.of(), List.of(),
                List.of(new ScanProjectBlockers.AssetRef("BUSINESS_METHOD", 21L, "orders:read", "查询订单")));
        org.mockito.Mockito.doThrow(new CapabilityScanProjectCatalogService.ScanProjectBlockedException(blockers))
                .when(service).delete(7L);
        var response = controller.delete(7L);
        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        assertEquals(blockers, response.getBody());
    }

    @Test
    void rescansProject() {
        CapabilityScanProjectCatalogService service = mock(CapabilityScanProjectCatalogService.class);
        CapabilityScanProjectCatalogController controller = new CapabilityScanProjectCatalogController(service);
        CapabilityScanProjectCatalogService.ScanResult result =
                new CapabilityScanProjectCatalogService.ScanResult(7L, "Orders", 0, List.of());
        when(service.rescan(7L)).thenReturn(result);

        ResponseEntity<?> response = controller.rescan(7L);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        CapabilityScanProjectCatalogController.ScanResultDTO body =
                (CapabilityScanProjectCatalogController.ScanResultDTO) response.getBody();
        assertEquals(0, body.toolCount());
        verify(service).rescan(7L);
    }

    @Test
    void rescanReturnsConflictWhenProjectIsStillReferenced() {
        CapabilityScanProjectCatalogService service = mock(CapabilityScanProjectCatalogService.class);
        CapabilityScanProjectCatalogController controller = new CapabilityScanProjectCatalogController(service);
        ScanProjectBlockers blockers = new ScanProjectBlockers(
                true,
                List.of("orders_create"),
                List.of(), List.of());
        when(service.rescan(7L)).thenThrow(new CapabilityScanProjectCatalogService.ScanProjectBlockedException(blockers));

        ResponseEntity<?> response = controller.rescan(7L);

        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        assertEquals(blockers, response.getBody());
    }

    @Test
    void obsoleteScanDoesNotMarkTheNewerProjectAsFailed() {
        var service = mock(CapabilityScanProjectCatalogService.class);
        var controller = new CapabilityScanProjectCatalogController(service);
        when(service.rescan(7L)).thenThrow(new CapabilityScanProjectCatalogService.ScanResultStaleException("来源已变化"));
        assertEquals(HttpStatus.CONFLICT, controller.rescan(7L).getStatusCode());
        verify(service, never()).markFailed(org.mockito.ArgumentMatchers.any(Long.class), anyString());
    }

    @Test
    void operationBlockersReturnsCatalogBlockers() {
        CapabilityScanProjectCatalogService service = mock(CapabilityScanProjectCatalogService.class);
        CapabilityScanProjectCatalogController controller = new CapabilityScanProjectCatalogController(service);
        ScanProjectBlockers blockers = new ScanProjectBlockers(
                true,
                List.of("orders_create"),
                List.of(new ScanProjectBlockers.AgentRef("agent-1", "Team Assistant")), List.of());
        when(service.operationBlockers(7L, ScanProjectBlockers.Operation.RESCAN)).thenReturn(blockers);

        ResponseEntity<?> response = controller.operationBlockers(7L, ScanProjectBlockers.Operation.RESCAN);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(blockers, response.getBody());
    }

    @Test
    void operationBlockersReturnsNotFoundWhenProjectMissing() {
        CapabilityScanProjectCatalogService service = mock(CapabilityScanProjectCatalogService.class);
        CapabilityScanProjectCatalogController controller = new CapabilityScanProjectCatalogController(service);
        when(service.operationBlockers(404L, ScanProjectBlockers.Operation.RESCAN)).thenThrow(new IllegalArgumentException("missing"));

        ResponseEntity<?> response = controller.operationBlockers(404L, ScanProjectBlockers.Operation.RESCAN);

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
    }

    private ScanProjectEntity project() {
        ScanProjectEntity project = new ScanProjectEntity();
        project.setId(7L);
        project.setName("Orders");
        project.setProjectCode("orders");
        project.setProjectKind("SCAN");
        project.setEnvironment("default");
        project.setVisibility("PRIVATE");
        project.setBaseUrl("https://api.example.com");
        project.setContextPath("");
        project.setToolCount(4);
        project.setStatus("created");
        project.setAuthType(null);
        return project;
    }
}
