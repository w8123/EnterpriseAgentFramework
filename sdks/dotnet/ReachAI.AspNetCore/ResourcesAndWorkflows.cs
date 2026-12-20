using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace ReachAI.AspNetCore;

public sealed record ReachChatMessage(
    string Role,
    string? Content = null,
    string? ReasoningContent = null,
    JsonElement? ToolCalls = null,
    string? ToolCallId = null,
    string? Name = null,
    IReadOnlyList<string>? ImageUrls = null)
{
    public static ReachChatMessage System(string content) => new("system", content);
    public static ReachChatMessage User(string content, IReadOnlyList<string>? imageUrls = null) => new("user", content, ImageUrls: imageUrls);
    public static ReachChatMessage Assistant(string content) => new("assistant", content);
    public static ReachChatMessage ToolResult(string toolCallId, string? name, string content) => new("tool", content, ToolCallId: toolCallId, Name: name);
}

public sealed class ReachChatOptions
{
    public double? Temperature { get; init; }
    public double? TopP { get; init; }
    public int? MaxTokens { get; init; }
    public long? Seed { get; init; }
    public IReadOnlyList<string>? Stop { get; init; }
    public object? Tools { get; init; }
    public object? ToolChoice { get; init; }
    public string? ResponseFormat { get; init; }
    public object? JsonSchema { get; init; }
    public bool? StrictJsonSchema { get; init; }
    public int? SchemaRepairRetries { get; init; }
    public IReadOnlyList<string>? FallbackAliases { get; init; }
}

public sealed class ReachStorePutOptions
{
    public string? IndexText { get; init; }
    public string? EmbeddingAlias { get; init; }
    public int? TtlSeconds { get; init; }
}

public sealed class ReachStoreSearchOptions
{
    public IReadOnlyList<string>? NamespacePrefix { get; init; }
    public string? Query { get; init; }
    public IDictionary<string, object?>? Filter { get; init; }
    public string? EmbeddingAlias { get; init; }
    public int? Limit { get; init; }
}

public sealed class ReachWorkflowRunOptions
{
    public long? VersionId { get; init; }
    public string? Message { get; init; }
    public long? TimeoutMs { get; init; }
    public string? ActorId { get; init; }
    public string? IdempotencyKey { get; init; }
    public string? BusinessKey { get; init; }
    public string? CallbackUrl { get; init; }
    public string? CallbackSecret { get; init; }
    public string? WebhookFormat { get; init; }
    public string? ConversationId { get; init; }
    public IReadOnlyList<string>? InterruptBefore { get; init; }
    public IReadOnlyList<string>? InterruptAfter { get; init; }
}

public sealed class ReachWorkflowStateUpdateOptions
{
    public string? CheckpointId { get; init; }
    public string? AsNode { get; init; }
    public string? ResumeNodeId { get; init; }
    public string? ActorId { get; init; }
    public IDictionary<string, object?>? Values { get; init; }
    public IDictionary<string, object?>? ConversationVariables { get; init; }
    public IDictionary<string, object?>? NodeOutputs { get; init; }
    public bool ForkAndRun { get; init; }
    public bool AllowSideEffectReplay { get; init; }
    public IReadOnlyList<string>? InterruptBefore { get; init; }
    public IReadOnlyList<string>? InterruptAfter { get; init; }
}

public sealed class ReachWorkflowRecoverOptions
{
    public string? CheckpointId { get; init; }
    public string? ActorId { get; init; }
    public bool AllowSideEffectReplay { get; init; }
    public IReadOnlyList<string>? InterruptBefore { get; init; }
    public IReadOnlyList<string>? InterruptAfter { get; init; }
}

public sealed record ReachWorkflowFeedbackSubmission(
    string Key,
    double? Score = null,
    string? Value = null,
    string? Comment = null,
    string? Source = null,
    string? ActorId = null,
    IDictionary<string, object?>? Correction = null);

