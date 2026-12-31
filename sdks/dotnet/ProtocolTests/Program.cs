using System.Text;
using System.Text.Json;
using ReachAI.AspNetCore;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;

var file = args.Length > 0 ? args[0] : Path.GetFullPath(Path.Combine(AppContext.BaseDirectory, "../../../../../../shared/ai-runtime-contract/src/main/resources/contracts/reachai-sdk-protocol-v1.vectors.json"));
using var document = JsonDocument.Parse(File.ReadAllBytes(file));
string Get(JsonElement element, string key) => element.GetProperty(key).GetString()!;
void Assert(bool value, string message) { if (!value) throw new Exception(message); }
static Task<object?> InvokeFixtureAsync(CapabilityHandler handler, IServiceProvider provider, JsonElement arguments, CancellationToken ct)
    => CapabilityCatalog.InvokeBoundAsync(handler, provider, CapabilityCatalog.BindArguments(handler, arguments, ct));

foreach (var vector in document.RootElement.GetProperty("registry").EnumerateArray())
    Assert(ReachAiProtocol.RegistrySignature(Get(vector, "projectCode"), Get(vector, "timestamp"), Get(vector, "nonce"), Get(vector, "appSecret")) == Get(vector, "signature"), "registry vector mismatch");
foreach (var vector in document.RootElement.GetProperty("projectRequest").EnumerateArray())
    Assert(ReachAiProtocol.BodySignature(Get(vector, "method"), Get(vector, "path"), Get(vector, "projectCode"), Get(vector, "appKey"), Get(vector, "timestamp"), Get(vector, "nonce"), Encoding.UTF8.GetBytes(Get(vector, "body")), Get(vector, "appSecret")) == Get(vector, "signature"), "body vector mismatch");
