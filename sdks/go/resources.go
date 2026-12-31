package reachai

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"time"
)

var (
	resourceAliasPattern = regexp.MustCompile(`^[a-z][a-z0-9_-]{0,63}$`)
	executionIDPattern   = regexp.MustCompile(`^[A-Za-z0-9_-]{4,96}$`)
	storeSegmentPattern  = regexp.MustCompile(`^[A-Za-z0-9_][A-Za-z0-9_.:-]{0,63}$`)
	storeKeyPattern      = regexp.MustCompile(`^[A-Za-z0-9_][A-Za-z0-9_.:@-]{0,127}$`)
)

func addFallbackAliases(body map[string]any, fallbackAliases []string) error {
	if len(fallbackAliases) > 0 {
		fb := make([]string, 0, len(fallbackAliases))
		for _, a := range fallbackAliases {
			clean, err := requireAlias(a)
			if err != nil {
				return err
			}
			fb = append(fb, clean)
		}
		body["fallbackAliases"] = fb
	}
	return nil
}

func requireAlias(alias string) (string, error) {
	trimmed := strings.TrimSpace(alias)
	if !resourceAliasPattern.MatchString(trimmed) {
		return "", fmt.Errorf("invalid ReachAI resource alias: %q", alias)
	}
	return trimmed, nil
}

func requireExecutionID(id string) (string, error) {
	trimmed := strings.TrimSpace(id)
	if !executionIDPattern.MatchString(trimmed) {
		return "", fmt.Errorf("invalid ReachAI execution or checkpoint id: %q", id)
	}
	return trimmed, nil
}

func normalizeStoreNamespace(namespace []string, allowEmpty bool) ([]string, error) {
	if len(namespace) == 0 {
		if allowEmpty {
			return nil, nil
		}
		return nil, errors.New("store namespace is required")
	}
	if len(namespace) > 6 {
		return nil, errors.New("store namespace depth cannot exceed 6")
	}
	out := make([]string, 0, len(namespace))
	for _, part := range namespace {
		seg := strings.TrimSpace(part)
		if !storeSegmentPattern.MatchString(seg) || strings.Contains(seg, "..") {
			return nil, fmt.Errorf("invalid store namespace segment: %q", part)
		}
		out = append(out, seg)
	}
	return out, nil
}

func requireStoreKey(key string) (string, error) {
	trimmed := strings.TrimSpace(key)
	if !storeKeyPattern.MatchString(trimmed) {
		return "", fmt.Errorf("invalid store key: %q", key)
	}
	return trimmed, nil
}

func signedProjectRequest(
	ctx context.Context,
	httpClient *http.Client,
	registryURL, projectCode, appKey, appSecret, method, path string,
	payload any,
) (any, error) {
	var raw []byte
	var err error
	if method == http.MethodGet {
		raw = []byte{}
	} else {
		if payload == nil {
			payload = map[string]any{}
		}
		raw, err = json.Marshal(payload)
		if err != nil {
			return nil, err
		}
	}
	var bodyReader io.Reader
	if method != http.MethodGet {
		bodyReader = bytes.NewReader(raw)
	}
	req, err := http.NewRequestWithContext(ctx, method, strings.TrimRight(registryURL, "/")+path, bodyReader)
	if err != nil {
		return nil, err
	}
	if method != http.MethodGet {
		req.Header.Set("Content-Type", "application/json")
	}
	nonce, err := uuid()
	if err != nil {
		return nil, err
	}
	ts := strconv.FormatInt(time.Now().UnixMilli(), 10)
	hash := sha256.Sum256(raw)
	sig, err := BodySignature(method, path, projectCode, appKey, ts, nonce, raw, appSecret)
	if err != nil {
		return nil, err
	}
	req.Header.Set("X-ReachAI-App-Key", appKey)
	req.Header.Set("X-ReachAI-Timestamp", ts)
	req.Header.Set("X-ReachAI-Nonce", nonce)
	req.Header.Set("X-ReachAI-Body-SHA256", hex.EncodeToString(hash[:]))
	req.Header.Set("X-ReachAI-Signature", sig)

	res, err := httpClient.Do(req)
	if err != nil {
		return nil, errors.New("ReachAI signed project request failed")
	}
	defer res.Body.Close()
	if res.StatusCode < 200 || res.StatusCode >= 300 {
		return nil, fmt.Errorf("ReachAI HTTP %d", res.StatusCode)
	}
	limit := 1024 * 1024
	if strings.HasSuffix(path, "/model/media") {
		limit = 16 * 1024 * 1024
	}
	b, err := io.ReadAll(io.LimitReader(res.Body, int64(limit+1)))
	if err != nil || len(b) > limit {
		return nil, errors.New("invalid ReachAI response")
	}
	var envelope map[string]any
	if err := decodeJSON(b, &envelope); err != nil || envelope == nil {
		return nil, errors.New("invalid ReachAI response")
	}
	if envelope["code"] != json.Number("200") {
		return nil, errors.New("ReachAI application request rejected")
	}
	data, exists := envelope["data"]
	if !exists {
		return nil, errors.New("missing ReachAI response data")
	}
	return data, nil
}