internal static class SignedProjectHttp
{
    private static readonly Regex AliasRegex = new(@"\A[a-z][a-z0-9_-]{0,63}\z", RegexOptions.CultureInvariant);
    private static readonly Regex ExecutionIdRegex = new(@"\A[A-Za-z0-9_-]{4,96}\z", RegexOptions.CultureInvariant);
    private static readonly Regex StoreSegmentRegex = new(@"\A[A-Za-z0-9_][A-Za-z0-9_.:-]{0,63}\z", RegexOptions.CultureInvariant);
    private static readonly Regex StoreKeyRegex = new(@"\A[A-Za-z0-9_][A-Za-z0-9_.:@-]{0,127}\z", RegexOptions.CultureInvariant);

    internal static string RequireAlias(string alias)
    {
        var trimmed = alias?.Trim() ?? "";
        if (!AliasRegex.IsMatch(trimmed)) throw new ArgumentException($"Invalid ReachAI resource alias: {alias}");
        return trimmed;
    }

    internal static string RequireExecutionId(string id)
    {
        var trimmed = id?.Trim() ?? "";
        if (!ExecutionIdRegex.IsMatch(trimmed)) throw new ArgumentException($"Invalid ReachAI execution/checkpoint id: {id}");
        return trimmed;
    }

    internal static string[] NormalizeNamespace(IEnumerable<string>? segments, bool allowEmpty)
    {
        if (segments is null)
        {
            if (allowEmpty) return [];
            throw new ArgumentException("Store namespace is required");
        }
        var list = segments.Select(s => s?.Trim() ?? "").ToArray();
        if (list.Length == 0)
        {
            if (allowEmpty) return [];
            throw new ArgumentException("Store namespace must not be empty");
        }
        if (list.Length > 6) throw new ArgumentException("Store namespace depth cannot exceed 6");
        foreach (var seg in list)
            if (!StoreSegmentRegex.IsMatch(seg) || seg.Contains(".."))
                throw new ArgumentException($"Invalid store namespace segment: {seg}");
        return list;
    }

    internal static string RequireStoreKey(string key)
    {
        var trimmed = key?.Trim() ?? "";
        if (!StoreKeyRegex.IsMatch(trimmed)) throw new ArgumentException($"Invalid store key: {key}");
        return trimmed;
    }

    internal static async Task<JsonElement> SendAsync(
        HttpClient http,
        string registryUrl,
        string projectCode,
        ReachAiCredentials credential,
        HttpMethod method,
        string path,
        object? payload,
        CancellationToken ct)
    {
        ReachAiRegistryClient.RequireCanonicalProjectCode(projectCode);
        var bytes = method == HttpMethod.Get
            ? Array.Empty<byte>()
            : JsonSerializer.SerializeToUtf8Bytes(payload ?? new { }, Wire.Json);
        using var request = new HttpRequestMessage(method, registryUrl.TrimEnd('/') + path);
        if (method != HttpMethod.Get)
        {
            request.Content = new ByteArrayContent(bytes);
            request.Content.Headers.ContentType = new MediaTypeHeaderValue("application/json");
        }
        var timestamp = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds().ToString();
        var nonce = Guid.NewGuid().ToString();
        var bodySha = Convert.ToHexStringLower(SHA256.HashData(bytes));
        var signature = ReachAiProtocol.BodySignature(
            method.Method, path, projectCode, credential.AppKey, timestamp, nonce, bytes, credential.AppSecret);
        request.Headers.Add("X-ReachAI-App-Key", credential.AppKey);
        request.Headers.Add("X-ReachAI-Timestamp", timestamp);
        request.Headers.Add("X-ReachAI-Nonce", nonce);
        request.Headers.Add("X-ReachAI-Body-SHA256", bodySha);
        request.Headers.Add("X-ReachAI-Signature", signature);

        using var response = await http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, ct);
        if (!response.IsSuccessStatusCode)
            throw new HttpRequestException("ReachAI signed project request failed", null, response.StatusCode);
        await using var stream = await response.Content.ReadAsStreamAsync(ct);
        using var buffer = new MemoryStream();
        var chunk = new byte[8192];
        int count;
        while ((count = await stream.ReadAsync(chunk, ct)) > 0)
        {
            if (buffer.Length + count > 8 * 1024 * 1024) throw new InvalidOperationException("ReachAI response too large");
            await buffer.WriteAsync(chunk.AsMemory(0, count), ct);
        }
        using var doc = JsonDocument.Parse(buffer.Length == 0 ? "{}"u8.ToArray() : buffer.ToArray());
        var root = doc.RootElement;
        if (root.ValueKind != JsonValueKind.Object
            || !root.TryGetProperty("code", out var code) || code.ToString() != "200"
            || !root.TryGetProperty("data", out var data))
            throw new InvalidOperationException("ReachAI application request failed");
        return data.Clone();
    }
}

