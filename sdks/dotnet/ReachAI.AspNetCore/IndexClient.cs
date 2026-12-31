using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace ReachAI.AspNetCore;

public sealed class ReachAiBusinessIndexClient
{
    private static readonly HttpClient DirectHttp = new(new HttpClientHandler { AllowAutoRedirect = false, UseCookies = false })
        { Timeout = TimeSpan.FromSeconds(30) };
    private readonly string project;
    private readonly Func<string, object, CancellationToken, Task<JsonElement>> post;

    public ReachAiBusinessIndexClient(ReachAiRegistryClient registry, ReachAiOptions options)
    {
        project = options.ProjectCode;
        post = async (path, body, ct) =>
        {
            var envelope = await registry.PostAsync(path, body, false, true, ct, projectOnly: true);
            if (!SignedProjectHttp.IsSuccess(envelope)
                || !envelope.TryGetProperty("data", out var data)) throw new InvalidOperationException("Invalid business index response");
            return data;
        };
    }

    /// <summary>Sign directly with existing project credentials. No registration, storage or background services.</summary>
    public static ReachAiBusinessIndexClient WithCredentials(ReachAiOptions options) => new(options, DirectHttp);

    internal ReachAiBusinessIndexClient(ReachAiOptions options, HttpClient http)
    {
        ArgumentNullException.ThrowIfNull(options);
        if (!Uri.TryCreate(options.RegistryUrl, UriKind.Absolute, out var endpoint)
            || endpoint.Scheme is not ("https" or "http") || endpoint.UserInfo.Length != 0
            || endpoint.Query.Length != 0 || endpoint.Fragment.Length != 0)
            throw new ArgumentException("Expected an HTTP(S) registry URL without credentials, query or fragment");
        ReachAiRegistryClient.RequireCanonicalProjectCode(options.ProjectCode);
        if (string.IsNullOrWhiteSpace(options.AppKey) || string.IsNullOrWhiteSpace(options.AppSecret)
            || !string.IsNullOrWhiteSpace(options.EnrollmentToken))
            throw new ArgumentException("Expected existing project credentials without an enrollment token");
        project = options.ProjectCode;
        var credential = new ReachAiCredentials(options.AppKey, options.AppSecret);
        post = (path, body, ct) => SignedProjectHttp.SendAsync(http, endpoint.AbsoluteUri, project, credential,
            HttpMethod.Post, path, body, ct);
    }

    public BusinessIndex Index(string code) => new(post, project, code);
}

public sealed record IndexCandidate(string BizId, double Score, string SourceVersion);
public sealed record IndexPage(IReadOnlyList<object> Items, string? NextCursor);
public sealed class IndexWriteException(JsonElement receipt) : InvalidOperationException("Business index write rejected or incomplete")
{
    public JsonElement Receipt { get; } = receipt;
}

public sealed class BusinessIndex
{
    private readonly Func<string, object, CancellationToken, Task<JsonElement>> post;
    private readonly string path;
    private readonly string code;
    internal BusinessIndex(Func<string, object, CancellationToken, Task<JsonElement>> post, string project, string code)
    {
        if (!Regex.IsMatch(project, @"^[a-z0-9][a-z0-9_-]{0,95}\z") || !Regex.IsMatch(code, @"^[A-Za-z][A-Za-z0-9_]{1,62}\z"))
            throw new ArgumentException("Invalid business index path");
        this.post = post;
        this.code = code;
        path = $"/api/knowledge-ingress/projects/{project}/biz-index/{code}/";
    }

    private async Task<JsonElement> Send(string operation, object body, CancellationToken ct)
    {
        var data = await post(path + operation, body, ct);
        if (data.ValueKind != JsonValueKind.Object)
            throw new InvalidOperationException("Invalid business index response");
        return data;
    }

