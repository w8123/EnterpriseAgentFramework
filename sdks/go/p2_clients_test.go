package reachai

import (
	"context"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestResourcesAndWorkflowClientSignAndParseP2Contracts(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		ts := r.Header.Get("X-ReachAI-Timestamp")
		nonce := r.Header.Get("X-ReachAI-Nonce")
		expected, err := BodySignature(r.Method, r.URL.Path, "crm-service", "ak_go", ts, nonce, body, "sk_go")
		if err != nil || r.Header.Get("X-ReachAI-Signature") != expected {
			t.Fatalf("signature mismatch on %s %s", r.Method, r.URL.Path)
		}
		w.Header().Set("Content-Type", "application/json")
		switch r.URL.Path {
		case "/api/project-resources/crm-service/model/chat":
			_, _ = w.Write([]byte(`{"code":200,"data":{"content":"hello from go"}}`))
		case "/api/project-resources/crm-service/store/put":
			_, _ = w.Write([]byte(`{"code":200,"data":{"namespacePath":"customer/cust_1024","key":"prefs","value":{"tier":"VIP"}}}`))
		case "/api/project-resources/crm-service/store/get":
			if strings.Contains(string(body), `"missing"`) {
				_, _ = w.Write([]byte(`{"code":200,"data":{"found":false,"item":null}}`))
			} else {
				_, _ = w.Write([]byte(`{"code":200,"data":{"found":true,"item":{"key":"prefs","value":{"tier":"VIP"}}}}`))
			}
		case "/api/project-workflows/crm-service/run":
			_, _ = w.Write([]byte(`{"code":200,"data":{"executionId":"wfexec_go_1","status":"WAITING_INPUT","waiting":true}}`))
		case "/api/project-workflows/crm-service/executions/wfexec_go_1":
			_, _ = w.Write([]byte(`{"code":200,"data":{"executionId":"wfexec_go_1","status":"COMPLETED","success":true}}`))
		case "/api/project-workflows/crm-service/executions/wfexec_go_1/checkpoints":
			_, _ = w.Write([]byte(`{"code":200,"data":{"items":[{"checkpointId":"wfcp_1","stepIndex":1}]}}`))
		case "/api/project-workflows/crm-service/executions/wfexec_go_1/feedback":
			_, _ = w.Write([]byte(`{"code":200,"data":{"feedbackId":"wffb_go_1","key":"correctness"}}`))
		default:
			_, _ = w.Write([]byte(`{"code":200,"data":{}}`))
		}
	}))
	defer srv.Close()

	ctx := context.Background()
	res, err := NewResources(srv.URL, "crm-service", "ak_go", "sk_go", srv.Client())
	if err != nil {
		t.Fatal(err)
	}
	chat, err := res.Chat(ctx, "primary_llm", []ChatMessage{{Role: "user", Content: "hi"}}, &ChatOptions{FallbackAliases: []string{"backup_llm"}})
	if err != nil || chat["content"] != "hello from go" {
		t.Fatalf("unexpected chat result: %v, err=%v", chat, err)
	}
	ttl := 3600
	saved, err := res.StorePut(ctx, []string{"customer", "cust_1024"}, "prefs", map[string]any{"tier": "VIP"}, &StorePutOptions{EmbeddingAlias: "default_embed", TTLSeconds: &ttl})
	if err != nil || saved["namespacePath"] != "customer/cust_1024" {
		t.Fatalf("unexpected store put: %v, err=%v", saved, err)
	}
	item, found, err := res.StoreGet(ctx, []string{"customer", "cust_1024"}, "prefs")
	if err != nil || !found || item["key"] != "prefs" {
		t.Fatalf("unexpected store get hit: %v, found=%v, err=%v", item, found, err)
	}
	_, found, err = res.StoreGet(ctx, []string{"customer", "cust_1024"}, "missing")
	if err != nil || found {
		t.Fatalf("expected missing key to return found=false, got found=%v, err=%v", found, err)
	}

	wf, err := NewWorkflowClient(srv.URL, "crm-service", "ak_go", "sk_go", srv.Client())
	if err != nil {
		t.Fatal(err)
	}
	runOut, err := wf.Run(ctx, "refund_flow", map[string]any{"orderId": "ORD-1"}, &WorkflowRunOptions{InterruptBefore: []string{"step_2"}})
	if err != nil || runOut["executionId"] != "wfexec_go_1" {
		t.Fatalf("unexpected workflow run: %v, err=%v", runOut, err)
	}
	got, err := wf.Get(ctx, "wfexec_go_1")
	if err != nil || got["status"] != "COMPLETED" {
		t.Fatalf("unexpected workflow get: %v, err=%v", got, err)
	}
	cps, err := wf.ListCheckpoints(ctx, "wfexec_go_1")
	if err != nil || len(cps) != 1 {
		t.Fatalf("unexpected checkpoints: %v, err=%v", cps, err)
	}
	score := 0.95
	fb, err := wf.SubmitFeedback(ctx, "wfexec_go_1", WorkflowFeedbackSubmission{Key: "correctness", Score: &score, Comment: "verified"})
	if err != nil || fb["feedbackId"] != "wffb_go_1" {
		t.Fatalf("unexpected feedback: %v, err=%v", fb, err)
	}
}
