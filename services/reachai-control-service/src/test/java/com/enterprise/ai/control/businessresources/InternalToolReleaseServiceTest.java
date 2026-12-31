package com.enterprise.ai.control.businessresources;

import com.enterprise.ai.control.runtime.BusinessApplicationDirectory;
import com.enterprise.ai.common.capability.HttpApiConsoleContracts;
import com.enterprise.ai.common.capability.InternalToolContracts;
import com.enterprise.ai.control.mcp.application.employee.AssistantCapabilityService;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.Access;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Release;
import com.enterprise.ai.control.businessresources.InternalToolReleaseService.Change;
import com.enterprise.ai.control.businessresources.InternalToolReleaseService.Selection;
import com.enterprise.ai.control.client.capability.CapabilityProxyClient;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Application;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.WritePolicy;
import com.enterprise.ai.control.identity.*;
import com.enterprise.ai.control.mcp.infrastructure.runtime.CapabilityItemContractResolver;
import com.enterprise.ai.control.mcp.infrastructure.runtime.HttpApiItemContractResolver;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InternalToolReleaseServiceTest {
    private InternalToolReleaseService.WriteGrant grant(String digest) throws Exception {
        var tool = new CapabilityItemContractResolver(upstream, json).resolve(METHOD.sourceRef(), 7L, "shop");
        var version = com.enterprise.ai.common.internalauth.InternalServiceHmac.bodySha256Hex(json.writeValueAsBytes(tool));
        return new InternalToolReleaseService.WriteGrant("bot", "51", METHOD.sourceKind(), METHOD.sourceRef(),
                tool.name(), version, digest, WritePolicy.CONFIRM, java.util.Set.of("PROJECT_EMBED"), null);
    }

    private void seedPublishedGrant(String projectCode, long projectId, int revision,
                                    InternalToolReleaseService.WriteGrant grant) throws Exception {
        var snapshot = Map.of("pagesEnabled", false, "operations", List.of(), "grants", List.of(),
                "ownerPins", Map.of(), "sharedPins", Map.of(),
                "writeGrants", List.of(Map.of("grant", grant, "revision", revision)));
        db.update("""
                insert into control_internal_tool_release
                (project_code,project_id,revision,enabled,operations_json,updated_by,updated_at)
                values (?,?,?,1,?,12,current_timestamp)
                """, projectCode, projectId, revision, json.writeValueAsString(snapshot));
    }

    @Test void missingCandidateDigestCannotAuthorizeAnOperationEvenWhenStored() throws Exception {
        method(7L,"WRITE","a");
        when(applications.choices(actor)).thenReturn(List.of(new BusinessApplicationDirectory.Choice("AGENT","bot","订单助手")));
        var legacy = grant(null);
        assertThrows(ResponseStatusException.class, () -> service.preview(actor,"shop",
                new InternalToolReleaseService.WriteSelection("bot","CAPABILITY",METHOD.sourceRef(),null,null,null, null)));
        assertThrows(ResponseStatusException.class, () -> service.replace(actor,"shop",
                new Change(0,true,false,List.of(),false,List.of(),List.of(legacy), null)));
        seedPublishedGrant("shop", 7L, 1, legacy);
        var channels = java.util.Set.of("PERSONAL");
        for (var policy : WritePolicy.values()) {
            var request = new InternalToolReleaseService.WriteSelection("bot","CAPABILITY",METHOD.sourceRef(),null,policy,channels, null);
            assertThrows(ResponseStatusException.class,() -> service.preview(actor,"shop",request));
            var forged = new InternalToolReleaseService.WriteGrant("bot","51","CAPABILITY",METHOD.sourceRef(),
                    legacy.name(),legacy.version(),null,policy,channels, null);
            assertThrows(ResponseStatusException.class,() -> service.replace(actor,"shop",
                    new Change(1,true,false,List.of(),false,List.of(),List.of(forged), null)));
        }
        assertTrue(service.get("shop").writeGrants().isEmpty());
        assertTrue(service.writes("bot", "51", "shop").isEmpty());
        assertTrue(service.selectedWrite("bot","51","shop",METHOD.sourceKind(),METHOD.sourceRef()).isEmpty());
        assertThrows(ResponseStatusException.class, () -> service.replace(actor,"shop",
                new Change(1,true,true,List.of(),true,List.of(),List.of(legacy), null)));
        service.replace(actor,"shop",new Change(1,true,true,List.of(),true,List.of(),List.of(), null));
        assertFalse(db.queryForObject("select operations_json from control_internal_tool_release",
                String.class).contains("bot"));
    }

    @Test void pendingCandidateCanCoexistWithActiveGrantButCannotSurviveDrift() throws Exception {
        method(7L, "WRITE", "a");
        when(applications.choices(actor)).thenReturn(List.of(new BusinessApplicationDirectory.Choice("AGENT", "bot", "订单助手")));
        var active = grant("b".repeat(64));
        when(applications.writeGrantVersion("bot","51")).thenReturn(active.candidateDigest());
        when(applications.declaresWrite("bot","51","shop","CAPABILITY",METHOD.sourceRef())).thenReturn(true);
        seedPublishedGrant("shop", 7L, 1, active);
        var candidate = new InternalToolReleaseService.WriteSelection("bot","CAPABILITY",METHOD.sourceRef(),
                "52",WritePolicy.CONFIRM,java.util.Set.of("PROJECT_EMBED"), null);
        when(applications.writeGrantVersion("bot", "52")).thenReturn("c".repeat(64));
        when(applications.requireRecipient(new Application("AGENT","bot"))).thenAnswer(i -> Map.of(
                "projectId",12,"projectCode","erp","activeConfigVersionId",51));
        assertThrows(ResponseStatusException.class, () -> service.preview(actor,"shop",candidate));
        when(applications.declaresWrite("bot","52","shop","CAPABILITY",METHOD.sourceRef())).thenReturn(true);
        var grant = service.preview(actor,"shop",candidate);
        var writes = List.of(active,grant);
        service.replace(actor,"shop",new Change(1,true,false,List.of(),false,List.of(),writes, null));
        var allowed = service.writes("bot","52","shop").get(0);
        assertTrue(allowed.permits("PROJECT_EMBED"));
        assertFalse(allowed.permits("PERSONAL"));
        assertEquals(WritePolicy.CONFIRM,allowed.policy());
        assertThrows(ResponseStatusException.class, () -> service.preview(actor,"shop",
                new InternalToolReleaseService.WriteSelection("bot","CAPABILITY",METHOD.sourceRef(),
                        "52",WritePolicy.CONFIRM,java.util.Set.of("PERSONAL"), null)));
        when(applications.requireRecipient(new Application("AGENT","bot"))).thenAnswer(i -> Map.of(
                "projectId",12,"projectCode","erp","activeConfigVersionId",52));
        var direct = service.preview(actor,"shop",new InternalToolReleaseService.WriteSelection("bot","CAPABILITY",
                METHOD.sourceRef(),"52",WritePolicy.DIRECT,java.util.Set.of("PROJECT_EMBED"), null));
        assertThrows(ResponseStatusException.class, () -> service.replace(actor,"shop",
                new Change(2,true,false,List.of(),false,List.of(),List.of(direct), null)));
        when(applications.writeGrantVersion("bot", "52")).thenReturn("d".repeat(64));
        assertTrue(service.writes("bot","52","shop").isEmpty());
        assertEquals(1, service.writes("bot","51","shop").size());
        assertThrows(ResponseStatusException.class, () -> service.replace(actor,"shop",new Change(2,true,false,List.of(),false,List.of(),writes, null)));
    }
    private static final Selection METHOD = new Selection("CAPABILITY", "shop:saveOrder");
    private static final String HTTP_REF = "http-api:shop:default:" + "b".repeat(64);
    private static final Selection API = new Selection("HTTP_API", HTTP_REF);
    private final ObjectMapper json = new ObjectMapper();
    private final BusinessResourceDirectory projects = mock(BusinessResourceDirectory.class);
    private final CapabilityProxyClient upstream = mock(CapabilityProxyClient.class);
    private final PlatformAuthAuditService audit = mock(PlatformAuthAuditService.class);
    private final PlatformAuthenticatedSession actor = new PlatformAuthenticatedSession(
            new PlatformPrincipal(12L, "provider", "提供方"), "pls_12", null, List.of(), List.of(), List.of());
    private final BusinessApplicationDirectory applications = mock(BusinessApplicationDirectory.class);
    private InternalToolReleaseService service;
    private JdbcTemplate db;

    @BeforeEach void setUp() {
        db = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:internal_tools_" + UUID.randomUUID()
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
        db.execute("""
                create table control_internal_tool_release(
                    project_code varchar(96) primary key, project_id bigint unique not null, revision int not null,
                    enabled tinyint not null, operations_json longtext not null, updated_by bigint not null,
                    updated_at datetime not null)
                """);
        when(projects.project(eq("shop"), anyBoolean())).thenReturn(
                new BusinessResourceDirectory.Project(7L, "shop", "商城", true, "REGISTERED", null, false));
        service = new InternalToolReleaseService(db, json, projects, new CapabilityItemContractResolver(upstream, json),
                new HttpApiItemContractResolver(upstream, json), audit, applications, upstream);
    }

    @Test void reviewedRemovalDropsScopedGrantsAndDefaultsWithoutRegrantingOrBreakingUnrelatedPins() throws Exception {
        db.execute("create table control_mcp_publication_item(id bigint primary key,source_kind varchar(16),source_ref varchar(192))");
        db.execute("""
                insert into control_mcp_publication_item values
                (1,'CAPABILITY','shop:retired'), (2,'WORKFLOW','shop:retired'), (3,'CAPABILITY','other:retired')
                """);
        db.execute("create table control_tool_acl(id bigint primary key, project_id bigint, project_code varchar(64),"
                + " target_kind varchar(16), permission varchar(16), target_name varchar(96))");
        db.execute("""
                insert into control_tool_acl values
                (1,7,'shop','TOOL','ALLOW','shop:retired'),(2,7,null,'TOOL','ALLOW','shop_retired'),
                (3,8,'other','TOOL','ALLOW','shop:retired'),(4,7,'shop','TOOL','DENY','shop:retired'),
                (5,null,null,'TOOL','ALLOW','shop:retired'),(6,7,'shop','TOOL','ALLOW','*')
                """);
        db.execute("create table control_personal_input_default(project_code varchar(64), source_kind varchar(32), source_ref varchar(96))");
        db.execute("""
                insert into control_personal_input_default values ('shop','CAPABILITY','shop:retired'),
                ('shop','CAPABILITY','shop:live'),('other','CAPABILITY','shop:retired'),('shop','HTTP_API','shop:retired')
                """);
        var operations = List.of(new InternalToolReleaseService.Operation("CAPABILITY","shop:retired","gone","READ","v",true, null),
                new InternalToolReleaseService.Operation("CAPABILITY","shop:live","live","READ","v",true, null));
        var pins = Map.of("CAPABILITY:shop:retired", 2, "CAPABILITY:shop:live", 1);
        var snapshot = Map.of("pagesEnabled", false, "operations", operations, "projectRevision", 3,
                "ownerPins", pins, "sharedPins", pins, "writeGrants", List.of(),
                "grants", List.of(Map.of("application", new Application("AGENT","bot"), "revision", 3, "since", 1)));
        db.update("insert into control_internal_tool_release values ('shop',7,3,1,?,12,current_timestamp)", json.writeValueAsString(snapshot));
        var guard = new com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.ConditionRead(
                "shop","CAPABILITY","shop:retired", Map.of(), "gap", List.of(), "v");
        var grant = new InternalToolReleaseService.WriteGrant("bot","51","CAPABILITY","other:edit","edit","v",
                "d".repeat(64), WritePolicy.CONFIRM, java.util.Set.of("PROJECT_EMBED"),
                new com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.WriteCondition("value", guard, null));
        seedPublishedGrant("other", 8L, 3, grant);
        var cleanup = new BusinessMethodRevocation(projects, service, db);
        cleanup.revoke(actor, "shop", "shop:retired", "shop_retired");
        cleanup.revoke(actor, "shop", "shop:retired", "shop_retired");
        assertEquals(List.of(3L,4L,5L,6L), db.queryForList("select id from control_tool_acl order by id",Long.class));
        assertEquals(List.of(2L,3L), db.queryForList("select id from control_mcp_publication_item order by id",Long.class));
        assertEquals(3,db.queryForObject("select count(*) from control_personal_input_default",Integer.class));
        assertEquals(List.of(4,4),db.queryForList("select revision from control_internal_tool_release",Integer.class));
        var saved = db.queryForObject("select operations_json from control_internal_tool_release where project_id=7",String.class);
        assertFalse(saved.contains("retired"));
        var retained = json.readTree(saved);
        assertEquals(4, retained.path("projectRevision").asInt());
        assertEquals(1, retained.at("/ownerPins/CAPABILITY:shop:live").asInt());
        assertEquals(1, retained.at("/sharedPins/CAPABILITY:shop:live").asInt());
        assertEquals(1, retained.at("/grants/0/since").asInt());
        assertEquals(4, retained.at("/grants/0/revision").asInt());
        var other = db.queryForObject("select operations_json from control_internal_tool_release where project_id=8",String.class);
        assertFalse(other.contains("other:edit"));
        var revoked = json.readTree(other);
        assertFalse(revoked.hasNonNull("projectRevision"));
        assertEquals(json.createArrayNode(), revoked.get("grants"));
        assertEquals(json.createArrayNode(), revoked.get("writeGrants"));
        assertEquals(json.createObjectNode(), revoked.get("ownerPins"));
        assertEquals(json.createObjectNode(), revoked.get("sharedPins"));
        assertEquals(0,db.queryForObject("select enabled from control_internal_tool_release where project_id=8", Integer.class));
    }

    @Test void writeGrantRetainsTheReadPinAndBecomesUnavailableWhenItsSourceChanges() {
        method(7L,"WRITE","a");
        var conditions = mock(com.enterprise.ai.control.runtime.BusinessWriteConditions.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"conditions",conditions);
        var read = new com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.ConditionRead(
                "wms","CAPABILITY","stock",Map.of(),"gap",List.of("revision"),"f".repeat(64));
        var condition = new com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.WriteCondition(
                "quantity",read,null);
        when(applications.choices(actor)).thenReturn(List.of(new BusinessApplicationDirectory.Choice("AGENT","bot","采购")));
        when(applications.requireRecipient(new Application("AGENT","bot"))).thenAnswer(i -> Map.of("activeConfigVersionId",51));
        when(applications.writeGrantVersion("bot","52")).thenReturn("c".repeat(64));
        when(applications.declaresWrite("bot","52","shop","CAPABILITY",METHOD.sourceRef())).thenReturn(true);
        when(conditions.pin(eq("bot"),eq("52"),any(),eq(condition))).thenReturn(condition);
        var selection = new InternalToolReleaseService.WriteSelection("bot","CAPABILITY",METHOD.sourceRef(),"52",
                WritePolicy.APPROVAL,java.util.Set.of("PERSONAL"),condition);
        var grant = service.preview(actor,"shop",selection);
        service.replace(actor,"shop",new Change(0,true,false,List.of(),false,List.of(),List.of(grant), null));
        assertEquals(condition,service.writes("bot","52","shop").get(0).condition());
        when(conditions.pin(eq("bot"),eq("52"),any(),eq(condition)))
                .thenThrow(new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT));
        assertTrue(service.writes("bot","52","shop").isEmpty());
    }

    @Test void optionalInputDeclarationRequiresNewProjectGrantAndKeepsThePinnedVersion() {
        method(7L, "READ", "a");
        var app = new Application("AGENT", "bot");
        when(applications.choices(actor)).thenReturn(List.of(new BusinessApplicationDirectory.Choice("AGENT","bot","助手")));
        var change = new Change(0,true,false,List.of(METHOD),true,List.of(app), List.of(), null);
        service.replace(actor,"shop",reviewed(change));
        var first = service.active("shop").orElseThrow();
        var independent = service.active(app,"shop").orElseThrow();
        assertNull(first.tools().get(0).inputDefaults());
        var catalog = mock(com.enterprise.ai.control.capability.InputDefaultCatalog.class);
        var field = new com.enterprise.ai.common.capability.InputDefaultPolicy.Field("period","周期",
                List.of("DAY","MONTH"),true,true);
        var policy = new com.enterprise.ai.common.capability.InputDefaultPolicy("shop",METHOD.sourceKind(),
                METHOD.sourceRef(),"project",first.tools().get(0).capabilityContractHash(),"c".repeat(64),1L,List.of(field));
        var edit = new Change(1,true,false,List.of(METHOD),true,List.of(app), List.of(), null);
        var beforeDefaults = reviewed(edit);
        service.setInputDefaults(catalog);
        when(catalog.fetch("shop",METHOD.sourceKind(),METHOD.sourceRef(),null)).thenReturn(policy);
        assertNull(service.active("shop").orElseThrow().tools().get(0).inputDefaults());
        assertConflict(beforeDefaults);
        service.replace(actor,"shop",reviewed(edit));
        var second = service.active("shop").orElseThrow();
        assertNotEquals(first.revision(),second.revision());
        assertEquals(policy,second.tools().get(0).inputDefaults());
        assertEquals(independent,service.active(app,"shop").orElseThrow());
    }

    @Test void agentWriteIsSeparateFromBothReadAndProjectGrantsAndBoundToBothVersions() {
        method(7L, "WRITE", "a");
        var app = new Application("AGENT", "bot");
        var selected = new InternalToolReleaseService.WriteSelection("bot", "CAPABILITY", METHOD.sourceRef(), "51",
                WritePolicy.CONFIRM_APPROVAL_RESUME, java.util.Set.of("PERSONAL"), null);
        assertThrows(ResponseStatusException.class, () -> service.preview(actor, "shop", selected));
        when(applications.choices(actor)).thenReturn(List.of(new BusinessApplicationDirectory.Choice("AGENT", "bot", "订单助手")));
        when(applications.requireRecipient(app)).thenAnswer(i -> Map.of("activeConfigVersionId",50));
        when(applications.declaresWrite("bot","51","shop","CAPABILITY",METHOD.sourceRef())).thenReturn(true);
        when(applications.writeGrantVersion("bot","51")).thenReturn("a".repeat(64));
        var grant = service.preview(actor, "shop", selected);
        assertEquals("51", grant.agentVersion());
        var command = new Change(0, true, false, List.of(), false, List.of(), List.of(grant), null);
        var saved = service.replace(actor, "shop", command);
        assertEquals(List.of(grant), saved.writeGrants());
        assertTrue(service.active(app, "shop").isEmpty());
        assertTrue(service.active("shop").isEmpty());
        assertTrue(service.sources(app).isEmpty());
        assertTrue(service.writes("bot", "52", "shop").isEmpty());
        assertTrue(service.writes("other", "51", "shop").isEmpty());
        assertEquals(1, service.writes("bot", "51", null).get(0).revision());
        assertTrue(service.selectedWrite("bot", "51", "shop", "CAPABILITY", METHOD.sourceRef()).isPresent());
        assertTrue(service.selectedWrite("bot", "51", "shop", "HTTP_API", METHOD.sourceRef()).isEmpty());
        when(applications.writeGrantVersion("bot","51")).thenReturn("b".repeat(64));
        var stale = new Change(1, true, false, List.of(), false, List.of(), List.of(grant), null);
        assertThrows(ResponseStatusException.class, () -> service.replace(actor, "shop", stale));
        when(applications.writeGrantVersion("bot","51")).thenReturn("a".repeat(64));
        method(7L, "WRITE", "c");
        assertTrue(service.writes("bot", "51", "shop").isEmpty());
        assertThrows(ResponseStatusException.class, () -> service.replace(actor, "shop", stale));
        method(7L, "WRITE", "a");
        service.replace(actor, "shop", new Change(1, true, true, List.of(), true, List.of(), List.of(), null));
        assertTrue(service.writes("bot", "51", "shop").isEmpty());
        service.replace(actor, "shop", new Change(2, true, false, List.of(), false, List.of(), List.of(grant), null));
        assertEquals(3, service.writes("bot", "51", "shop").get(0).revision());
        var disabled = service.replace(actor, "shop", new Change(3, false, false, List.of(), false, List.of(), List.of(), null));
        assertTrue(disabled.writeGrants().isEmpty());
        assertTrue(service.get("shop").writeGrants().isEmpty());
        assertTrue(service.writes("bot", "51", "shop").isEmpty());
        method(7L, "READ", "a");
        assertThrows(ResponseStatusException.class, () -> service.preview(actor, "shop", selected));
    }

    private Change reviewed(Change change) {
        return confirmed(change, service.review(actor, "shop", change).reviewDigest());
    }

    private Change confirmed(Change change, String digest) {
        return new Change(change.revision(), change.enabled(), change.pagesEnabled(), change.operations(),
                change.allowProject(), change.applications(), change.writeGrants(), digest);
    }

    private void assertConflict(Change change) {
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> service.replace(actor, "shop", change)).getStatusCode().value());
    }

    @Test void changingOnlyPagesCannotAuthorizeAnUnreviewedWriteOrUpgradeTheContract() {
        method(7L, "READ", "a");
        var initial = new Change(0, true, false, List.of(METHOD), true, List.of(), List.of(), null);
        assertConflict(initial);
        var saved = service.replace(actor, "shop", reviewed(initial));
        clearInvocations(audit);
        var pageOnlyEdit = new Change(1, true, true, List.of(METHOD), true, List.of(), List.of(), null);
        var confirmation = reviewed(pageOnlyEdit);
        method(7L, "WRITE", "b");
        assertConflict(confirmation);
        assertTrue(service.active("shop").orElseThrow().tools().isEmpty());
        var unchanged = service.get("shop");
        assertEquals(1, unchanged.revision());
        assertFalse(unchanged.pagesEnabled());
        assertFalse(unchanged.operations().get(0).available());
        assertEquals(saved.operations().get(0).version(), unchanged.operations().get(0).version());
        assertEquals("READ", unchanged.operations().get(0).riskLevel());
        verifyNoInteractions(audit);
        var after = service.review(actor, "shop", pageOnlyEdit);
        assertEquals("WRITE", after.operations().get(0).riskLevel());
        assertNotEquals(confirmation.reviewDigest(), after.reviewDigest());
        assertEquals(after.operations(), service.replace(actor, "shop", confirmed(pageOnlyEdit, after.reviewDigest())).operations());
    }

    @Test void previewRequiresWriteAccessAndPinsReadOnlyOperationsRecipientsAndActor() throws Exception {
        var request = new MockHttpServletRequest();
        var auth = mock(PlatformRequestAuthorization.class);
        var endpoint = new InternalToolReleaseController(auth, service, applications);
        when(auth.requireResourcePermission(request, PlatformPermissions.PLATFORM_WRITE, "PROJECT", null, "shop"))
                .thenReturn(actor);
        method(7L, "READ", "a");
        var agent = new Application("AGENT","bot");
        var flow = new Application("WORKFLOW","bot");
        when(applications.choices(any())).thenReturn(List.of(
                new BusinessApplicationDirectory.Choice("AGENT","bot","助手"),
                new BusinessApplicationDirectory.Choice("WORKFLOW","bot","流程")));
        var initial = new Change(0, true, false, List.of(METHOD), false, List.of(agent), List.of(), null);
        var preview = endpoint.review("shop", initial, request);
        verify(auth).requireResourcePermission(request, PlatformPermissions.PLATFORM_WRITE, "PROJECT", null, "shop");
        assertEquals("no-store", preview.getHeaders().getCacheControl());
        var digest = preview.getBody().reviewDigest();
        assertTrue(digest.matches("[a-f0-9]{64}"));
        assertEquals(0, service.get("shop").revision());
        assertConflict(confirmed(initial,"0".repeat(64)));
        assertConflict(confirmed(new Change(0,true,false,List.of(METHOD),false,List.of(flow), List.of(), null),digest));
        assertConflict(confirmed(new Change(0,true,true,List.of(METHOD),true,List.of(agent), List.of(), null),digest));
        var another = new PlatformAuthenticatedSession(new PlatformPrincipal(15L,"other","同事"),
                "pls_15",null,List.of(),List.of(),List.of());
        var wire = json.readValue(json.writeValueAsBytes(confirmed(initial,digest)), Change.class);
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> service.replace(another,"shop",wire)).getStatusCode().value());
        method(7L, "READ", "b");
        assertConflict(wire);
        assertTrue(service.active(agent, "shop").isEmpty());
        verifyNoInteractions(audit);
        var current = reviewed(initial);
        var first = endpoint.replace("shop", current, request);
        assertEquals(1, first.revision());
        assertEquals("READ", first.operations().get(0).riskLevel());
        assertConflict(current);
    }

    @Test void authorizationIsOptInRevisionedAndBoundToTheSource() throws Exception {
        assertTrue(service.active("shop").isEmpty());
        assertEquals(0, service.get("shop").revision());
        method(7L, "WRITE", "a");
        http(HTTP_REF, 7L);
        var change = reviewed(new Change(0, true, false, List.of(METHOD, API), true, List.of(), List.of(), null));
        var saved = service.replace(actor, "shop", change);
        assertEquals(1, saved.revision());
        assertFalse(saved.pagesEnabled());
        assertTrue(saved.writeApprovalRequired());
        assertEquals("WRITE", saved.operations().get(0).riskLevel());
        assertEquals("READ", saved.operations().get(1).riskLevel());
        assertTrue(saved.operations().get(0).version().matches("[a-f0-9]{64}"));
        assertEquals(saved, service.get("shop"));
        assertEquals(2, service.active("shop").orElseThrow().tools().size());
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> service.replace(actor, "shop", change)).getStatusCode().value());
        method(7L, "WRITE", "c");
        assertFalse(service.get("shop").operations().get(0).available());
        assertEquals(List.of(HTTP_REF), service.active("shop").orElseThrow().tools().stream()
                .map(tool -> tool.sourceRef()).toList());
        verify(audit).record(eq(actor), eq("INTERNAL_TOOL_RELEASE"), eq("PROJECT"), eq("shop"), any());
        clearInvocations(upstream);
        var disabled = service.replace(actor, "shop", new Change(1, false, false, List.of(), true, List.of(), List.of(), null));
        assertFalse(disabled.enabled());
        assertEquals(2, disabled.revision());
        assertTrue(service.active("shop").isEmpty());
        verifyNoInteractions(upstream);
    }

    @Test void projectAndIndependentGrantsAreExplicitAndRevocationLeavesOtherApplicationsPinned() throws Exception {
        http(HTTP_REF, 7L);
        method(7L, "WRITE", "a");
        var agent = new Application("AGENT", "bot");
        var flow = new Application("WORKFLOW", "bot");
        var both = List.of(agent, flow);
        when(applications.choices(actor)).thenReturn(List.of(new BusinessApplicationDirectory.Choice("AGENT", "bot", "助手"),
                new BusinessApplicationDirectory.Choice("WORKFLOW", "bot", "流程")));
        assertThrows(ResponseStatusException.class, () -> service.replace(actor, "shop",
                new Change(0, true, false, List.of(API, METHOD), false, both, List.of(), null)));
        assertThrows(ResponseStatusException.class, () -> service.replace(actor, "shop",
                new Change(0, true, true, List.of(API), false, both, List.of(), null)));
        service.replace(actor, "shop", reviewed(new Change(0, true, false, List.of(API), false, both, List.of(), null)));
        assertTrue(service.active("shop").isEmpty());
        assertEquals(1, service.active(agent, "shop").orElseThrow().revision());
        assertEquals(1, service.active(flow, "shop").orElseThrow().revision());
        assertEquals(1, service.sources(agent).size());
        service.replace(actor, "shop", reviewed(new Change(1, true, false, List.of(API), false, List.of(flow), List.of(), null)));
        assertTrue(service.active(agent, "shop").isEmpty());
        assertTrue(service.sources(agent).isEmpty());
        assertEquals(1, service.active(flow, "shop").orElseThrow().revision());
        service.replace(actor, "shop", reviewed(new Change(2, true, true, List.of(API, METHOD), true, both, List.of(), null)));
        assertTrue(service.active("shop").orElseThrow().pagesEnabled());
        assertEquals(2, service.active("shop").orElseThrow().tools().size());
        var independent = service.active(agent, "shop").orElseThrow();
        assertEquals(3, independent.revision());
        assertFalse(independent.pagesEnabled());
        assertEquals(1, independent.tools().size());
        assertEquals("READ", independent.tools().get(0).riskLevel());
    }

    @Test void doesNotAcceptOtherProjectsMarketApisOrUnsupportedOperations() throws Exception {
        method(8L, "READ", "a");
        reject(METHOD);
        method(7L, "IRREVERSIBLE", "a");
        reject(METHOD);
        http(HTTP_REF, 8L);
        reject(API);
        var external = new Selection("HTTP_API", "http-api:shop:default:market:" + "a".repeat(64));
        http(external.sourceRef(), 7L);
        reject(external);
        reject(new Selection("WORKFLOW", "wf_1"));
        assertTrue(service.active("shop").isEmpty());
        verifyNoInteractions(audit);
    }

    @Test void pageAccessRequiresSeparateProjectAuthorizationAndRemainsBoundToTheProjectId() {
        var request = new MockHttpServletRequest();
        var auth = mock(PlatformRequestAuthorization.class);
        when(auth.requireResourcePermission(request, PlatformPermissions.PLATFORM_WRITE, "PROJECT", null, "shop"))
                .thenReturn(actor);
        var controller = new InternalToolReleaseController(auth, service, applications);
        assertFalse(controller.get("shop", request).getBody().enabled());
        verify(auth).requireResourcePermission(request, PlatformPermissions.PLATFORM_READ, "PROJECT", null, "shop");
        controller.replace("shop", new Change(0, true, true, List.of(), true, List.of(), List.of(), null), request);
        assertTrue(service.active("shop").orElseThrow().pagesEnabled());
        when(projects.project("shop", false)).thenReturn(new BusinessResourceDirectory.Project(8L, "shop", "其他", false, "REGISTERED", null, false));
        assertEquals(409, assertThrows(ResponseStatusException.class, () -> service.active("shop")).getStatusCode().value());
        verifyNoInteractions(upstream);
    }

    @Test void twoThousandOperationsAreReviewedAndLoadedInBatchesButCallsRecheckOnlyTheirOwnSource() {
        var operations = java.util.stream.IntStream.range(0, 2000)
                .mapToObj(i -> new Selection("CAPABILITY", "shop:query" + i)).toList();
        var omitted = new java.util.HashSet<String>();
        when(upstream.internalToolContracts(any())).thenAnswer(i -> {
            InternalToolContracts.Request request = i.getArgument(0);
            assertEquals(7, request.projectId());
            assertEquals("shop", request.projectCode());
            assertEquals(200, request.methods().size());
            var methods = new java.util.HashMap<String, Map<String,Object>>();
            for (String ref : request.methods()) {
                if (!omitted.contains(ref)) methods.put(ref, readMethod(ref));
            }
            return new InternalToolContracts.Result(7L,"shop",methods,Map.of(),List.of());
        });
        var change = new Change(0,true,false,operations,true,List.of(), List.of(), null);
        var saved = service.replace(actor,"shop",reviewed(change));
        assertEquals(2000,saved.operations().size());
        verify(upstream,times(20)).internalToolContracts(any());
        verify(upstream,never()).getToolDefinition(any());
        clearInvocations(upstream);
        omitted.add("shop:query30");
        assertEquals(1999,service.active("shop").orElseThrow().tools().size());
        verify(upstream,times(10)).internalToolContracts(any());
        clearInvocations(upstream);
        var last = "shop:query1999";
        when(upstream.getToolDefinition(last)).thenReturn(ResponseEntity.ok(readMethod(last)));
        var single = service.activeOperation(null,"shop","query1999").orElseThrow();
        assertEquals(List.of(last),single.tools().stream().map(t -> t.sourceRef()).toList());
        verify(upstream).getToolDefinition(last);
        verifyNoMoreInteractions(upstream);
        var changed = new java.util.HashMap<>(readMethod(last));
        changed.put("contractHash","c".repeat(64));
        when(upstream.getToolDefinition(last)).thenReturn(ResponseEntity.ok(changed));
        assertTrue(service.activeOperation(null,"shop","query1999").orElseThrow().tools().isEmpty());
        assertTrue(service.activeOperation(null,"shop","unapproved").isEmpty());
    }

    private Map<String,Object> readMethod(String ref) {
        return Map.of("projectCode","shop","projectId",7L,"assetType","BUSINESS_METHOD","enabled",true,
                "sourceAvailability","READY","qualifiedName",ref,"contractHash","a".repeat(64),
                "sideEffect","READ","name",ref.substring(5),"parametersJson","[]");
    }

    @Test void blockedReviewReportsAllItemsWithoutLeakingOwnerDataOrApprovingASubset() throws Exception {
        var auth = mock(PlatformRequestAuthorization.class);
        when(auth.requireResourcePermission(any(), eq(PlatformPermissions.PLATFORM_WRITE), eq("PROJECT"), isNull(), eq("shop")))
                .thenReturn(actor);
        var endpoint = new InternalToolReleaseController(auth, service, applications);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(endpoint).build();
        var ops = java.util.stream.IntStream.range(0, 470)
                .mapToObj(i -> new Selection("CAPABILITY","shop:action" + i)).toList();
        when(upstream.internalToolContracts(any())).thenAnswer(call -> {
            InternalToolContracts.Request request = call.getArgument(0);
            var methods = new java.util.HashMap<String,Map<String,Object>>();
            for (String ref : request.methods()) {
                var row = new java.util.HashMap<>(readMethod(ref));
                row.put("sideEffect", "WRITE");
                switch (ref) {
                    case "shop:action1" -> row.put("sideEffect", "IRREVERSIBLE");
                    case "shop:action2", "shop:action469" -> row.put("name", "duplicate");
                    case "shop:action204" -> row.put("enabled", false);
                    case "shop:action205" -> { row.put("projectId", 9L); row.put("name", "privateOwnerName"); }
                    case "shop:action206" -> { continue; }
                    case "shop:action401" -> row.put("parametersJson", "privateInvalidSchema");
                    case "shop:action402" -> row.put("sourceAvailability", "CONTRACT_DRIFT");
                }
                methods.put(ref,row);
            }
            return new InternalToolContracts.Result(7L,"shop",methods,Map.of(),List.of());
        });
        var change = new Change(0,true,false,ops,true,List.of(), List.of(), null);
        var result = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/registry/projects/shop/internal-tools/preview").contentType("application/json")
                .content(json.writeValueAsBytes(change))).andReturn().getResponse();
        assertEquals(422, result.getStatus());
        assertEquals("application/json", result.getContentType());
        assertEquals("no-store", result.getHeader("Cache-Control"));
        var body = json.readTree(result.getContentAsByteArray());
        assertEquals("INTERNAL_TOOL_REVIEW_BLOCKED", body.path("code").asText());
        assertEquals(470, body.path("selectedCount").asInt());
        assertEquals(8, body.path("blockedCount").asInt());
        assertFalse(body.has("reviewDigest") || body.has("operations") || body.toString().contains("private"));
        var issues = body.get("issues");
        assertEquals(8, issues.size());
        var reasons = List.of("IRREVERSIBLE_UNSUPPORTED","NAME_CONFLICT","DISABLED","MISSING_OR_OUT_OF_SCOPE",
                "MISSING_OR_OUT_OF_SCOPE","SCHEMA_INVALID","CONTRACT_NOT_READY","NAME_CONFLICT");
        for (int i = 0; i < issues.size(); i++) {
            assertEquals(reasons.get(i), issues.get(i).path("code").asText());
            assertEquals("CAPABILITY", issues.get(i).path("sourceKind").asText());
            assertFalse(issues.get(i).path("message").asText().isBlank());
        }
        assertEquals("shop:action469", issues.get(7).path("sourceRef").asText());
        verify(upstream,times(3)).internalToolContracts(any());
        assertEquals(422, assertThrows(ResponseStatusException.class,
                () -> service.replace(actor,"shop",confirmed(change, "a".repeat(64)))).getStatusCode().value());
        // A distinct, explicitly corrected selection can be reviewed without saving anything.
        var rejected = new java.util.HashSet<String>();
        issues.forEach(issue -> rejected.add(issue.path("sourceRef").asText()));
        var corrected = ops.stream().filter(op -> !rejected.contains(op.sourceRef())).toList();
        var retry = service.review(actor,"shop",new Change(0,true,false,corrected,true,List.of(), List.of(), null));
        assertEquals(462, retry.operations().size());
        assertTrue(retry.operations().stream().allMatch(op -> "WRITE".equals(op.riskLevel())));
        assertTrue(retry.reviewDigest().matches("[a-f0-9]{64}"));
        assertEquals(0,service.get("shop").revision());
        verifyNoInteractions(audit);
    }

    @Test void reviewDoesNotConvertOwnerOutagesOrRevisionConflictsIntoRowIssues() {
        var change = new Change(0,true,false,List.of(METHOD,API,new Selection("CAPABILITY","shop:list")),true,List.of(), List.of(), null);
        var unavailable = mock(feign.FeignException.class);
        when(upstream.internalToolContracts(any())).thenReturn(
                new InternalToolContracts.Result(8L,"other",Map.of(),Map.of(),List.of()))
                .thenThrow(unavailable);
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> service.review(actor,"shop",change)).getStatusCode().value());
        assertEquals(503, assertThrows(ResponseStatusException.class,
                () -> service.review(actor,"shop",change)).getStatusCode().value());
        verifyNoInteractions(audit);
    }

    @Test void mixedBatchNeverExposesAnotherProjectsContractOrNewPermissionsAfterDrift() throws Exception {
        http(HTTP_REF, 7L);
        var view = upstream.getHttpApiMcpContract(Map.of("qualifiedName",HTTP_REF)).getBody();
        var operations = List.of(API, new Selection("CAPABILITY","shop:query1"),new Selection("CAPABILITY","shop:query2"));
        var facts = new java.util.HashMap<String,Map<String,Object>>();
        facts.put("shop:query1", readMethod("shop:query1"));
        facts.put("shop:query2", readMethod("shop:query2"));
        when(upstream.internalToolContracts(any())).thenReturn(
                new InternalToolContracts.Result(7L,"shop",facts,Map.of(HTTP_REF,view),List.of()));
        var change = new Change(0,true,false,operations,true,List.of(), List.of(), null);
        service.replace(actor,"shop",reviewed(change));
        assertEquals(3,service.active("shop").orElseThrow().tools().size());
        var wrongProject = new java.util.HashMap<>(facts.get("shop:query1"));
        wrongProject.put("projectId",8L);
        facts.put("shop:query1",wrongProject);
        var nowWrite = new java.util.HashMap<>(facts.get("shop:query2"));
        nowWrite.put("sideEffect","WRITE");
        facts.put("shop:query2",nowWrite);
        assertEquals(List.of(HTTP_REF),service.active("shop").orElseThrow().tools().stream()
                .map(tool -> tool.sourceRef()).toList());
        assertThrows(ResponseStatusException.class, () -> service.review(actor,"shop",
                new Change(1,true,false,operations,true,List.of(), List.of(), null)));
        when(upstream.internalToolContracts(any())).thenReturn(
                new InternalToolContracts.Result(8L,"other",facts,Map.of(HTTP_REF,view),List.of()));
        assertThrows(ResponseStatusException.class, () -> service.active("shop"));
    }

    @Test void writePinOnlySurvivesUnchangedContinuousApprovalAndDoesNotComeBackAfterRiskReverts() throws Exception {
        method(7L,"WRITE","a");
        http(HTTP_REF,7L);
        var both = List.of(METHOD,API);
        service.replace(actor,"shop",reviewed(new Change(0,true,false,List.of(METHOD),true,List.of(), List.of(), null)));
        var original = pin(null,service.active("shop").orElseThrow(),METHOD);
        service.replace(actor,"shop",reviewed(new Change(1,true,false,both,true,List.of(), List.of(), null)));
        assertEquals(original,pin(null,service.activeOperation(null,"shop","saveOrder").orElseThrow(),METHOD));
        method(7L,"READ","b");
        assertTrue(service.activeOperation(null,"shop","saveOrder").orElseThrow().tools().isEmpty());
        service.replace(actor,"shop",reviewed(new Change(2,true,false,both,true,List.of(), List.of(), null)));
        method(7L,"WRITE","a");
        service.replace(actor,"shop",reviewed(new Change(3,true,false,both,true,List.of(), List.of(), null)));
        assertNotEquals(original,pin(null,service.active("shop").orElseThrow(),METHOD));
        assertTrue(service.get("shop").writeApprovalRequired());
    }

    private String pin(Application app, Release release, Selection selection) {
        var access = new Access(7L,"shop","shop",true,0L,app,release.pinRevisions());
        var tool = release.tools().stream().filter(t -> t.sourceRef().equals(selection.sourceRef())).findFirst().orElseThrow();
        return new AssistantCapabilityService(null,json,null,null,null).version(access,(long) release.revision(),tool);
    }

    @Test void onlyContinuousUnchangedOperationsKeepTheirAgentPins() throws Exception {
        method(7L,"READ","a");
        http(HTTP_REF,7L);
        var app = new Application("AGENT","bot");
        when(applications.choices(actor)).thenReturn(List.of(new BusinessApplicationDirectory.Choice("AGENT","bot","助手")));
        service.replace(actor,"shop",reviewed(new Change(0,true,false,List.of(METHOD),true,List.of(app), List.of(), null)));
        String actual = db.queryForObject("select operations_json from control_internal_tool_release", String.class);
        var incomplete = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(actual);
        incomplete.remove("ownerPins");
        db.update("update control_internal_tool_release set operations_json=?", json.writeValueAsString(incomplete));
        assertThrows(IllegalStateException.class, () -> service.active("shop"));
        incomplete = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(actual);
        ((com.fasterxml.jackson.databind.node.ObjectNode) incomplete.get("grants").get(0)).remove("since");
        db.update("update control_internal_tool_release set operations_json=?", json.writeValueAsString(incomplete));
        assertThrows(IllegalStateException.class, () -> service.active(app, "shop"));
        incomplete = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(actual);
        incomplete.putObject("sharedPins");
        db.update("update control_internal_tool_release set operations_json=?", json.writeValueAsString(incomplete));
        assertThrows(IllegalStateException.class, () -> service.active(app, "shop"));
        db.update("update control_internal_tool_release set operations_json=?", actual);
        var old = pin(null,service.active("shop").orElseThrow(),METHOD);
        var shared = pin(app,service.active(app,"shop").orElseThrow(),METHOD);
        var both = List.of(API,METHOD);
        service.replace(actor,"shop",reviewed(new Change(1,true,false,both,true,List.of(app), List.of(), null)));
        var extended = service.active("shop").orElseThrow();
        assertEquals(2,extended.revision());
        assertEquals(old,pin(null,extended,METHOD));
        assertEquals(shared,pin(app,service.active(app,"shop").orElseThrow(),METHOD));
        assertNotEquals(old,pin(null,extended,API));
        var apiPin = pin(null,extended,API);
        service.replace(actor,"shop",reviewed(new Change(2,true,false,List.of(API),true,List.of(app), List.of(), null)));
        service.replace(actor,"shop",reviewed(new Change(3,true,false,both,true,List.of(app), List.of(), null)));
        var restored = service.active("shop").orElseThrow();
        assertNotEquals(old,pin(null,restored,METHOD));
        assertNotEquals(shared,pin(app,service.active(app,"shop").orElseThrow(),METHOD));
        assertEquals(apiPin,pin(null,restored,API));
        var sharedApi = pin(app,service.active(app,"shop").orElseThrow(),API);
        service.replace(actor,"shop",reviewed(new Change(4,true,false,both,true,List.of(), List.of(), null)));
        service.replace(actor,"shop",reviewed(new Change(5,true,false,both,true,List.of(app), List.of(), null)));
        assertNotEquals(sharedApi,pin(app,service.active(app,"shop").orElseThrow(),API));
        assertEquals(apiPin,pin(null,service.active("shop").orElseThrow(),API));
        service.replace(actor,"shop",new Change(6,false,false,List.of(),false,List.of(), List.of(), null));
        service.replace(actor,"shop",reviewed(new Change(7,true,false,both,true,List.of(app), List.of(), null)));
        assertNotEquals(apiPin,pin(null,service.active("shop").orElseThrow(),API));
    }

    private void reject(Selection selection) {
        var change = new Change(0, true, false, List.of(selection), true, List.of(), List.of(), null);
        assertEquals(422, assertThrows(ResponseStatusException.class,
                () -> service.replace(actor, "shop", change)).getStatusCode().value());
    }

    private void method(Long projectId, String risk, String version) {
        when(upstream.getToolDefinition(METHOD.sourceRef())).thenReturn(ResponseEntity.ok(Map.of(
                "projectCode", "shop", "projectId", projectId, "assetType", "BUSINESS_METHOD",
                "enabled", true, "sourceAvailability", "READY", "qualifiedName", METHOD.sourceRef(),
                "contractHash", version.repeat(64), "sideEffect", risk, "name", "saveOrder", "parametersJson", "[]")));
    }

    private void http(String ref, Long projectId) throws Exception {
        var contract = json.readTree("""
                {
                  "identity": {"method":"GET","routeTemplate":"/orders",
                    "mappingConditions":{"consumes":[],"produces":["application/json"],"conditions":[]}},
                  "parameters":[],
                  "responses":[{"status":"200","schema":{"type":"object"},"contentTypes":["application/json"]}],
                  "authentication":{"state":"NONE","schemes":[],"requiredHeaderNames":[]},
                  "sideEffect":"READ_ONLY"
                }
                """);
        var hash = "d".repeat(64);
        var view = new HttpApiConsoleContracts.McpContractView(HttpApiConsoleContracts.VERSION, 42L, ref, projectId,
                "shop", "default", "GET", "/orders", true, "ACCEPTED", null, hash, hash,
                "e".repeat(64), contract, true, null, true, "商城", "订单", Map.of());
        when(upstream.getHttpApiMcpContract(Map.of("qualifiedName", ref))).thenReturn(ResponseEntity.ok(view));
    }
}
