package reachai

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"reflect"
	"strconv"
	"testing"
)

func TestVisibleIndexRowsAndCheckpoint(t *testing.T) {
	platform := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var query struct{ TopK int }
		if err := json.NewDecoder(r.Body).Decode(&query); err != nil {
			t.Error(err)
		}
		hits := []map[string]any{}
		for i := 0; i < query.TopK; i++ {
			hits = append(hits, map[string]any{"bizId": strconv.Itoa(i), "sourceVersion": "1", "score": 0.9, "text": "private"})
		}
		respond(w, 200, map[string]any{"code": 200, "data": map[string]any{"results": hits, "costMs": 0}})
	}))
	defer platform.Close()
	c := mustClient(t, Options{RegistryURL: platform.URL, ProjectCode: "demo", BaseURL: "http://host", AppKey: "key", AppSecret: "secret"}, Dependencies{})
	index, err := c.BusinessIndex("orders")
	if err != nil {
		t.Fatal(err)
	}
	var batches [][]string
	result, err := index.SearchVisible(context.Background(), map[string]any{"query": "采购", "topK": 2}, func(ctx context.Context, ids []string) (map[string]any, error) {
		batches = append(batches, ids)
		return map[string]any{"2": "two", "3": "three", "other": "private"}, nil
	})
	if err != nil || !reflect.DeepEqual(result, []any{"two", "three"}) || !reflect.DeepEqual(batches, [][]string{{"0", "1"}, {"2", "3"}}) {
		t.Fatal(err, batches, result)
	}
	_, err = index.Initialize(context.Background(), "", func(context.Context, string) (IndexPage, error) {
		return IndexPage{[]map[string]any{{"bizId": "1", "revision": 1, "fields": map[string]any{"name": "one"}}}, "next"}, nil
	}, func(context.Context, string) error { t.Fatal("checkpoint advanced on invalid receipt"); return nil })
	if err == nil {
		t.Fatal("missing receipt accepted")
	}
}