public sealed class ReachAiResources
{
    private readonly ReachAiOptions options;
    private readonly HttpClient http;
    private readonly Func<ReachAiCredentials> credentialProvider;

    public ReachAiResources(ReachAiRegistryClient registry, ReachAiOptions options)
        : this(options, CreateDefaultHttp(), () => registry.Credentials) { }

    public ReachAiResources(ReachAiOptions options, HttpClient? http = null, Func<ReachAiCredentials>? credentialProvider = null)
    {
        this.options = options ?? throw new ArgumentNullException(nameof(options));
        this.http = http ?? CreateDefaultHttp();
        this.credentialProvider = credentialProvider ?? (() =>
            !string.IsNullOrWhiteSpace(options.AppKey) && !string.IsNullOrWhiteSpace(options.AppSecret)
                ? new ReachAiCredentials(options.AppKey, options.AppSecret)
                : throw new InvalidOperationException("ReachAI credentials unavailable"));
    }

    private static HttpClient CreateDefaultHttp() =>
        new(new HttpClientHandler { AllowAutoRedirect = false }) { Timeout = TimeSpan.FromSeconds(120) };

    private Task<JsonElement> InvokeAsync(string operation, object payload, CancellationToken ct) =>
        SignedProjectHttp.SendAsync(
            http,
            options.RegistryUrl,
            options.ProjectCode,
            credentialProvider(),
            HttpMethod.Post,
            $"/api/project-resources/{Uri.EscapeDataString(options.ProjectCode)}/{operation}",
            payload,
            ct);

    public Task<JsonElement> ListAvailableModelsAsync(CancellationToken ct = default) =>
        InvokeAsync("model/capabilities", new { }, ct);

    public async Task<string> UploadModelFileAsync(string modelAlias, byte[] data, string mimeType, CancellationToken ct = default)
    {
        var result = await InvokeAsync("model/files", new { alias = SignedProjectHttp.RequireAlias(modelAlias), mimeType, data }, ct);
        return result.GetProperty("fileRef").GetString() ?? throw new InvalidOperationException("Missing file reference");
    }

    public Task<JsonElement> OcrAsync(string modelAlias, string fileRef, CancellationToken ct = default) =>
        InvokeAsync("model/media", new { alias = SignedProjectHttp.RequireAlias(modelAlias), operation = "OCR", fileRef }, ct);

    public Task<JsonElement> TranscribeAsync(string modelAlias, string fileRef, CancellationToken ct = default) =>
        InvokeAsync("model/media", new { alias = SignedProjectHttp.RequireAlias(modelAlias), operation = "ASR", fileRef }, ct);

    public async Task<byte[]> SynthesizeSpeechAsync(string modelAlias, string text, string? voice = null, CancellationToken ct = default)
    {
        var result = await InvokeAsync("model/media", new { alias = SignedProjectHttp.RequireAlias(modelAlias), operation = "TTS", text, voice }, ct);
        return result.GetProperty("data").GetBytesFromBase64();
    }