foreach (var vector in document.RootElement.GetProperty("invocation").EnumerateArray())
{
    var claims = vector.GetProperty("claims"); var credentials = new ReachAiCredentials(Get(claims, "appKey"), Get(vector, "appSecret")); var now = DateTimeOffset.FromUnixTimeMilliseconds(vector.GetProperty("issuedAtMillis").GetInt64());
    var context = ReachAiProtocol.VerifyInvocation(Get(vector, "token"), credentials, Get(claims, "projectCode"), Get(claims, "capabilityName"), now);
    Assert(context.ExternalUserId == Get(claims, "externalUserId"), "identity mismatch");
    try { ReachAiProtocol.VerifyInvocation(Get(vector, "token"), credentials, Get(claims, "projectCode"), "other", now); throw new Exception("wrong capability accepted"); } catch (UnauthorizedAccessException) { }
    try { ReachAiProtocol.VerifyInvocation(Get(vector, "token") + "A", credentials, Get(claims, "projectCode"), Get(claims, "capabilityName"), now); throw new Exception("tampered token accepted"); } catch (UnauthorizedAccessException) { }
    try { ReachAiProtocol.VerifyInvocation(Get(vector, "token"), credentials, Get(claims, "projectCode"), Get(claims, "capabilityName"), now.AddMinutes(2)); throw new Exception("expired token accepted"); } catch (UnauthorizedAccessException) { }
}
var types = new ReachAiCapabilityTypes(); types.Types.Add(typeof(TestCapabilities));
var catalog = new CapabilityCatalog(types, new ReachAiOptions { BaseUrl = "https://orders.example" });
Assert(catalog.Count == 1, "capability discovery failed");
var receipt = JsonSerializer.SerializeToElement(catalog.Registrations(), new JsonSerializerOptions(JsonSerializerDefaults.Web))[0];
var parameter = receipt.GetProperty("parameters")[0];
Assert(parameter.GetProperty("children").GetArrayLength() == 2, "DTO fields missing");
Assert(receipt.GetProperty("metadata").GetProperty("resultSchema").GetProperty("properties").TryGetProperty("result", out _), "output schema missing");
var services = new ServiceCollection().AddScoped<TestCapabilities>().BuildServiceProvider();
await using var scope = services.CreateAsyncScope();
var handler = catalog.Find("test.dto")!;
var flat = JsonSerializer.SerializeToElement(new { number = "10", active = "true" });
var wrapped = JsonSerializer.SerializeToElement(new { request = new { number = 10, active = true } });
Assert(((TestResult)(await InvokeFixtureAsync(handler, scope.ServiceProvider, flat, default))!).Result == 11, "flat DTO binding failed");
Assert(((TestResult)(await InvokeFixtureAsync(handler, scope.ServiceProvider, wrapped, default))!).Result == 11, "wrapped DTO binding failed");
foreach (var invalid in new[] { JsonSerializer.SerializeToElement(new { request = new { number = 1, active = true }, number = 1 }), JsonSerializer.SerializeToElement(new { number = 1, active = true, other = 1 }), JsonSerializer.SerializeToElement(new { number = (int?)null, active = true }) })
{
    try { await InvokeFixtureAsync(handler, scope.ServiceProvider, invalid, default); throw new Exception("invalid DTO accepted"); } catch (ArgumentException) { }
}
var options = new ReachAiOptions { RegistryUrl = "https://example.test", ProjectCode = "orders", BaseUrl = "https://orders.example", AppKey = "key", AppSecret = "secret", AllowedOrigins = ["https://orders.example"] };
var host = new ServiceCollection();
host.AddSingleton<IReachAiCredentialStore>(new TestStore());
host.AddHttpClient();
host.AddReachAI(new ConfigurationBuilder().AddInMemoryCollection(new Dictionary<string, string?>
{
    ["RegistryUrl"] = options.RegistryUrl, ["ProjectCode"] = options.ProjectCode, ["BaseUrl"] = options.BaseUrl
}).Build());
await using (var provider = host.BuildServiceProvider())
{
    var resources = provider.GetRequiredService<ReachAiResources>();
    var workflows = provider.GetRequiredService<ReachWorkflowClient>();
    Assert(ReferenceEquals(resources, provider.GetRequiredService<ReachAiResources>()), "resource client must be a singleton");
    Assert(ReferenceEquals(workflows, provider.GetRequiredService<ReachWorkflowClient>()), "workflow client must be a singleton");
}
foreach (var invalidCode in new[] { "Orders", " orders", "orders ", "orders--test", "-orders", "orders-", "orders.test", "中文", "orders\n" })
{
    var unissued = new ReachAiOptions { RegistryUrl = "https://example.test", ProjectCode = invalidCode,
        BaseUrl = "https://orders.example", EnrollmentToken = "one-time-token" };
    var noRequest = new CaptureHandler();
    var candidate = new ReachAiRegistryClient(unissued, new TestStore(), catalog, new HttpClient(noRequest));
    try { await candidate.RegisterAsync(); throw new Exception("non-canonical enrollment project accepted"); }
    catch (InvalidOperationException) { }
    Assert(noRequest.LastPath is null, "invalid enrollment project consumed a remote request");
}
ReachAiRegistryClient.RequireCanonicalProjectCode("orders_12-a");
var enrollmentOptions = new ReachAiOptions { RegistryUrl = "https://example.test", ProjectCode = "orders",
    BaseUrl = "https://orders.example", EnrollmentToken = "one-time-token" };
var enrollmentTransport = new EnrollmentHandler();
var recoverableStore = new FlakyStore();
var enrollmentRegistry = new ReachAiRegistryClient(enrollmentOptions, recoverableStore, catalog, new HttpClient(enrollmentTransport));
try { await enrollmentRegistry.RegisterAsync(); throw new Exception("credential persistence failure ignored"); }
catch (IOException) { }
Assert(enrollmentTransport.EnrollmentCalls == 1 && recoverableStore.SaveCalls == 1, "first enrollment must run exactly once");
await enrollmentRegistry.RegisterAsync();
Assert(enrollmentTransport.EnrollmentCalls == 1 && enrollmentTransport.SignedCalls == 1 && recoverableStore.SaveCalls == 2,
    "retry must persist the pending credential before signed registration, never replay enrollment");
var reloadedOptions = new ReachAiOptions { RegistryUrl = "https://example.test", ProjectCode = "orders",
    BaseUrl = "https://orders.example", EnrollmentToken = "obsolete-one-time-token" };
var reloaded = new ReachAiRegistryClient(reloadedOptions, recoverableStore, catalog, new HttpClient(enrollmentTransport));
await reloaded.RegisterAsync();
Assert(enrollmentTransport.EnrollmentCalls == 1 && enrollmentTransport.SignedCalls == 2, "stored credentials not recovered after restart");
var lostTransport = new EnrollmentHandler { LoseEnrollmentResponse = true };
var lostOptions = new ReachAiOptions { RegistryUrl = "https://example.test", ProjectCode = "orders",
    BaseUrl = "https://orders.example", EnrollmentToken = "one-time-token" };