func asObjectSlice(v any) ([]map[string]any, error) {
	raw, ok := v.([]any)
	if !ok {
		return nil, errors.New("expected JSON array response")
	}
	out := make([]map[string]any, 0, len(raw))
	for _, item := range raw {
		if m, ok := item.(map[string]any); ok {
			out = append(out, m)
		}
	}
	return out, nil
}

// ChatMessage represents a single OpenAI-compatible conversation message for ReachAI resources.
type ChatMessage struct {
	Role             string   `json:"role"`
	Content          string   `json:"content,omitempty"`
	ReasoningContent string   `json:"reasoningContent,omitempty"`
	ToolCalls        []any    `json:"toolCalls,omitempty"`
	ToolCallID       string   `json:"toolCallId,omitempty"`
	Name             string   `json:"name,omitempty"`
	ImageURLs        []string `json:"imageUrls,omitempty"`
}

// ChatOptions configures model generation, tool calling, structured output, and fallback aliases.
type ChatOptions struct {
	Temperature         *float64
	TopP                *float64
	MaxTokens           *int
	Seed                *int64
	Stop                []string
	Tools               []map[string]any
	ToolChoice          any
	ResponseFormat      string
	JSONSchema          map[string]any
	StrictJSONSchema    *bool
	SchemaRepairRetries *int
	FallbackAliases     []string
}

// KnowledgeSearchOptions configures Multi-Query RRF and Parent-Document context window expansion.
type KnowledgeSearchOptions struct {
	Queries             []string
	ContextWindowChunks *int
}

// StorePutOptions configures index text, embedding vector alias, and TTL expiration for ReachStore.
type StorePutOptions struct {
	IndexText      *string
	EmbeddingAlias string
	TTLSeconds     *int
}

// StoreSearchOptions configures namespace prefix, metadata filter, lexical query, and vector alias for ReachStore.
type StoreSearchOptions struct {
	NamespacePrefix []string
	Query           string
	Filter          map[string]any
	EmbeddingAlias  string
	Limit           int
}

type projectClient struct {
	registryURL string
	projectCode string
	appKey      string
	appSecret   string
	http        *http.Client
}

func newProjectClient(registryURL, projectCode, appKey, appSecret string, httpClient *http.Client) (*projectClient, error) {
	if !projectName.MatchString(projectCode) {
		return nil, errors.New("invalid project code")
	}
	u, err := url.Parse(registryURL)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" || u.User != nil {
		return nil, errors.New("invalid registry URL")
	}
	if strings.TrimSpace(appKey) == "" || strings.TrimSpace(appSecret) == "" {
		return nil, errors.New("appKey and appSecret are required")
	}
	hc := &http.Client{Timeout: 120 * time.Second}
	if httpClient != nil {
		*hc = *httpClient
		if hc.Timeout == 0 {
			hc.Timeout = 120 * time.Second
		}
	}
	hc.CheckRedirect = func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }
	return &projectClient{
		registryURL: strings.TrimRight(registryURL, "/"),
		projectCode: projectCode,
		appKey:      strings.TrimSpace(appKey),
		appSecret:   strings.TrimSpace(appSecret),
		http:        hc,
	}, nil
}

// Resources invokes HMAC-signed project model, knowledge, prompt registry, and ReachStore endpoints.
type Resources projectClient

// NewResources creates a project-signed ReachAI resource client.
func NewResources(registryURL, projectCode, appKey, appSecret string, httpClient *http.Client) (*Resources, error) {
	client, err := newProjectClient(registryURL, projectCode, appKey, appSecret, httpClient)
	return (*Resources)(client), err
}

// Resources returns a project-signed resource client using this Client's loaded credentials.
func (c *Client) Resources() (*Resources, error) {
	c.mu.RLock()
	cred := c.credential
	c.mu.RUnlock()
	if cred == nil {
		return nil, errors.New("project credentials unavailable")
	}
	return NewResources(c.options.RegistryURL, c.options.ProjectCode, cred.AppKey, cred.AppSecret, c.http)
}

