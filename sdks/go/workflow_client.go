package reachai

import (
	"context"
	"errors"
	"net/http"
	"net/url"
	"strings"
	"time"
)

// WorkflowRunOptions configures project-signed Workflow execution, breakpoints, callbacks, and idempotency.
type WorkflowRunOptions struct {
	VersionID       *int64
	Message         string
	TimeoutMs       *int64
	ActorID         string
	IdempotencyKey  string
	BusinessKey     string
	CallbackURL     string
	CallbackSecret  string
	WebhookFormat   string
	ConversationID  string
	InterruptBefore []string
	InterruptAfter  []string
}

// WorkflowStateUpdateOptions configures Time-Travel state patching and optional fork execution.
type WorkflowStateUpdateOptions struct {
	CheckpointID           string
	AsNode                 string
	ResumeNodeID           string
	ActorID                string
	Values                 map[string]any
	ConversationVariables  map[string]any
	NodeOutputs            map[string]any
	ForkAndRun             bool
	AllowSideEffectReplay  bool
	InterruptBefore        []string
	InterruptAfter         []string
}

// WorkflowRecoverOptions configures crash/breakpoint continuation from a recorded checkpoint.
type WorkflowRecoverOptions struct {
	CheckpointID          string
	ActorID               string
	AllowSideEffectReplay bool
	InterruptBefore       []string
	InterruptAfter        []string
}

// WorkflowSignalOptions configures human-in-the-loop signal / approval continuation.
type WorkflowSignalOptions struct {
	Action         string
	Values         map[string]any
	Message        string
	IdempotencyKey string
	ActorID        string
}

// WorkflowFeedbackSubmission records structured evaluation / user feedback on an execution.
type WorkflowFeedbackSubmission struct {
	Key        string
	Score      *float64
	Value      string
	Comment    string
	Source     string
	ActorID    string
	Correction map[string]any
}

// WorkflowClient invokes HMAC-signed published Workflow executions, step checkpoints, time-travel, and feedback APIs.
type WorkflowClient struct {
	registryURL string
	projectCode string
	appKey      string
	appSecret   string
	http        *http.Client
}

// NewWorkflowClient constructs a project-signed Workflow execution client.
func NewWorkflowClient(registryURL, projectCode, appKey, appSecret string, httpClient *http.Client) (*WorkflowClient, error) {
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
	return &WorkflowClient{
		registryURL: strings.TrimRight(registryURL, "/"),
		projectCode: projectCode,
		appKey:      strings.TrimSpace(appKey),
		appSecret:   strings.TrimSpace(appSecret),
		http:        hc,
	}, nil
}

// Workflows returns a project-signed Workflow client using this Client's loaded credentials.
func (c *Client) Workflows() (*WorkflowClient, error) {
	c.mu.RLock()
	cred := c.credential
	c.mu.RUnlock()
	if cred == nil {
		return nil, errors.New("project credentials unavailable")
	}
	return NewWorkflowClient(c.options.RegistryURL, c.options.ProjectCode, cred.AppKey, cred.AppSecret, c.http)
}

func (w *WorkflowClient) requestObject(ctx context.Context, method, suffix string, payload any) (map[string]any, error) {
	path := "/api/project-workflows/" + url.PathEscape(w.projectCode) + suffix
	data, err := signedProjectRequest(ctx, w.http, w.registryURL, w.projectCode, w.appKey, w.appSecret, method, path, payload)
	if err != nil {
		return nil, err
	}
	obj, ok := data.(map[string]any)
	if !ok {
		return nil, errors.New("expected JSON object response")
	}
	return obj, nil
}

func (w *WorkflowClient) requestAny(ctx context.Context, method, suffix string, payload any) (any, error) {
	path := "/api/project-workflows/" + url.PathEscape(w.projectCode) + suffix
	return signedProjectRequest(ctx, w.http, w.registryURL, w.projectCode, w.appKey, w.appSecret, method, path, payload)
}

func buildWorkflowRunPayload(workflowCode string, inputs map[string]any, opts *WorkflowRunOptions) (map[string]any, error) {
	if strings.TrimSpace(workflowCode) == "" {
		return nil, errors.New("workflowCode is required")
	}
	body := map[string]any{"workflowCode": strings.TrimSpace(workflowCode)}
	if inputs != nil {
		body["inputs"] = inputs
	}
	if opts != nil {
		if opts.VersionID != nil {
			body["versionId"] = *opts.VersionID
		}
		if strings.TrimSpace(opts.Message) != "" {
			body["message"] = strings.TrimSpace(opts.Message)
		}
		if opts.TimeoutMs != nil {
			body["timeoutMs"] = *opts.TimeoutMs
		}
		if strings.TrimSpace(opts.ActorID) != "" {
			body["actorId"] = strings.TrimSpace(opts.ActorID)
		}
		if strings.TrimSpace(opts.IdempotencyKey) != "" {
			body["idempotencyKey"] = strings.TrimSpace(opts.IdempotencyKey)
		}
		if strings.TrimSpace(opts.BusinessKey) != "" {
			body["businessKey"] = strings.TrimSpace(opts.BusinessKey)
		}
		if strings.TrimSpace(opts.CallbackURL) != "" {
			body["callbackUrl"] = strings.TrimSpace(opts.CallbackURL)
		}
		if strings.TrimSpace(opts.CallbackSecret) != "" {
			body["callbackSecret"] = strings.TrimSpace(opts.CallbackSecret)
		}
		if strings.TrimSpace(opts.WebhookFormat) != "" {
			body["webhookFormat"] = strings.TrimSpace(opts.WebhookFormat)
		}
		if strings.TrimSpace(opts.ConversationID) != "" {
			body["conversationId"] = strings.TrimSpace(opts.ConversationID)
		}
		if len(opts.InterruptBefore) > 0 {
			body["interruptBefore"] = opts.InterruptBefore
		}
		if len(opts.InterruptAfter) > 0 {
			body["interruptAfter"] = opts.InterruptAfter
		}
	}
	return body, nil
}