    public async Task<string> GenerateAsync(string modelAlias, string prompt, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(prompt)) throw new ArgumentException("prompt is required");
        var data = await InvokeAsync("model/generate", new { alias = SignedProjectHttp.RequireAlias(modelAlias), prompt, format = "text" }, ct);
        return data.GetString() ?? "";
    }

    public Task<JsonElement> GenerateJsonAsync(string modelAlias, string prompt, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(prompt)) throw new ArgumentException("prompt is required");
        return InvokeAsync("model/generate", new { alias = SignedProjectHttp.RequireAlias(modelAlias), prompt, format = "json" }, ct);
    }

    public Task<JsonElement> ChatAsync(
        string modelAlias,
        IEnumerable<ReachChatMessage> messages,
        ReachChatOptions? chatOptions = null,
        CancellationToken ct = default)
    {
        var msgArray = (messages ?? throw new ArgumentNullException(nameof(messages))).Select(m =>
        {
            var dict = new Dictionary<string, object?> { ["role"] = m.Role };
            if (m.Content is not null) dict["content"] = m.Content;
            if (m.ReasoningContent is not null) dict["reasoningContent"] = m.ReasoningContent;
            if (m.ToolCalls is { } tc) dict["toolCalls"] = tc;
            if (m.ToolCallId is not null) dict["toolCallId"] = m.ToolCallId;
            if (m.Name is not null) dict["name"] = m.Name;
            if (m.ImageUrls is { Count: > 0 }) dict["imageUrls"] = m.ImageUrls;
            return dict;
        }).ToArray();
        if (msgArray.Length == 0) throw new ArgumentException("messages must not be empty");
        var body = new Dictionary<string, object?>
        {
            ["alias"] = SignedProjectHttp.RequireAlias(modelAlias),
            ["messages"] = msgArray,
        };
        if (chatOptions is not null)
        {
            if (chatOptions.Temperature is not null) body["temperature"] = chatOptions.Temperature;
            if (chatOptions.TopP is not null) body["topP"] = chatOptions.TopP;
            if (chatOptions.MaxTokens is not null) body["maxTokens"] = chatOptions.MaxTokens;
            if (chatOptions.Seed is not null) body["seed"] = chatOptions.Seed;
            if (chatOptions.Stop is { Count: > 0 }) body["stop"] = chatOptions.Stop;
            if (chatOptions.Tools is not null) body["tools"] = chatOptions.Tools;
            if (chatOptions.ToolChoice is not null) body["toolChoice"] = chatOptions.ToolChoice;
            if (!string.IsNullOrWhiteSpace(chatOptions.ResponseFormat)) body["responseFormat"] = chatOptions.ResponseFormat;
            if (chatOptions.JsonSchema is not null) body["jsonSchema"] = chatOptions.JsonSchema;
            if (chatOptions.StrictJsonSchema is not null) body["strictJsonSchema"] = chatOptions.StrictJsonSchema;
            if (chatOptions.SchemaRepairRetries is not null) body["schemaRepairRetries"] = chatOptions.SchemaRepairRetries;
            if (chatOptions.FallbackAliases is { Count: > 0 })
                body["fallbackAliases"] = chatOptions.FallbackAliases.Select(SignedProjectHttp.RequireAlias).ToArray();
        }
        return InvokeAsync("model/chat", body, ct);
    }

    public Task<JsonElement> EmbedAsync(
        string modelAlias,
        IEnumerable<string> texts,
        IEnumerable<string>? fallbackAliases = null,
        CancellationToken ct = default)
    {
        var arr = (texts ?? throw new ArgumentNullException(nameof(texts))).ToArray();
        if (arr.Length == 0) throw new ArgumentException("texts must not be empty");
        var body = new Dictionary<string, object?>
        {
            ["alias"] = SignedProjectHttp.RequireAlias(modelAlias),
            ["texts"] = arr,
        };
        if (fallbackAliases is not null)
        {
            var fb = fallbackAliases.Where(a => !string.IsNullOrWhiteSpace(a)).Select(SignedProjectHttp.RequireAlias).ToArray();
            if (fb.Length > 0) body["fallbackAliases"] = fb;
        }
        return InvokeAsync("model/embed", body, ct);
    }

    public Task<JsonElement> RerankAsync(
        string modelAlias,
        string query,
        IEnumerable<string> documents,
        int? topN = null,
        IEnumerable<string>? fallbackAliases = null,
        CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(query)) throw new ArgumentException("query is required");
        var docs = (documents ?? throw new ArgumentNullException(nameof(documents))).ToArray();
        if (docs.Length == 0) throw new ArgumentException("documents must not be empty");
        var body = new Dictionary<string, object?>
        {
            ["alias"] = SignedProjectHttp.RequireAlias(modelAlias),
            ["query"] = query,
            ["documents"] = docs,
        };
        if (topN is not null) body["topN"] = topN;
        if (fallbackAliases is not null)
        {
            var fb = fallbackAliases.Where(a => !string.IsNullOrWhiteSpace(a)).Select(SignedProjectHttp.RequireAlias).ToArray();
            if (fb.Length > 0) body["fallbackAliases"] = fb;
        }
        return InvokeAsync("model/rerank", body, ct);
    }

    public Task<JsonElement> SearchKnowledgeAsync(
        string knowledgeAlias,
        string query,
        int topK = 5,
        IEnumerable<string>? queries = null,
        int? contextWindowChunks = null,
        CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(query)) throw new ArgumentException("query is required");
        var body = new Dictionary<string, object?>
        {
            ["alias"] = SignedProjectHttp.RequireAlias(knowledgeAlias),
            ["query"] = query,
            ["topK"] = topK,
        };
        if (queries is not null)
        {
            var extra = queries.Where(q => !string.IsNullOrWhiteSpace(q)).Select(q => q.Trim()).ToArray();
            if (extra.Length > 0) body["queries"] = extra;
        }
        if (contextWindowChunks is not null) body["contextWindowChunks"] = contextWindowChunks;
        return InvokeAsync("knowledge/search", body, ct);
    }

    public Task<JsonElement> GetPromptAsync(string promptKey, int? version = null, string? label = null, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(promptKey)) throw new ArgumentException("promptKey is required");
        var body = new Dictionary<string, object?> { ["promptKey"] = promptKey.Trim() };
        if (version is not null) body["version"] = version;
        if (!string.IsNullOrWhiteSpace(label)) body["label"] = label.Trim();
        return InvokeAsync("prompts/get", body, ct);
    }

    public Task<JsonElement> RenderPromptAsync(
        string promptKey,
        IDictionary<string, object?>? variables = null,
        int? version = null,
        string? label = null,
        CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(promptKey)) throw new ArgumentException("promptKey is required");
        var body = new Dictionary<string, object?> { ["promptKey"] = promptKey.Trim() };
        if (variables is not null) body["variables"] = variables;
        if (version is not null) body["version"] = version;
        if (!string.IsNullOrWhiteSpace(label)) body["label"] = label.Trim();
        return InvokeAsync("prompts/render", body, ct);
    }

    public Task<JsonElement> StorePutAsync(
        IEnumerable<string> namespaceSegments,
        string key,
        object value,
        ReachStorePutOptions? putOptions = null,
        CancellationToken ct = default)
    {
        ArgumentNullException.ThrowIfNull(value);
        var body = new Dictionary<string, object?>
        {
            ["namespace"] = SignedProjectHttp.NormalizeNamespace(namespaceSegments, false),
            ["key"] = SignedProjectHttp.RequireStoreKey(key),
            ["value"] = value,
        };
        if (putOptions is not null)
        {
            if (putOptions.IndexText is not null) body["indexText"] = putOptions.IndexText;
            if (!string.IsNullOrWhiteSpace(putOptions.EmbeddingAlias))
                body["embeddingAlias"] = SignedProjectHttp.RequireAlias(putOptions.EmbeddingAlias);
            if (putOptions.TtlSeconds is not null) body["ttlSeconds"] = putOptions.TtlSeconds;
        }
        return InvokeAsync("store/put", body, ct);
    }

    public async Task<JsonElement?> StoreGetAsync(IEnumerable<string> namespaceSegments, string key, CancellationToken ct = default)
    {
        var data = await InvokeAsync("store/get", new
        {
            @namespace = SignedProjectHttp.NormalizeNamespace(namespaceSegments, false),
            key = SignedProjectHttp.RequireStoreKey(key),
        }, ct);
        if (data.TryGetProperty("found", out var found) && found.ValueKind == JsonValueKind.True
            && data.TryGetProperty("item", out var item) && item.ValueKind == JsonValueKind.Object)
            return item.Clone();
        return null;
    }

    public async Task<bool> StoreDeleteAsync(IEnumerable<string> namespaceSegments, string key, CancellationToken ct = default)
    {
        var data = await InvokeAsync("store/delete", new
        {
            @namespace = SignedProjectHttp.NormalizeNamespace(namespaceSegments, false),
            key = SignedProjectHttp.RequireStoreKey(key),
        }, ct);
        return data.TryGetProperty("deleted", out var deleted) && deleted.ValueKind == JsonValueKind.True;
    }

    public Task<JsonElement> StoreSearchAsync(ReachStoreSearchOptions? searchOptions = null, CancellationToken ct = default)
    {
        var body = new Dictionary<string, object?>();
        if (searchOptions is not null)
        {
            var prefix = SignedProjectHttp.NormalizeNamespace(searchOptions.NamespacePrefix, true);
            if (prefix.Length > 0) body["namespacePrefix"] = prefix;
            if (!string.IsNullOrWhiteSpace(searchOptions.Query)) body["query"] = searchOptions.Query.Trim();
            if (searchOptions.Filter is { Count: > 0 }) body["filter"] = searchOptions.Filter;
            if (!string.IsNullOrWhiteSpace(searchOptions.EmbeddingAlias))
                body["embeddingAlias"] = SignedProjectHttp.RequireAlias(searchOptions.EmbeddingAlias);
            if (searchOptions.Limit is not null) body["limit"] = searchOptions.Limit;
        }
        return InvokeAsync("store/search", body, ct);
    }

    public Task<JsonElement> StoreNamespacesAsync(
        IEnumerable<string>? prefix = null,
        int? maxDepth = null,
        int? limit = null,
        CancellationToken ct = default)
    {
        var body = new Dictionary<string, object?>();
        var nsPrefix = SignedProjectHttp.NormalizeNamespace(prefix, true);
        if (nsPrefix.Length > 0) body["prefix"] = nsPrefix;
        if (maxDepth is not null) body["maxDepth"] = maxDepth;
        if (limit is not null) body["limit"] = limit;
        return InvokeAsync("store/namespaces", body, ct);
    }
}