func (r *Resources) invoke(ctx context.Context, operation string, payload map[string]any) (any, error) {
	path := "/api/project-resources/" + url.PathEscape(r.projectCode) + "/" + operation
	return signedProjectRequest(ctx, r.http, r.registryURL, r.projectCode, r.appKey, r.appSecret, http.MethodPost, path, payload)
}

func (r *Resources) ListAvailableModels(ctx context.Context) (any, error) {
	return r.invoke(ctx, "model/capabilities", map[string]any{})
}

func (r *Resources) UploadModelFile(ctx context.Context, alias string, data []byte, mimeType string) (string, error) {
	v, err := r.invoke(ctx, "model/files", map[string]any{"alias": alias, "mimeType": mimeType, "data": data})
	if err != nil {
		return "", err
	}
	res, _ := v.(map[string]any)
	ref, _ := res["fileRef"].(string)
	if ref == "" {
		return "", errors.New("missing file reference")
	}
	return ref, nil
}

func (r *Resources) OCR(ctx context.Context, alias, fileRef string) (any, error) {
	return r.invoke(ctx, "model/media", map[string]any{"alias": alias, "operation": "OCR", "fileRef": fileRef})
}

func (r *Resources) Transcribe(ctx context.Context, alias, fileRef string) (any, error) {
	return r.invoke(ctx, "model/media", map[string]any{"alias": alias, "operation": "ASR", "fileRef": fileRef})
}

func (r *Resources) SynthesizeSpeech(ctx context.Context, alias, text, voice string) ([]byte, error) {
	body := map[string]any{"alias": alias, "operation": "TTS", "text": text}
	if voice != "" {
		body["voice"] = voice
	}
	v, err := r.invoke(ctx, "model/media", body)
	if err != nil {
		return nil, err
	}
	res, _ := v.(map[string]any)
	data, _ := res["data"].(string)
	if data == "" {
		return nil, errors.New("missing speech response")
	}
	return base64.StdEncoding.DecodeString(data)
}

func (r *Resources) Generate(ctx context.Context, modelAlias, prompt string) (string, error) {
	alias, err := requireAlias(modelAlias)
	if err != nil {
		return "", err
	}
	if strings.TrimSpace(prompt) == "" {
		return "", errors.New("prompt is required")
	}
	data, err := r.invoke(ctx, "model/generate", map[string]any{"alias": alias, "prompt": prompt, "format": "text"})
	if err != nil {
		return "", err
	}
	s, ok := data.(string)
	if !ok {
		return "", errors.New("expected text generation string")
	}
	return s, nil
}

func (r *Resources) GenerateJSON(ctx context.Context, modelAlias, prompt string) (map[string]any, error) {
	alias, err := requireAlias(modelAlias)
	if err != nil {
		return nil, err
	}
	if strings.TrimSpace(prompt) == "" {
		return nil, errors.New("prompt is required")
	}
	data, err := r.invoke(ctx, "model/generate", map[string]any{"alias": alias, "prompt": prompt, "format": "json"})
	if err != nil {
		return nil, err
	}
	obj, ok := data.(map[string]any)
	if !ok {
		return nil, errors.New("expected JSON object generation output")
	}
	return obj, nil
}

func (r *Resources) Chat(ctx context.Context, modelAlias string, messages []ChatMessage, opts *ChatOptions) (map[string]any, error) {
	alias, err := requireAlias(modelAlias)
	if err != nil {
		return nil, err
	}
	if len(messages) == 0 {
		return nil, errors.New("messages must not be empty")
	}
	body := map[string]any{"alias": alias, "messages": messages}
	if opts != nil {
		if opts.Temperature != nil {
			body["temperature"] = *opts.Temperature
		}
		if opts.TopP != nil {
			body["topP"] = *opts.TopP
		}
		if opts.MaxTokens != nil {
			body["maxTokens"] = *opts.MaxTokens
		}
		if opts.Seed != nil {
			body["seed"] = *opts.Seed
		}
		if len(opts.Stop) > 0 {
			body["stop"] = opts.Stop
		}
		if len(opts.Tools) > 0 {
			body["tools"] = opts.Tools
		}
		if opts.ToolChoice != nil {
			body["toolChoice"] = opts.ToolChoice
		}
		if strings.TrimSpace(opts.ResponseFormat) != "" {
			body["responseFormat"] = strings.TrimSpace(opts.ResponseFormat)
		}
		if opts.JSONSchema != nil {
			body["jsonSchema"] = opts.JSONSchema
		}
		if opts.StrictJSONSchema != nil {
			body["strictJsonSchema"] = *opts.StrictJSONSchema
		}
		if opts.SchemaRepairRetries != nil {
			body["schemaRepairRetries"] = *opts.SchemaRepairRetries
		}
		if err := addFallbackAliases(body, opts.FallbackAliases); err != nil {
			return nil, err
		}
	}
	data, err := r.invoke(ctx, "model/chat", body)
	if err != nil {
		return nil, err
	}
	obj, ok := data.(map[string]any)
	if !ok {
		return nil, errors.New("expected chat completion object")
	}
	return obj, nil
}