var lostRegistry = new ReachAiRegistryClient(lostOptions, new TestStore(), catalog, new HttpClient(lostTransport));
try { await lostRegistry.RegisterAsync(); throw new Exception("lost response ignored"); } catch (HttpRequestException) { }
try { await lostRegistry.RegisterAsync(); throw new Exception("uncertain enrollment retried"); } catch (InvalidOperationException) { }
Assert(lostTransport.EnrollmentCalls == 1, "uncertain enrollment was sent again");
var directTransport = new CaptureHandler();
var directOptions = new ReachAiOptions { RegistryUrl = "https://example.test", ProjectCode = "orders", AppKey = "key", AppSecret = "secret" };
var directIndex = new ReachAiBusinessIndexClient(directOptions, new HttpClient(directTransport)).Index("orders_index");
directOptions.AppSecret = "rotated";
var directHits = await directIndex.SearchAsync(new { query = "采购", mode = "EXACT", topK = 1 });
Assert(directTransport.BodySignatureValid && directTransport.LastPath == "/api/knowledge-ingress/projects/orders/biz-index/orders_index/search"
    && directHits[0].BizId == "0", "standalone signed index query failed");
foreach (var invalid in new[] {
    new ReachAiOptions {RegistryUrl="https://registry", ProjectCode="orders", AppKey="key"},
    new ReachAiOptions {RegistryUrl="https://registry", ProjectCode="orders", AppKey="key", AppSecret="secret", EnrollmentToken="enroll"},
    new ReachAiOptions {RegistryUrl="https://u:p@registry", ProjectCode="orders", AppKey="key", AppSecret="secret"}
}) {
    try { ReachAiBusinessIndexClient.WithCredentials(invalid); throw new Exception("unsafe configuration accepted"); }
    catch (ArgumentException) { }
}
var transport = new CaptureHandler();
var registry = new ReachAiRegistryClient(options, new TestStore(), catalog, new HttpClient(transport));
await registry.RegisterAsync();
using (var registerBody = JsonDocument.Parse(transport.LastBody!))
{
    Assert(registerBody.RootElement.GetProperty("allowedOrigins")[0].GetString() == "https://orders.example", "allowedOrigins missing on register");
}
var embed = new ReachAiEmbedClient(registry, options);
var embedRequest = new ReachAiEmbedRequest("agent", "orders", "page", "/orders", "https://orders.example");
var principal = new ReachAiEmbedPrincipal("staff");
var tokenData = new { token = "fixture", expiresIn = 60 };
foreach (object invalid in new object[] { tokenData, new { data = tokenData }, new { code = "200", data = tokenData },
    new { code = 200, data = false, token = "fixture", expiresIn = 60 } })
{
    transport.Reply = JsonSerializer.Serialize(invalid);
    try { await embed.ExchangeAsync(embedRequest, principal); throw new Exception("invalid embed envelope accepted"); }
    catch (InvalidOperationException) { }
}
transport.Reply = JsonSerializer.Serialize(new { code = 200, data = tokenData });
Assert(Get(await embed.ExchangeAsync(embedRequest, principal), "token") == "fixture", "valid embed envelope rejected");
transport.Reply = JsonSerializer.Serialize(new { code = 200, data = new { projectCode = "orders", syncId = "snapshot-1",
    received = catalog.Count, instance = new { instanceId = registry.InstanceId } } });