public sealed class ReachWorkflowClient
{
    private readonly ReachAiOptions options;
    private readonly HttpClient http;
    private readonly Func<ReachAiCredentials> credentialProvider;

    public ReachWorkflowClient(ReachAiRegistryClient registry, ReachAiOptions options)
        : this(options, CreateDefaultHttp(), () => registry.Credentials) { }

    public ReachWorkflowClient(ReachAiOptions options, HttpClient? http = null, Func<ReachAiCredentials>? credentialProvider = null)
    {
        this.options = options ?? throw new ArgumentNullException(nameof(options));
        this.http = http ?? CreateDefaultHttp();
        this.credentialProvider = credentialProvider ?? (() =>
            !string.IsNullOrWhiteSpace(options.AppKey) && !string.IsNullOrWhiteSpace(options.AppSecret)
                ? new ReachAiCredentials(options.AppKey, options.AppSecret)
                : throw new InvalidOperationException("ReachAI credentials unavailable"));
    }

    private static HttpClient CreateDefaultHttp() =>
        new(new HttpClientHandler { AllowAutoRedirect = false }) { Timeout = TimeSpan.FromSeconds(120) };

    private Task<JsonElement> RequestAsync(HttpMethod method, string suffix, object? payload, CancellationToken ct) =>
        SignedProjectHttp.SendAsync(
            http,
            options.RegistryUrl,
            options.ProjectCode,
            credentialProvider(),
            method,
            $"/api/project-workflows/{Uri.EscapeDataString(options.ProjectCode)}{suffix}",
            payload,
            ct);