func (r *Resources) Embed(ctx context.Context, modelAlias string, texts []string, fallbackAliases ...string) (map[string]any, error) {
	alias, err := requireAlias(modelAlias)
	if err != nil {
		return nil, err
	}
	if len(texts) == 0 {
		return nil, errors.New("texts must not be empty")
	}
	body := map[string]any{"alias": alias, "texts": texts}
	if err := addFallbackAliases(body, fallbackAliases); err != nil {
		return nil, err
	}
	data, err := r.invoke(ctx, "model/embed", body)
	if err != nil {
		return nil, err
	}
	obj, ok := data.(map[string]any)
	if !ok {
		return nil, errors.New("expected embedding response object")
	}
	return obj, nil
}

func (r *Resources) Rerank(ctx context.Context, modelAlias, query string, documents []string, topN int, fallbackAliases ...string) ([]map[string]any, error) {
	alias, err := requireAlias(modelAlias)
	if err != nil {
		return nil, err
	}
	if strings.TrimSpace(query) == "" || len(documents) == 0 {
		return nil, errors.New("query and documents are required")
	}
	body := map[string]any{"alias": alias, "query": query, "documents": documents}
	if topN > 0 {
		body["topN"] = topN
	}
	if err := addFallbackAliases(body, fallbackAliases); err != nil {
		return nil, err
	}
	data, err := r.invoke(ctx, "model/rerank", body)
	if err != nil {
		return nil, err
	}
	obj, ok := data.(map[string]any)
	if !ok {
		return nil, errors.New("expected rerank response object")
	}
	return asObjectSlice(obj["results"])
}

func (r *Resources) SearchKnowledge(ctx context.Context, knowledgeAlias, query string, topK int, opts *KnowledgeSearchOptions) ([]map[string]any, error) {
	alias, err := requireAlias(knowledgeAlias)
	if err != nil {
		return nil, err
	}
	if topK <= 0 {
		topK = 5
	}
	body := map[string]any{"alias": alias, "query": query, "topK": topK}
	if opts != nil {
		if len(opts.Queries) > 0 {
			body["queries"] = opts.Queries
		}
		if opts.ContextWindowChunks != nil {
			body["contextWindowChunks"] = *opts.ContextWindowChunks
		}
	}
	data, err := r.invoke(ctx, "knowledge/search", body)
	if err != nil {
		return nil, err
	}
	return asObjectSlice(data)
}

func (r *Resources) GetPrompt(ctx context.Context, promptKey string, version int, label string) (map[string]any, error) {
	if strings.TrimSpace(promptKey) == "" {
		return nil, errors.New("promptKey is required")
	}
	body := map[string]any{"promptKey": strings.TrimSpace(promptKey)}
	if version > 0 {
		body["version"] = version
	}
	if strings.TrimSpace(label) != "" {
		body["label"] = strings.TrimSpace(label)
	}
	data, err := r.invoke(ctx, "prompts/get", body)
	if err != nil {
		return nil, err
	}
	obj, ok := data.(map[string]any)
	if !ok {
		return nil, errors.New("expected prompt template object")
	}
	return obj, nil
}

func (r *Resources) RenderPrompt(ctx context.Context, promptKey string, variables map[string]any, version int, label string) (map[string]any, error) {
	if strings.TrimSpace(promptKey) == "" {
		return nil, errors.New("promptKey is required")
	}
	body := map[string]any{"promptKey": strings.TrimSpace(promptKey)}
	if variables != nil {
		body["variables"] = variables
	}
	if version > 0 {
		body["version"] = version
	}
	if strings.TrimSpace(label) != "" {
		body["label"] = strings.TrimSpace(label)
	}
	data, err := r.invoke(ctx, "prompts/render", body)
	if err != nil {
		return nil, err
	}
	obj, ok := data.(map[string]any)
	if !ok {
		return nil, errors.New("expected rendered prompt object")
	}
	return obj, nil
}