    private static JsonObject Body(object value) =>
        JsonSerializer.SerializeToNode(value, Wire.Json)?.AsObject() ?? throw new ArgumentNullException(nameof(value));
    private static string? Text(JsonElement row, string key) =>
        row.TryGetProperty(key, out var value) && value.ValueKind == JsonValueKind.String && !string.IsNullOrWhiteSpace(value.GetString())
            ? value.GetString() : null;
    private static long Number(JsonElement row, string key) =>
        row.TryGetProperty(key, out var value) && value.ValueKind == JsonValueKind.Number && value.TryGetInt64(out var n) ? n : -1;

    public async Task<JsonElement> DeclareAsync(object definition, CancellationToken ct = default)
    {
        var body = Body(definition);
        if (body["fieldSchema"] is JsonObject fields) body["fieldSchema"] = fields.ToJsonString(Wire.Json);
        var response = await Send("declare", body, ct);
        if (Text(response, "indexCode") != code || Text(response, "status") is not ("ACTIVE" or "PENDING" or "CONFLICT"))
            throw new InvalidOperationException("Invalid declaration response");
        return response;
    }

    public Task<JsonElement> UpsertAsync(object record, CancellationToken ct = default) => Write("upsert", [record], ct);
    public Task<JsonElement> BatchUpsertAsync(IEnumerable<object> items, CancellationToken ct = default) => Write("batch", items, ct);
    public Task<JsonElement> DeleteAsync(string bizId, long revision, CancellationToken ct = default) =>
        Write("delete", [new { bizId, revision }], ct);

    private async Task<JsonElement> Write(string op, IEnumerable<object> source, CancellationToken ct)
    {
        var records = source.Take(501).Select(x => JsonSerializer.SerializeToElement(x, Wire.Json)).ToArray();
        if (records.Length is < 1 or > 500 || records.Any(x => x.ValueKind != JsonValueKind.Object ||
            Text(x, "bizId") == null || Number(x, "revision") < 1 ||
            (op != "delete" && (!x.TryGetProperty("fields", out var fields) || fields.ValueKind != JsonValueKind.Object))))
            throw new ArgumentException("Expected 1..500 records with bizId, revision and upsert fields");
        var data = await Send(op, op == "batch" ? new { items = records } : records[0], ct);
        if (!data.TryGetProperty("items", out var items) || items.ValueKind != JsonValueKind.Array || items.GetArrayLength() != records.Length)
            throw new IndexWriteException(data);
        int accepted = 0;
        for (int i = 0; i < records.Length; i++)
        {
            var row = items[i];
            if (row.ValueKind != JsonValueKind.Object || Text(row, "bizId") != Text(records[i], "bizId")
                || Number(row, "revision") != Number(records[i], "revision")) throw new IndexWriteException(data);
            if (Text(row, "status") == "ACCEPTED") accepted++;
            else if (Text(row, "status") != "UNCHANGED") throw new IndexWriteException(data);
        }
        if (Number(data, "received") != records.Length || Number(data, "accepted") != accepted ||
            Number(data, "unchanged") != records.Length - accepted || Number(data, "failed") != 0)
            throw new IndexWriteException(data);
        return data;
    }

    public Task<JsonElement> DeliverAsync(object change, CancellationToken ct = default)
    {
        var body = JsonSerializer.SerializeToElement(change, Wire.Json);
        var record = body.GetProperty("record");
        return Text(body, "operation") switch
        {
            "UPSERT" => UpsertAsync(record, ct),
            "DELETE" => DeleteAsync(Text(record, "bizId")!, Number(record, "revision"), ct),
            _ => throw new ArgumentException("Expected UPSERT or DELETE")
        };
    }