try { await registry.SyncAsync(); throw new Exception("wrapped sync accepted"); } catch (InvalidOperationException) { }
try { await registry.HeartbeatAsync(); throw new Exception("wrapped heartbeat accepted"); } catch (InvalidOperationException) { }
try { await registry.RegisterAsync(); throw new Exception("wrapped registration accepted"); } catch (InvalidOperationException) { }
transport.Reply = JsonSerializer.Serialize(new { instance = new { instanceId = registry.InstanceId } });
await registry.HeartbeatAsync();
transport.Reply = null;
await registry.OfflineAsync();
var businessIndex = new ReachAiBusinessIndexClient(registry, options).Index("orders_index");
var indexRecord = new { bizId = "A-100", revision = 1, fields = new { text = "中文" } };
await businessIndex.UpsertAsync(indexRecord);
Assert(transport.LastPath == "/api/knowledge-ingress/projects/orders/biz-index/orders_index/upsert", "index path mismatch");
Assert(transport.BodySignatureValid, "index body signature mismatch");
var indexBatches = new List<string>();
var visibleRows = await businessIndex.SearchVisibleAsync<string>(new { query="采购", topK=2 }, (ids, ct) =>
{
    indexBatches.Add(string.Join(",", ids));
    return Task.FromResult<IReadOnlyDictionary<string,string>>(new Dictionary<string,string> {
        ["3"]="three", ["2"]="two", ["other"]="private"
    });
});
Assert(visibleRows.SequenceEqual(["two", "three"]) && indexBatches.SequenceEqual(["0,1","2,3"]), "index batch scope");
try {
    await businessIndex.InitializeAsync(null, (cursor,ct) => Task.FromResult(new IndexPage([indexRecord],"next")),
        (_,_) => throw new Exception("checkpoint advanced without receipt"));
    throw new Exception("missing receipt accepted");
} catch (IndexWriteException) { }
var peer = new ReachAiRegistryClient(options, new TestStore(), catalog, new HttpClient(new CaptureHandler()));
Assert(registry.InstanceId == registry.InstanceId && registry.InstanceId != peer.InstanceId, "generated instances must be stable and unique");
var fixedOptions = new ReachAiOptions { InstanceId = " explicitly-configured " };
var fixedInstance = new ReachAiRegistryClient(fixedOptions, new TestStore(), catalog, new HttpClient(new CaptureHandler()));
Assert(fixedInstance.InstanceId == "explicitly-configured", "explicit instance id ignored");

var absentCatalog = new CapabilityCatalog(new ReachAiCapabilityTypes(), options);
var absentTransport = new CaptureHandler();
var absentRegistry = new ReachAiRegistryClient(options, new TestStore(), absentCatalog, new HttpClient(absentTransport));
await absentRegistry.RegisterAsync();
try { await absentRegistry.SyncAsync(); throw new Exception("unobserved inventory sent"); } catch (InvalidOperationException) { }
Assert(absentTransport.LastPath == "/api/registry/projects/register", "unobserved inventory reached platform");
var emptyTypes = new ReachAiCapabilityTypes(); emptyTypes.Types.Add(typeof(EmptyCapabilities));
var emptyCatalog = new CapabilityCatalog(emptyTypes, options);
var emptyTransport = new CaptureHandler();
var emptyRegistry = new ReachAiRegistryClient(options, new TestStore(), emptyCatalog, new HttpClient(emptyTransport));
await emptyRegistry.RegisterAsync();
await emptyRegistry.SyncAsync();
using (var emptyBody = JsonDocument.Parse(emptyTransport.LastBody!))
{
    Assert(emptyBody.RootElement.GetProperty("capabilities").GetArrayLength() == 0, "complete empty inventory missing");
    Assert(!emptyBody.RootElement.TryGetProperty("httpApis", out _), "unsupported HTTP inventory must be omitted");
}
foreach (var invalidType in new[] { typeof(DuplicateCapabilities), typeof(DictionaryInput), typeof(ReadOnlyDictionaryInput), typeof(DictionaryOutput), typeof(OptionalNonNullReference), typeof(OptionalNonNullValue) })
{
    var invalidTypes = new ReachAiCapabilityTypes(); invalidTypes.Types.Add(invalidType);
    try { _ = new CapabilityCatalog(invalidTypes, options); throw new Exception($"invalid capability type accepted: {invalidType}"); }
    catch (InvalidOperationException) { }
}
var voidTypes = new ReachAiCapabilityTypes(); voidTypes.Types.Add(typeof(VoidCapabilities));
var voidCatalog = new CapabilityCatalog(voidTypes, options);
var voidServices = new ServiceCollection().AddScoped<VoidCapabilities>().BuildServiceProvider();
await using var voidScope = voidServices.CreateAsyncScope();
foreach (var name in new[] { "void.completed", "void.async" })
    Assert(await InvokeFixtureAsync(voidCatalog.Find(name)!, voidScope.ServiceProvider, JsonSerializer.SerializeToElement(new { }), default) == null, $"{name} returned non-null");