func (r *Resources) StorePut(ctx context.Context, namespace []string, key string, value map[string]any, opts *StorePutOptions) (map[string]any, error) {
	ns, err := normalizeStoreNamespace(namespace, false)
	if err != nil {
		return nil, err
	}
	k, err := requireStoreKey(key)
	if err != nil {
		return nil, err
	}
	if value == nil {
		return nil, errors.New("store value must not be nil")
	}
	body := map[string]any{"namespace": ns, "key": k, "value": value}
	if opts != nil {
		if opts.IndexText != nil {
			body["indexText"] = *opts.IndexText
		}
		if strings.TrimSpace(opts.EmbeddingAlias) != "" {
			emb, err := requireAlias(opts.EmbeddingAlias)
			if err != nil {
				return nil, err
			}
			body["embeddingAlias"] = emb
		}
		if opts.TTLSeconds != nil {
			body["ttlSeconds"] = *opts.TTLSeconds
		}
	}
	data, err := r.invoke(ctx, "store/put", body)
	if err != nil {
		return nil, err
	}
	obj, ok := data.(map[string]any)
	if !ok {
		return nil, errors.New("expected store item object")
	}
	return obj, nil
}

func (r *Resources) StoreGet(ctx context.Context, namespace []string, key string) (map[string]any, bool, error) {
	ns, err := normalizeStoreNamespace(namespace, false)
	if err != nil {
		return nil, false, err
	}
	k, err := requireStoreKey(key)
	if err != nil {
		return nil, false, err
	}
	data, err := r.invoke(ctx, "store/get", map[string]any{"namespace": ns, "key": k})
	if err != nil {
		return nil, false, err
	}
	obj, ok := data.(map[string]any)
	if !ok {
		return nil, false, errors.New("expected store get response")
	}
	found, _ := obj["found"].(bool)
	item, hasItem := obj["item"].(map[string]any)
	if !found || !hasItem {
		return nil, false, nil
	}
	return item, true, nil
}

func (r *Resources) StoreDelete(ctx context.Context, namespace []string, key string) (bool, error) {
	ns, err := normalizeStoreNamespace(namespace, false)
	if err != nil {
		return false, err
	}
	k, err := requireStoreKey(key)
	if err != nil {
		return false, err
	}
	data, err := r.invoke(ctx, "store/delete", map[string]any{"namespace": ns, "key": k})
	if err != nil {
		return false, err
	}
	obj, _ := data.(map[string]any)
	deleted, _ := obj["deleted"].(bool)
	return deleted, nil
}

func (r *Resources) StoreSearch(ctx context.Context, opts *StoreSearchOptions) ([]map[string]any, error) {
	body := map[string]any{}
	if opts != nil {
		prefix, err := normalizeStoreNamespace(opts.NamespacePrefix, true)
		if err != nil {
			return nil, err
		}
		if len(prefix) > 0 {
			body["namespacePrefix"] = prefix
		}
		if strings.TrimSpace(opts.Query) != "" {
			body["query"] = strings.TrimSpace(opts.Query)
		}
		if len(opts.Filter) > 0 {
			body["filter"] = opts.Filter
		}
		if strings.TrimSpace(opts.EmbeddingAlias) != "" {
			emb, err := requireAlias(opts.EmbeddingAlias)
			if err != nil {
				return nil, err
			}
			body["embeddingAlias"] = emb
		}
		if opts.Limit > 0 {
			body["limit"] = opts.Limit
		}
	}
	data, err := r.invoke(ctx, "store/search", body)
	if err != nil {
		return nil, err
	}
	return asObjectSlice(data)
}

func (r *Resources) StoreNamespaces(ctx context.Context, prefix []string, maxDepth, limit int) ([]map[string]any, error) {
	nsPrefix, err := normalizeStoreNamespace(prefix, true)
	if err != nil {
		return nil, err
	}
	body := map[string]any{}
	if len(nsPrefix) > 0 {
		body["prefix"] = nsPrefix
	}
	if maxDepth > 0 {
		body["maxDepth"] = maxDepth
	}
	if limit > 0 {
		body["limit"] = limit
	}
	data, err := r.invoke(ctx, "store/namespaces", body)
	if err != nil {
		return nil, err
	}
	return asObjectSlice(data)
}