func (w *WorkflowClient) Run(ctx context.Context, workflowCode string, inputs map[string]any, opts *WorkflowRunOptions) (map[string]any, error) {
	body, err := buildWorkflowRunPayload(workflowCode, inputs, opts)
	if err != nil {
		return nil, err
	}
	return w.requestObject(ctx, http.MethodPost, "/run", body)
}

func (w *WorkflowClient) Start(ctx context.Context, workflowCode string, inputs map[string]any, opts *WorkflowRunOptions) (map[string]any, error) {
	body, err := buildWorkflowRunPayload(workflowCode, inputs, opts)
	if err != nil {
		return nil, err
	}
	return w.requestObject(ctx, http.MethodPost, "/start", body)
}

func (w *WorkflowClient) Get(ctx context.Context, executionID string) (map[string]any, error) {
	id, err := requireExecutionID(executionID)
	if err != nil {
		return nil, err
	}
	return w.requestObject(ctx, http.MethodGet, "/executions/"+id, nil)
}

func (w *WorkflowClient) ListByBusinessKey(ctx context.Context, businessKey string, limit int) ([]map[string]any, error) {
	if strings.TrimSpace(businessKey) == "" {
		return nil, errors.New("businessKey is required")
	}
	if limit <= 0 {
		limit = 20
	} else if limit > 100 {
		limit = 100
	}
	obj, err := w.requestObject(ctx, http.MethodPost, "/executions/query", map[string]any{
		"businessKey": strings.TrimSpace(businessKey),
		"limit":       limit,
	})
	if err != nil {
		return nil, err
	}
	if items, ok := obj["items"]; ok {
		return asObjectSlice(items)
	}
	return nil, nil
}

func (w *WorkflowClient) GetTrace(ctx context.Context, executionID string) (map[string]any, error) {
	id, err := requireExecutionID(executionID)
	if err != nil {
		return nil, err
	}
	return w.requestObject(ctx, http.MethodGet, "/executions/"+id+"/trace", nil)
}

func (w *WorkflowClient) ListCheckpoints(ctx context.Context, executionID string) ([]map[string]any, error) {
	id, err := requireExecutionID(executionID)
	if err != nil {
		return nil, err
	}
	data, err := w.requestAny(ctx, http.MethodGet, "/executions/"+id+"/checkpoints", nil)
	if err != nil {
		return nil, err
	}
	if obj, ok := data.(map[string]any); ok {
		if items, exists := obj["items"]; exists {
			return asObjectSlice(items)
		}
	}
	return asObjectSlice(data)
}

func (w *WorkflowClient) GetCheckpoint(ctx context.Context, executionID, checkpointID string) (map[string]any, error) {
	id, err := requireExecutionID(executionID)
	if err != nil {
		return nil, err
	}
	cpID, err := requireExecutionID(checkpointID)
	if err != nil {
		return nil, err
	}
	return w.requestObject(ctx, http.MethodGet, "/executions/"+id+"/checkpoints/"+cpID, nil)
}

func (w *WorkflowClient) UpdateState(ctx context.Context, executionID string, opts *WorkflowStateUpdateOptions) (map[string]any, error) {
	id, err := requireExecutionID(executionID)
	if err != nil {
		return nil, err
	}
	body := map[string]any{"forkAndRun": false, "allowSideEffectReplay": false}
	if opts != nil {
		body["forkAndRun"] = opts.ForkAndRun
		body["allowSideEffectReplay"] = opts.AllowSideEffectReplay
		if strings.TrimSpace(opts.CheckpointID) != "" {
			body["checkpointId"] = strings.TrimSpace(opts.CheckpointID)
		}
		if strings.TrimSpace(opts.AsNode) != "" {
			body["asNode"] = strings.TrimSpace(opts.AsNode)
		}
		if strings.TrimSpace(opts.ResumeNodeID) != "" {
			body["resumeNodeId"] = strings.TrimSpace(opts.ResumeNodeID)
		}
		if strings.TrimSpace(opts.ActorID) != "" {
			body["actorId"] = strings.TrimSpace(opts.ActorID)
		}
		if opts.Values != nil {
			body["values"] = opts.Values
		}
		if opts.ConversationVariables != nil {
			body["conversationVariables"] = opts.ConversationVariables
		}
		if opts.NodeOutputs != nil {
			body["nodeOutputs"] = opts.NodeOutputs
		}
		if len(opts.InterruptBefore) > 0 {
			body["interruptBefore"] = opts.InterruptBefore
		}
		if len(opts.InterruptAfter) > 0 {
			body["interruptAfter"] = opts.InterruptAfter
		}
	}
	return w.requestObject(ctx, http.MethodPost, "/executions/"+id+"/state", body)
}