var optionalTypes = new ReachAiCapabilityTypes(); optionalTypes.Types.Add(typeof(ValidOptionalCapabilities));
var optionalCatalog = new CapabilityCatalog(optionalTypes, options);
var optionalServices = new ServiceCollection().AddScoped<ValidOptionalCapabilities>().BuildServiceProvider();
await using var optionalScope = optionalServices.CreateAsyncScope();
var emptyArguments = JsonSerializer.SerializeToElement(new { });
Assert((string?)await InvokeFixtureAsync(optionalCatalog.Find("optional.default")!, optionalScope.ServiceProvider, emptyArguments, default) == "default", "optional default not applied");
Assert((string?)await InvokeFixtureAsync(optionalCatalog.Find("optional.nullable")!, optionalScope.ServiceProvider, emptyArguments, default) == "missing", "optional nullable not applied");
try { await InvokeFixtureAsync(optionalCatalog.Find("required.default")!, optionalScope.ServiceProvider, emptyArguments, default); throw new Exception("required parameter was omitted"); }
catch (ArgumentException) { }

var p2Handler = new P2MockHandler();
var p2Http = new HttpClient(p2Handler);
var p2Resources = new ReachAiResources(options, p2Http);
var p2Workflows = new ReachWorkflowClient(options, p2Http);
var chatRes = await p2Resources.ChatAsync("primary_llm", [ReachChatMessage.User("Hello")], new ReachChatOptions { FallbackAliases = ["backup_llm"] });
Assert(chatRes.GetProperty("content").GetString() == "ok" && p2Handler.LastSignatureValid, "dotnet ChatAsync signature or payload mismatch");
var storeSaved = await p2Resources.StorePutAsync(["customer", "cust_1024"], "prefs", new { tier = "VIP" }, new ReachStorePutOptions { EmbeddingAlias = "default_embed", TtlSeconds = 3600 });
Assert(storeSaved.GetProperty("namespacePath").GetString() == "customer/cust_1024" && p2Handler.LastSignatureValid, "dotnet StorePutAsync failed");
var storeFound = await p2Resources.StoreGetAsync(["customer", "cust_1024"], "prefs");
Assert(storeFound is not null && storeFound.Value.GetProperty("key").GetString() == "prefs", "dotnet StoreGetAsync hit failed");
Assert(await p2Resources.StoreGetAsync(["customer", "cust_1024"], "missing") is null, "dotnet StoreGetAsync miss must return null");
var wfRun = await p2Workflows.RunAsync("refund_flow", new { orderId = "ORD-1" }, new ReachWorkflowRunOptions { InterruptBefore = ["approve_step"] });
Assert(wfRun.GetProperty("executionId").GetString() == "wfexec_1" && p2Handler.LastSignatureValid, "dotnet Workflow RunAsync failed");
var wfGet = await p2Workflows.GetAsync("wfexec_1");
Assert(wfGet.GetProperty("status").GetString() == "COMPLETED" && p2Handler.LastSignatureValid, "dotnet Workflow GetAsync GET signature failed");
var wfCps = await p2Workflows.ListCheckpointsAsync("wfexec_1");
Assert(wfCps.GetProperty("items").GetArrayLength() == 1 && p2Handler.LastSignatureValid, "dotnet ListCheckpointsAsync failed");
var wfFb = await p2Workflows.SubmitFeedbackAsync("wfexec_1", new ReachWorkflowFeedbackSubmission("correctness", Score: 0.9, Comment: "good"));
Assert(wfFb.GetProperty("feedbackId").GetString() == "wffb_1" && p2Handler.LastSignatureValid, "dotnet SubmitFeedbackAsync failed");

Console.WriteLine("Shared protocol vectors and capability contracts passed");