    private static Dictionary<string, object?> BuildRunBody(string workflowCode, object? inputs, ReachWorkflowRunOptions? opts)
    {
        if (string.IsNullOrWhiteSpace(workflowCode)) throw new ArgumentException("workflowCode is required");
        var body = new Dictionary<string, object?> { ["workflowCode"] = workflowCode.Trim() };
        if (inputs is not null) body["inputs"] = inputs;
        if (opts is not null)
        {
            if (opts.VersionId is not null) body["versionId"] = opts.VersionId;
            if (!string.IsNullOrWhiteSpace(opts.Message)) body["message"] = opts.Message.Trim();
            if (opts.TimeoutMs is not null) body["timeoutMs"] = opts.TimeoutMs;
            if (!string.IsNullOrWhiteSpace(opts.ActorId)) body["actorId"] = opts.ActorId.Trim();
            if (!string.IsNullOrWhiteSpace(opts.IdempotencyKey)) body["idempotencyKey"] = opts.IdempotencyKey.Trim();
            if (!string.IsNullOrWhiteSpace(opts.BusinessKey)) body["businessKey"] = opts.BusinessKey.Trim();
            if (!string.IsNullOrWhiteSpace(opts.CallbackUrl)) body["callbackUrl"] = opts.CallbackUrl.Trim();
            if (!string.IsNullOrWhiteSpace(opts.CallbackSecret)) body["callbackSecret"] = opts.CallbackSecret.Trim();
            if (!string.IsNullOrWhiteSpace(opts.WebhookFormat)) body["webhookFormat"] = opts.WebhookFormat.Trim();
            if (!string.IsNullOrWhiteSpace(opts.ConversationId)) body["conversationId"] = opts.ConversationId.Trim();
            if (opts.InterruptBefore is { Count: > 0 }) body["interruptBefore"] = opts.InterruptBefore;
            if (opts.InterruptAfter is { Count: > 0 }) body["interruptAfter"] = opts.InterruptAfter;
        }
        return body;
    }

