package com.enterprise.ai.control.identity;

import com.enterprise.ai.control.identity.PlatformAiApprovalService.ApprovalView;
import com.enterprise.ai.control.identity.PlatformAiApprovalService.ReviewedItem;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.mcp.api.protocol.McpApprovalApp;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PlatformAiCardTest {
    private static final String ROOT = "/api/ai-review/";
    private static final String ORIGIN = "https://review.example";
    private final PlatformAiApprovalPersistenceTest source = new PlatformAiApprovalPersistenceTest();
    private final PlatformAuthenticatedSession owner = PlatformAiReviewSessionPersistenceTest.actor(42);
    private final ConnectionIdentity original = new ConnectionIdentity(19L, "CODEX", owner);
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private PlatformAiReviewSessionService pairing;
    private PlatformAiCardService cards;
    private MockMvc mvc;

    @BeforeEach void setup() throws Exception {
        source.setUp();
        pairing = PlatformAiReviewSessionPersistenceTest.fixture(source.jdbc.getDataSource(), source.audit);
        cards = new PlatformAiCardService(pairing, source.service, new PlatformAiCardPolicy(json));
        mvc = controller(new McpApprovalApp("https://console.example", ORIGIN));
    }

    private MockMvc controller(McpApprovalApp app) {
        return MockMvcBuilders.standaloneSetup(new PlatformAiReviewController(app, pairing, cards,
                        org.mockito.Mockito.mock(PlatformAiManagedCardService.class)))
                .addFilters(new PlatformAiReviewCorsFilter(app)).build();
    }

    @AfterEach void close() { source.close(); }

    @Test void cardRejectsAmbientAuthorityAndForgedOrigins() throws Exception {
        for (String origin : List.of("null", "https://review.example.bad", "http://review.example")) {
            mvc.perform(post(ROOT + "preview").header("Origin", origin).contentType(MediaType.APPLICATION_JSON)
                    .content("{}")).andExpect(status().isForbidden()).andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
        }
        mvc.perform(options(ROOT + "preview").header("Origin", ORIGIN)
                .header("Access-Control-Request-Method", "POST").header("Access-Control-Request-Headers", "authorization,content-type"))
                .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin", ORIGIN))
                .andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));
        mvc.perform(post(ROOT + "approve").header("Origin", ORIGIN).header("Authorization", "Bearer rpi_invalid")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
        mvc.perform(post(ROOT + "preview").header("Origin", ORIGIN).header("Cookie", "reachai_platform_session=test")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        controller(new McpApprovalApp("", "")).perform(post(ROOT+"exchange").header("Origin",ORIGIN))
                .andExpect(status().isForbidden());
    }

    @Test void originalConnectionRecoversTheOwnersActualDecisionAndCanOnlyClaimOnce() throws Exception {
        var request = grant();
        var code = pairing.issue(owner, 19).code();
        var exchange = post(ROOT+"exchange").header("Origin",ORIGIN).header("Authorization","Pair " + code)
                .contentType(MediaType.APPLICATION_JSON).content("{\"connectionId\":19}");
        var body = mvc.perform(exchange).andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse().getContentAsByteArray();
        String token = json.readTree(body).path("token").asText();
        assertTrue(token.startsWith("rpr_"));
        mvc.perform(exchange).andExpect(status().isUnauthorized());
        var preview = Map.of("connectionId", 19, "approvalIds", List.of(request.id()));
        var decision = Map.of("connectionId", 19, "selected", List.of(new ReviewedItem(request.id(), request.requestDigest())));
        call("preview", token, preview, 200);
        assertEquals("PENDING", source.service.status(original,request.id()).status());
        call("approve", token, Map.of("connectionId", 19, "selected",
                List.of(new ReviewedItem(request.id(), "0".repeat(64)))), 409);
        call("approve", token, decision, 200);
        call("reject", token, decision, 409);
        assertEquals("APPROVED",source.service.status(original,request.id()).status());
        assertNull(cards.preview(token, 19, List.of(request.id())).items().get(0).arguments());
        assertThrows(ResponseStatusException.class, () -> source.service.claim(new ConnectionIdentity(21L, "OTHER", owner),
                request.id(),request.action()));
        var claim = source.service.claim(original,request.id(),request.action());
        assertEquals(6, json.valueToTree(claim.arguments()).path("after").path("targets").size());
        assertThrows(ResponseStatusException.class, () -> source.service.claim(original, request.id(),request.action()));
        pairing.revoke(owner, 19);
        call("preview", token, preview, 401);
    }

    @Test void groupedDecisionsPreserveUnselectedItemsAndNeverExtendToAnotherConnection() throws Exception {
        var one = source.addition(1, "sync", "APPLY");
        var two = source.addition(2, "sync", "APPLY");
        var other = source.addition(3, "other", "APPLY");
        var token = pairing.exchange(pairing.issue(owner,19).code(),19).token();
        assertThrows(ResponseStatusException.class, () -> cards.preview(token, 20, List.of(one.id())));
        assertThrows(ResponseStatusException.class, () -> cards.preview(token, 19, List.of(one.id(),other.id())));
        assertEquals(2, cards.preview(token, 19, List.of(one.id(),two.id())).items().size());
        cards.decide(token,19,List.of(new ReviewedItem(two.id(),two.requestDigest())),false);
        assertEquals("PENDING",source.service.status(original,one.id()).status());
        assertEquals("REJECTED",source.service.status(original,two.id()).status());
        var denied = source.service.prepare(original, PlatformAiApprovalService.ACCOUNT_CHANGE, "ACCOUNT:12",
                Map.of("invocationId",UUID.randomUUID().toString(),"contractVersion",1));
        call("preview", token, Map.of("connectionId",19,"approvalIds",List.of(denied.id())),422);
        call("approve", token, Map.of("connectionId",19,"selected",List.of(new ReviewedItem(denied.id(),denied.requestDigest()))),422);
        assertEquals("PENDING",source.service.status(original,denied.id()).status());
    }

    @Test void recognizesCurrentEnrollmentAndReleaseSnapshotsAndRejectsVersionDrift() throws Exception {
        var token = pairing.exchange(pairing.issue(owner,19).code(),19).token();
        var request = Map.<String,Object>of("contractVersion",1,"projectCode","orders","ttlHours",72,
                "invocationId",UUID.randomUUID().toString());
        var enrollment = source.service.prepare(original, PlatformAiApprovalService.REGISTRY_ENROLLMENT,
                "REGISTRY_ENROLLMENT:orders",request);
        var agentArgs = new java.util.LinkedHashMap<String,Object>(Map.of(
                "invocationId",UUID.randomUUID().toString(),"agentId","support","configVersionId",2,
                "projectId",7,"projectCode","orders","baseRevision","b".repeat(64),
                "activeConfigVersionId",1,"workflowVersions",Map.of("returns",3),
                "identity",Map.of("name","Support","visibility","PROJECT","enabled",true),
                "snapshot",Map.of("id",2,"agentId","support","status","DRAFT")));
        var missingVersion = source.service.prepare(original, PlatformAiApprovalService.AGENT_PUBLISH,
                "AGENT:support",Map.copyOf(agentArgs));
        call("preview",token,Map.of("connectionId",19,"approvalIds",List.of(missingVersion.id())),422);
        assertEquals("PENDING",source.service.status(original,missingVersion.id()).status());
        agentArgs.put("contractVersion",1);
        agentArgs.put("invocationId",UUID.randomUUID().toString());
        var agent = source.service.prepare(original, PlatformAiApprovalService.AGENT_PUBLISH, "AGENT:support",agentArgs);
        var workflow = source.service.prepare(original, PlatformAiApprovalService.WORKFLOW_PUBLISH, "WORKFLOW:returns",
                Map.ofEntries(Map.entry("contractVersion",1),Map.entry("invocationId",UUID.randomUUID().toString()),
                        Map.entry("workflowId","returns"),Map.entry("projectId",7),Map.entry("projectCode","orders"),
                        Map.entry("definition",Map.of("id","returns","projectId",7,"projectCode","orders")),
                        Map.entry("publishedGraph","{\"nodes\":[]}"),Map.entry("version","v2"),
                        Map.entry("activeVersionId",3),Map.entry("publicationDigest","a".repeat(64)),
                        Map.entry("baseRevision","c".repeat(64))));
        for (var row : List.of(enrollment,agent,workflow)) {
            call("preview",token,Map.of("connectionId",19,"approvalIds",List.of(row.id())),200);
            cards.decide(token,19,List.of(new ReviewedItem(row.id(),row.requestDigest())),false);
            assertEquals("REJECTED",source.service.status(original,row.id()).status());
        }
        for (var version : List.of(0L,2L,4294967297L)) {
            var changed = new java.util.LinkedHashMap<>(request);
            changed.put("invocationId",UUID.randomUUID().toString());
            changed.put("contractVersion",version);
            var row = source.service.prepare(original, enrollment.action(),enrollment.subject(),changed);
            call("preview",token,Map.of("connectionId",19,"approvalIds",List.of(row.id())),422);
            assertEquals("PENDING",source.service.status(original,row.id()).status());
        }
    }

    private void call(String endpoint, String token, Object body, int status) throws Exception {
        mvc.perform(post(ROOT+endpoint).header("Origin", ORIGIN).header("Authorization", "Review "+token)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body))).andExpect(status().is(status));
    }

    private ApprovalView grant() {
        var targets = List.of("orders.list", "contract.read", "refunds.list", "room.availability", "sales.summary", "notice.find")
                .stream().map(name -> Map.of("kind","TOOL","name",name)).toList();
        return source.service.prepare(original, PlatformAiApprovalService.TOOL_ACL_CHANGE, "TOOL_ACL:BATCH",
                Map.of("contractVersion",1,"invocationId", UUID.randomUUID().toString(),"operation","BATCH_GRANT",
                        "overwritten",List.of(),"after", Map.of("projectCode","orders","roleCode","sales",
                                "targets",targets,"permission","ALLOW")));
    }

    /** Optional Chromium test uses a real cross-origin iframe and the same HTTP controller, cipher and H2 tables. */
    @Test @EnabledIfSystemProperty(named = "reachai.review.browser", matches = "true")
    void ownerDecidesInIsolatedFrame() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var appHost = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var base = "http://127.0.0.1:" + server.getAddress().getPort();
        var origin = "http://127.0.0.1:" + appHost.getAddress().getPort();
        var app = new McpApprovalApp(base,origin);
        var http = controller(app);
        var raced = grant();
        server.createContext(ROOT, exchange -> {
            try {
                var request = request(HttpMethod.valueOf(exchange.getRequestMethod()), exchange.getRequestURI().getPath());
                exchange.getRequestHeaders().forEach((name,values)->values.forEach(v->request.header(name,v)));
                var body = exchange.getRequestBody().readAllBytes();
                // The console wins just after the owner opened the card's confirmation prompt.
                if ("POST".equals(exchange.getRequestMethod()) && (ROOT+"approve").equals(exchange.getRequestURI().getPath())
                        && raced.id().equals(json.readTree(body).at("/selected/0/id").asText())) {
                    source.service.decide(owner,raced.id(),raced.requestDigest(),false);
                }
                request.content(body);
                var reply = http.perform(request).andReturn().getResponse();
                for (var key : reply.getHeaderNames()) if (!"Content-Length".equalsIgnoreCase(key)) {
                    reply.getHeaders(key).forEach(v->exchange.getResponseHeaders().add(key,v));
                }
                byte[] bytes=reply.getContentAsByteArray();
                exchange.sendResponseHeaders(reply.getStatus(),bytes.length==0?-1:bytes.length);
                if (bytes.length>0) exchange.getResponseBody().write(bytes);
            } catch (Exception ex) { exchange.sendResponseHeaders(500,-1); }
            finally { exchange.close(); }
        });
        appHost.createContext("/app", exchange -> {
            byte[] html = ((String) Objects.requireNonNull(ReflectionTestUtils.getField(app,"html")))
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type","text/html; charset=utf-8");
            exchange.sendResponseHeaders(200,html.length);
            exchange.getResponseBody().write(html);
            exchange.close();
        });
        server.start(); appHost.start();
        try {
            var role=grant();
            var one=source.addition(1,"sync","APPLY");
            var two=source.addition(2,"sync","APPLY");
            var script=Path.of("..","..","scripts","evaluation","test-review-card.mjs").toAbsolutePath().normalize();
            var process=new ProcessBuilder("node",script.toString()).redirectErrorStream(true).start();
            try (var input=process.getOutputStream()) {
                input.write(json.writeValueAsBytes(Map.of("origin",origin,"code",pairing.issue(owner,19).code(),
                        "role",role.id(),"raced",raced.id(),"group",List.of(one.id(),two.id()))));
            }
            if (!process.waitFor(120, TimeUnit.SECONDS)) {process.destroyForcibly();fail("card browser timeout");}
            assertEquals(0,process.exitValue(),new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            assertEquals("APPROVED",source.service.status(original,role.id()).status());
            assertEquals("REJECTED",source.service.status(original,raced.id()).status());
            assertEquals("REJECTED",source.service.status(original,one.id()).status());
            assertEquals("PENDING",source.service.status(original,two.id()).status());
        } finally { server.stop(0);appHost.stop(0); }
    }
}