public sealed record TestRequest(int Number, bool Active);
public sealed record TestResult(int Result);
public sealed class TestCapabilities
{
    [ReachCapability("test.dto", SideEffect = ReachSideEffect.Read)]
    public async Task<TestResult> Execute([ReachParam("request")] TestRequest request, CancellationToken cancellationToken)
    { await Task.Yield(); cancellationToken.ThrowIfCancellationRequested(); return new TestResult(request.Number + (request.Active ? 1 : 0)); }
}
public sealed class EmptyCapabilities { }
public sealed class DuplicateCapabilities
{
    [ReachCapability("duplicate")] public void One() { }
    [ReachCapability("duplicate")] public void Two() { }
}
public sealed class DictionaryInput
{
    [ReachCapability("dictionary.input")] public void Execute(Dictionary<string, string> input) { }
}
public sealed class ReadOnlyDictionaryInput
{
    [ReachCapability("readonly-dictionary.input")] public void Execute(IReadOnlyDictionary<string, string> input) { }
}
public sealed class DictionaryOutput
{
    [ReachCapability("dictionary.output")] public IDictionary<string, string> Execute() => new Dictionary<string, string>();
}
public sealed class OptionalNonNullReference
{
    [ReachCapability("invalid.reference")] public void Execute([ReachParam("value", Required = false)] string value) { }
}
public sealed class OptionalNonNullValue
{
    [ReachCapability("invalid.value")] public void Execute([ReachParam("value", Required = false)] int value) { }
}
public sealed class ValidOptionalCapabilities
{
    [ReachCapability("optional.default")] public string Default([ReachParam("value", Required = false)] string value = "default") => value;
    [ReachCapability("optional.nullable")] public string Nullable([ReachParam("value", Required = false)] string? value) => value ?? "missing";
    [ReachCapability("required.default")] public string Required([ReachParam("value", Required = true)] string value = "default") => value;
}
public sealed class VoidCapabilities
{
    [ReachCapability("void.completed")] public Task Completed() => Task.CompletedTask;
    [ReachCapability("void.async")] public async Task Async() { await Task.Yield(); }
}
public sealed class TestStore : IReachAiCredentialStore
{
    public Task<ReachAiCredentials?> LoadAsync(CancellationToken ct) => Task.FromResult<ReachAiCredentials?>(null);
    public Task SaveAsync(ReachAiCredentials credentials, CancellationToken ct) => Task.CompletedTask;
}
public sealed class FlakyStore : IReachAiCredentialStore
{
    public int SaveCalls { get; private set; }
    private ReachAiCredentials? saved;
    public Task<ReachAiCredentials?> LoadAsync(CancellationToken ct) => Task.FromResult(saved);
    public Task SaveAsync(ReachAiCredentials credentials, CancellationToken ct)
    {
        SaveCalls++;
        if (SaveCalls == 1) throw new IOException("simulated credential store failure");
        saved = credentials;
        return Task.CompletedTask;
    }
}
public sealed class EnrollmentHandler : HttpMessageHandler
{
    public bool LoseEnrollmentResponse { get; init; }
    public int EnrollmentCalls { get; private set; }
    public int SignedCalls { get; private set; }
    protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct)
    {
        using var body = JsonDocument.Parse(await request.Content!.ReadAsByteArrayAsync(ct));
        if (body.RootElement.TryGetProperty("appKey", out _) || body.RootElement.TryGetProperty("appSecret", out _))
            throw new Exception("Registration body must omit credentials");
        if (request.Headers.Contains("X-ReachAI-Registry-Enrollment-Token"))
        {
            EnrollmentCalls++;
            if (LoseEnrollmentResponse) throw new HttpRequestException("simulated lost response");
            return new HttpResponseMessage(System.Net.HttpStatusCode.OK)
            { Content = new StringContent("{\"projectCode\":\"orders\",\"appKey\":\"key\",\"appSecret\":\"secret\"}") };
        }
        var signature = ReachAiProtocol.RegistrySignature("orders", request.Headers.GetValues("X-ReachAI-Timestamp").Single(),
            request.Headers.GetValues("X-ReachAI-Nonce").Single(), "secret");
        if (request.Headers.GetValues("X-ReachAI-App-Key").Single() != "key"
            || request.Headers.GetValues("X-ReachAI-Signature").Single() != signature)
            throw new Exception("Registration must use the issued credentials for signing");
        SignedCalls++;
        return new HttpResponseMessage(System.Net.HttpStatusCode.OK) { Content = new StringContent("{\"projectCode\":\"orders\"}") };
    }
}
public sealed class CaptureHandler : HttpMessageHandler
{
    public string? Reply { get; set; }
    public string? LastPath { get; private set; }
    public byte[]? LastBody { get; private set; }
    public bool BodySignatureValid { get; private set; }
    protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct)
    {
        LastPath = request.RequestUri!.AbsolutePath;
        LastBody = await request.Content!.ReadAsByteArrayAsync(ct);
        if (Reply != null) return new HttpResponseMessage(System.Net.HttpStatusCode.OK) { Content = new StringContent(Reply) };
        if (LastPath.EndsWith("/instances/offline")) return new HttpResponseMessage(System.Net.HttpStatusCode.NoContent);
        if (LastPath.Contains("knowledge-ingress"))
        {
            var body = LastBody;
            var timestamp = request.Headers.GetValues("X-ReachAI-Timestamp").Single(); var nonce = request.Headers.GetValues("X-ReachAI-Nonce").Single();
            BodySignatureValid = request.Headers.GetValues("X-ReachAI-Signature").Single() == ReachAiProtocol.BodySignature("POST", LastPath, "orders", "key", timestamp, nonce, body, "secret");
            using var input = JsonDocument.Parse(body);
            object data = LastPath.Split('/').Last() switch {
                "search" => new { costMs = 0, results = Enumerable.Range(0, input.RootElement.GetProperty("topK").GetInt32())
                    .Select(i => new { bizId = i.ToString(), score = 1, sourceVersion="1", text="private" }) },
                "upsert" => new { received=1, accepted=1, unchanged=0, failed=0, items=new[] {new {bizId="A-100", revision=1, status="ACCEPTED"}} },
                _ => new {}
            };
            return new HttpResponseMessage(System.Net.HttpStatusCode.OK) { Content = new StringContent(JsonSerializer.Serialize(new { code=200, data })) };
        }
        if (LastPath.EndsWith("/capabilities/sync"))
        {
            using var sent = JsonDocument.Parse(LastBody);
            if (sent.RootElement.TryGetProperty("apply", out _))
                throw new InvalidOperationException("Capability reports must not specify admission policy");
            var count = sent.RootElement.GetProperty("capabilities").GetArrayLength();
            return new HttpResponseMessage(System.Net.HttpStatusCode.OK) { Content = new StringContent(JsonSerializer.Serialize(new { projectCode = "orders", syncId = "snapshot-1", received = count })) };
        }
        return new HttpResponseMessage(System.Net.HttpStatusCode.OK) { Content = new StringContent("{\"projectCode\":\"orders\"}") };
    }
}