    public async Task<long> InitializeAsync(string? cursor, Func<string?, CancellationToken, Task<IndexPage>> loadPage,
        Func<string, CancellationToken, Task> checkpoint, CancellationToken ct = default)
    {
        long count = 0;
        var seen = new HashSet<string?> { cursor };
        while (true)
        {
            ct.ThrowIfCancellationRequested();
            var page = await loadPage(cursor, ct);
            if (page.Items.Count == 0) return count;
            if (string.IsNullOrWhiteSpace(page.NextCursor) || !seen.Add(page.NextCursor))
                throw new ArgumentException("Page cursor did not advance");
            await BatchUpsertAsync(page.Items, ct);
            await checkpoint(page.NextCursor, ct);
            cursor = page.NextCursor;
            count += page.Items.Count;
        }
    }

    public Task<IReadOnlyList<JsonElement>> StatusAsync(params string[] ids) => StatusAsync(ids, default);
    public async Task<IReadOnlyList<JsonElement>> StatusAsync(IReadOnlyList<string> bizIds, CancellationToken ct)
    {
        if (bizIds.Count is < 1 or > 100 || bizIds.Any(string.IsNullOrWhiteSpace)) throw new ArgumentException("Expected 1..100 IDs");
        var items = (await Send("status", new { bizIds }, ct)).GetProperty("items").EnumerateArray().ToList();
        if (items.Count != bizIds.Count) throw new InvalidOperationException("Incomplete index status");
        for (int i = 0; i < items.Count; i++)
        {
            var status = Text(items[i], "status");
            if (Text(items[i], "bizId") != bizIds[i] || status is not ("PENDING" or "READY" or "FAILED" or "DELETED" or "MISSING")
                || (status != "MISSING" && Number(items[i], "revision") < 1)) throw new InvalidOperationException("Invalid index status");
        }
        return items;
    }

    public Task<IReadOnlyList<IndexCandidate>> SimilarAsync(string similarBizId, int topK = 10, CancellationToken ct = default) =>
        SearchAsync(new { similarBizId, topK }, ct);

    public async Task<IReadOnlyList<IndexCandidate>> SearchAsync(object query, CancellationToken ct = default)
    {
        var body = Body(query);
        var limit = body["topK"]?.GetValue<int>() ?? 10;
        if (limit is < 1 or > 50 || string.IsNullOrWhiteSpace(body["query"]?.GetValue<string>()) ==
            string.IsNullOrWhiteSpace(body["similarBizId"]?.GetValue<string>()))
            throw new ArgumentException("Expected query or similarBizId and topK in 1..50");
        body["topK"] = limit;
        var response = await Send("search", body, ct);
        var hits = response.GetProperty("results");
        if (Number(response, "costMs") < 0 || hits.GetArrayLength() > limit) throw new InvalidOperationException("Invalid search response");
        return hits.EnumerateArray().Select(hit =>
        {
            if (Text(hit, "bizId") is not string id || Text(hit, "sourceVersion") is not string version
                || !hit.GetProperty("score").TryGetDouble(out var score) || !double.IsFinite(score))
                throw new InvalidOperationException("Invalid index candidate");
            return new IndexCandidate(id, score, version);
        }).ToList();
    }

    public async Task<IReadOnlyList<T>> SearchVisibleAsync<T>(object query,
        Func<IReadOnlyList<string>, CancellationToken, Task<IReadOnlyDictionary<string, T>>> loadVisible, CancellationToken ct = default)
    {
        var body = Body(query);
        var target = body["topK"]?.GetValue<int>() ?? 10;
        var seen = new HashSet<string>();
        var rows = new List<T>();
        for (int round = 0, limit = target; round < 3; round++, limit = Math.Min(50, limit * 2))
        {
            body["topK"] = limit;
            var hits = await SearchAsync(body, ct);
            var ids = hits.Select(h => h.BizId).Where(seen.Add).ToList();
            if (ids.Count > 0)
            {
                var batch = await loadVisible(ids.AsReadOnly(), ct);
                foreach (var id in ids)
                {
                    if (batch.TryGetValue(id, out var row) && row is not null) rows.Add(row);
                    if (rows.Count == target) return rows;
                }
            }
            if (hits.Count < limit || limit == 50) break;
        }
        return rows;
    }
}