func (w *WorkflowClient) Recover(ctx context.Context, executionID string, opts *WorkflowRecoverOptions) (map[string]any, error) {
	id, err := requireExecutionID(executionID)
	if err != nil {
		return nil, err
	}
	body := map[string]any{"allowSideEffectReplay": false}
	if opts != nil {
		body["allowSideEffectReplay"] = opts.AllowSideEffectReplay
		if strings.TrimSpace(opts.CheckpointID) != "" {
			body["checkpointId"] = strings.TrimSpace(opts.CheckpointID)
		}
		if strings.TrimSpace(opts.ActorID) != "" {
			body["actorId"] = strings.TrimSpace(opts.ActorID)
		}
		if len(opts.InterruptBefore) > 0 {
			body["interruptBefore"] = opts.InterruptBefore
		}
		if len(opts.InterruptAfter) > 0 {
			body["interruptAfter"] = opts.InterruptAfter
		}
	}
	return w.requestObject(ctx, http.MethodPost, "/executions/"+id+"/recover", body)
}

func (w *WorkflowClient) Signal(ctx context.Context, executionID string, opts *WorkflowSignalOptions) (map[string]any, error) {
	id, err := requireExecutionID(executionID)
	if err != nil {
		return nil, err
	}
	action := "submit"
	body := map[string]any{}
	if opts != nil {
		if strings.TrimSpace(opts.Action) != "" {
			action = strings.TrimSpace(opts.Action)
		}
		if opts.Values != nil {
			body["values"] = opts.Values
		}
		if strings.TrimSpace(opts.Message) != "" {
			body["message"] = strings.TrimSpace(opts.Message)
		}
		if strings.TrimSpace(opts.IdempotencyKey) != "" {
			body["idempotencyKey"] = strings.TrimSpace(opts.IdempotencyKey)
		}
		if strings.TrimSpace(opts.ActorID) != "" {
			body["actorId"] = strings.TrimSpace(opts.ActorID)
		}
	}
	body["action"] = action
	return w.requestObject(ctx, http.MethodPost, "/executions/"+id+"/signal", body)
}

func (w *WorkflowClient) Cancel(ctx context.Context, executionID string) (map[string]any, error) {
	id, err := requireExecutionID(executionID)
	if err != nil {
		return nil, err
	}
	return w.requestObject(ctx, http.MethodPost, "/executions/"+id+"/cancel", map[string]any{})
}

func (w *WorkflowClient) SubmitFeedback(ctx context.Context, executionID string, fb WorkflowFeedbackSubmission) (map[string]any, error) {
	id, err := requireExecutionID(executionID)
	if err != nil {
		return nil, err
	}
	if strings.TrimSpace(fb.Key) == "" {
		return nil, errors.New("feedback key is required")
	}
	body := map[string]any{"key": strings.TrimSpace(fb.Key)}
	if fb.Score != nil {
		body["score"] = *fb.Score
	}
	if fb.Value != "" {
		body["value"] = fb.Value
	}
	if fb.Comment != "" {
		body["comment"] = fb.Comment
	}
	if fb.Source != "" {
		body["source"] = fb.Source
	}
	if fb.ActorID != "" {
		body["actorId"] = fb.ActorID
	}
	if fb.Correction != nil {
		body["correction"] = fb.Correction
	}
	return w.requestObject(ctx, http.MethodPost, "/executions/"+id+"/feedback", body)
}

func (w *WorkflowClient) ListFeedback(ctx context.Context, executionID string) ([]map[string]any, error) {
	id, err := requireExecutionID(executionID)
	if err != nil {
		return nil, err
	}
	data, err := w.requestAny(ctx, http.MethodGet, "/executions/"+id+"/feedback", nil)
	if err != nil {
		return nil, err
	}
	if obj, ok := data.(map[string]any); ok {
		if items, exists := obj["items"]; exists {
			return asObjectSlice(items)
		}
	}
	return asObjectSlice(data)
}

func (w *WorkflowClient) AppendClientSpans(ctx context.Context, executionID string, spans []map[string]any) (map[string]any, error) {
	id, err := requireExecutionID(executionID)
	if err != nil {
		return nil, err
	}
	if len(spans) == 0 || len(spans) > 64 {
		return nil, errors.New("spans must contain 1..64 items")
	}
	return w.requestObject(ctx, http.MethodPost, "/executions/"+id+"/spans", map[string]any{"spans": spans})
}