public sealed class P2MockHandler : HttpMessageHandler
{
    public bool LastSignatureValid { get; private set; }
    protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct)
    {
        var path = request.RequestUri!.AbsolutePath;
        var body = request.Content is null ? Array.Empty<byte>() : await request.Content.ReadAsByteArrayAsync(ct);
        var ts = request.Headers.GetValues("X-ReachAI-Timestamp").Single();
        var nonce = request.Headers.GetValues("X-ReachAI-Nonce").Single();
        var sig = request.Headers.GetValues("X-ReachAI-Signature").Single();
        LastSignatureValid = sig == ReachAiProtocol.BodySignature(request.Method.Method, path, "orders", "key", ts, nonce, body, "secret");
        var bodyText = Encoding.UTF8.GetString(body);
        var payload = path switch
        {
            "/api/project-resources/orders/model/chat" => "{\"code\":200,\"data\":{\"content\":\"ok\"}}",
            "/api/project-resources/orders/store/put" => "{\"code\":200,\"data\":{\"namespacePath\":\"customer/cust_1024\",\"key\":\"prefs\",\"value\":{\"tier\":\"VIP\"}}}",
            "/api/project-resources/orders/store/get" when bodyText.Contains("\"missing\"") => "{\"code\":200,\"data\":{\"found\":false,\"item\":null}}",
            "/api/project-resources/orders/store/get" => "{\"code\":200,\"data\":{\"found\":true,\"item\":{\"key\":\"prefs\",\"value\":{\"tier\":\"VIP\"}}}}",
            "/api/project-workflows/orders/run" => "{\"code\":200,\"data\":{\"executionId\":\"wfexec_1\",\"status\":\"WAITING_INPUT\",\"waiting\":true}}",
            "/api/project-workflows/orders/executions/wfexec_1" => "{\"code\":200,\"data\":{\"executionId\":\"wfexec_1\",\"status\":\"COMPLETED\",\"success\":true}}",
            "/api/project-workflows/orders/executions/wfexec_1/checkpoints" => "{\"code\":200,\"data\":{\"items\":[{\"checkpointId\":\"wfcp_1\",\"stepIndex\":1}]}}",
            "/api/project-workflows/orders/executions/wfexec_1/feedback" => "{\"code\":200,\"data\":{\"feedbackId\":\"wffb_1\",\"key\":\"correctness\"}}",
            _ => "{\"code\":200,\"data\":{}}"
        };
        return new HttpResponseMessage(System.Net.HttpStatusCode.OK) { Content = new StringContent(payload) };
    }
}