    public Task<JsonElement> RunAsync(string workflowCode, object? inputs = null, ReachWorkflowRunOptions? runOptions = null, CancellationToken ct = default) =>
        RequestAsync(HttpMethod.Post, "/run", BuildRunBody(workflowCode, inputs, runOptions), ct);

    public Task<JsonElement> StartAsync(string workflowCode, object? inputs = null, ReachWorkflowRunOptions? runOptions = null, CancellationToken ct = default) =>
        RequestAsync(HttpMethod.Post, "/start", BuildRunBody(workflowCode, inputs, runOptions), ct);

    public Task<JsonElement> GetAsync(string executionId, CancellationToken ct = default) =>
        RequestAsync(HttpMethod.Get, $"/executions/{SignedProjectHttp.RequireExecutionId(executionId)}", null, ct);

    public Task<JsonElement> ListByBusinessKeyAsync(string businessKey, int limit = 20, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(businessKey)) throw new ArgumentException("businessKey is required");
        return RequestAsync(HttpMethod.Post, "/executions/query", new { businessKey = businessKey.Trim(), limit = Math.Clamp(limit, 1, 100) }, ct);
    }

    public Task<JsonElement> GetTraceAsync(string executionId, CancellationToken ct = default) =>
        RequestAsync(HttpMethod.Get, $"/executions/{SignedProjectHttp.RequireExecutionId(executionId)}/trace", null, ct);

    public Task<JsonElement> ListCheckpointsAsync(string executionId, CancellationToken ct = default) =>
        RequestAsync(HttpMethod.Get, $"/executions/{SignedProjectHttp.RequireExecutionId(executionId)}/checkpoints", null, ct);

    public Task<JsonElement> GetCheckpointAsync(string executionId, string checkpointId, CancellationToken ct = default) =>
        RequestAsync(HttpMethod.Get, $"/executions/{SignedProjectHttp.RequireExecutionId(executionId)}/checkpoints/{SignedProjectHttp.RequireExecutionId(checkpointId)}", null, ct);

    public Task<JsonElement> UpdateStateAsync(string executionId, ReachWorkflowStateUpdateOptions? stateOptions = null, CancellationToken ct = default)
    {
        var opts = stateOptions ?? new ReachWorkflowStateUpdateOptions();
        var body = new Dictionary<string, object?>
        {
            ["forkAndRun"] = opts.ForkAndRun,
            ["allowSideEffectReplay"] = opts.AllowSideEffectReplay,
        };
        if (!string.IsNullOrWhiteSpace(opts.CheckpointId)) body["checkpointId"] = opts.CheckpointId;
        if (!string.IsNullOrWhiteSpace(opts.AsNode)) body["asNode"] = opts.AsNode;
        if (!string.IsNullOrWhiteSpace(opts.ResumeNodeId)) body["resumeNodeId"] = opts.ResumeNodeId;
        if (!string.IsNullOrWhiteSpace(opts.ActorId)) body["actorId"] = opts.ActorId;
        if (opts.Values is not null) body["values"] = opts.Values;
        if (opts.ConversationVariables is not null) body["conversationVariables"] = opts.ConversationVariables;
        if (opts.NodeOutputs is not null) body["nodeOutputs"] = opts.NodeOutputs;
        if (opts.InterruptBefore is { Count: > 0 }) body["interruptBefore"] = opts.InterruptBefore;
        if (opts.InterruptAfter is { Count: > 0 }) body["interruptAfter"] = opts.InterruptAfter;
        return RequestAsync(HttpMethod.Post, $"/executions/{SignedProjectHttp.RequireExecutionId(executionId)}/state", body, ct);
    }

    public Task<JsonElement> RecoverAsync(string executionId, ReachWorkflowRecoverOptions? recoverOptions = null, CancellationToken ct = default)
    {
        var opts = recoverOptions ?? new ReachWorkflowRecoverOptions();
        var body = new Dictionary<string, object?> { ["allowSideEffectReplay"] = opts.AllowSideEffectReplay };
        if (!string.IsNullOrWhiteSpace(opts.CheckpointId)) body["checkpointId"] = opts.CheckpointId;
        if (!string.IsNullOrWhiteSpace(opts.ActorId)) body["actorId"] = opts.ActorId;
        if (opts.InterruptBefore is { Count: > 0 }) body["interruptBefore"] = opts.InterruptBefore;
        if (opts.InterruptAfter is { Count: > 0 }) body["interruptAfter"] = opts.InterruptAfter;
        return RequestAsync(HttpMethod.Post, $"/executions/{SignedProjectHttp.RequireExecutionId(executionId)}/recover", body, ct);
    }

    public Task<JsonElement> SignalAsync(
        string executionId,
        string action = "submit",
        object? values = null,
        string? message = null,
        string? idempotencyKey = null,
        string? actorId = null,
        CancellationToken ct = default)
    {
        var body = new Dictionary<string, object?> { ["action"] = string.IsNullOrWhiteSpace(action) ? "submit" : action.Trim() };
        if (values is not null) body["values"] = values;
        if (!string.IsNullOrWhiteSpace(message)) body["message"] = message;
        if (!string.IsNullOrWhiteSpace(idempotencyKey)) body["idempotencyKey"] = idempotencyKey;
        if (!string.IsNullOrWhiteSpace(actorId)) body["actorId"] = actorId;
        return RequestAsync(HttpMethod.Post, $"/executions/{SignedProjectHttp.RequireExecutionId(executionId)}/signal", body, ct);
    }

    public Task<JsonElement> CancelAsync(string executionId, CancellationToken ct = default) =>
        RequestAsync(HttpMethod.Post, $"/executions/{SignedProjectHttp.RequireExecutionId(executionId)}/cancel", new { }, ct);

    public Task<JsonElement> SubmitFeedbackAsync(string executionId, ReachWorkflowFeedbackSubmission submission, CancellationToken ct = default)
    {
        ArgumentNullException.ThrowIfNull(submission);
        if (string.IsNullOrWhiteSpace(submission.Key)) throw new ArgumentException("feedback key is required");
        var body = new Dictionary<string, object?> { ["key"] = submission.Key.Trim() };
        if (submission.Score is not null) body["score"] = submission.Score;
        if (submission.Value is not null) body["value"] = submission.Value;
        if (submission.Comment is not null) body["comment"] = submission.Comment;
        if (submission.Source is not null) body["source"] = submission.Source;
        if (submission.ActorId is not null) body["actorId"] = submission.ActorId;
        if (submission.Correction is not null) body["correction"] = submission.Correction;
        return RequestAsync(HttpMethod.Post, $"/executions/{SignedProjectHttp.RequireExecutionId(executionId)}/feedback", body, ct);
    }

    public Task<JsonElement> ListFeedbackAsync(string executionId, CancellationToken ct = default) =>
        RequestAsync(HttpMethod.Get, $"/executions/{SignedProjectHttp.RequireExecutionId(executionId)}/feedback", null, ct);

    public Task<JsonElement> AppendClientSpansAsync(string executionId, IEnumerable<object> spans, CancellationToken ct = default)
    {
        var arr = (spans ?? throw new ArgumentNullException(nameof(spans))).ToArray();
        if (arr.Length is 0 or > 64) throw new ArgumentException("spans must contain 1..64 items");
        return RequestAsync(HttpMethod.Post, $"/executions/{SignedProjectHttp.RequireExecutionId(executionId)}/spans", new { spans = arr }, ct);
    }
}
