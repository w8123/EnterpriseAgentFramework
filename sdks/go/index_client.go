package reachai

import (
	"context"
	"encoding/json"
	"errors"
	"strings"
)

type BusinessIndex struct {
	client     *Client
	path, code string
}

type IndexCandidate struct {
	BizID         string  `json:"bizId"`
	Score         float64 `json:"score"`
	SourceVersion string  `json:"sourceVersion"`
}

type IndexPage struct {
	Items      []map[string]any
	NextCursor string
}

func (c *Client) BusinessIndex(code string) (*BusinessIndex, error) {
	if !indexName.MatchString(code) {
		return nil, errors.New("invalid business index")
	}
	prefix := "/api/knowledge-ingress/projects/" + c.options.ProjectCode + "/biz-index/" + code + "/"
	return &BusinessIndex{client: c, path: prefix, code: code}, nil
}

func (b *BusinessIndex) send(ctx context.Context, op string, body any) (map[string]any, error) {
	response, err := b.client.signedPost(ctx, b.path+op, body, false, true, true)
	if err != nil {
		return nil, err
	}
	data, ok := response["data"].(map[string]any)
	if response["code"] != json.Number("200") || !ok {
		return nil, errors.New("invalid business index response")
	}
	return data, nil
}

func (b *BusinessIndex) Declare(ctx context.Context, definition map[string]any) (map[string]any, error) {
	body := make(map[string]any, len(definition))
	for k, v := range definition {
		body[k] = v
	}
	if schema, ok := body["fieldSchema"].(map[string]any); ok {
		raw, err := json.Marshal(schema)
		if err != nil {
			return nil, err
		}
		body["fieldSchema"] = string(raw)
	}
	data, err := b.send(ctx, "declare", body)
	if err != nil {
		return nil, err
	}
	if data["indexCode"] != b.code || (data["status"] != "PENDING" && data["status"] != "ACTIVE" && data["status"] != "CONFLICT") {
		return nil, errors.New("invalid index declaration response")
	}
	return data, nil
}

func indexInteger(value any) int64 {
	switch n := value.(type) {
	case int:
		return int64(n)
	case int64:
		return n
	case int32:
		return int64(n)
	case json.Number:
		if v, err := n.Int64(); err == nil {
			return v
		}
	}
	return -1
}

func indexString(value any) string {
	s, _ := value.(string)
	if strings.TrimSpace(s) == "" {
		return ""
	}
	return s
}

// Failed writes return the receipt alongside the error so the host can inspect partial failures.
func (b *BusinessIndex) write(ctx context.Context, op string, records []map[string]any) (map[string]any, error) {
	if len(records) < 1 || len(records) > 500 {
		return nil, errors.New("expected 1..500 records")
	}
	for _, record := range records {
		if indexString(record["bizId"]) == "" || indexInteger(record["revision"]) < 1 || (op != "delete" && record["fields"] == nil) {
			return nil, errors.New("expected bizId, positive integer revision and upsert fields")
		}
	}
	body := records[0]
	if op == "batch" {
		body = map[string]any{"items": records}
	}
	data, err := b.send(ctx, op, body)
	if err != nil {
		return nil, err
	}
	invalid := errors.New("business index write rejected or incomplete")
	items, ok := data["items"].([]any)
	if !ok || len(items) != len(records) {
		return data, invalid
	}
	var accepted int64
	for i, item := range items {
		row, _ := item.(map[string]any)
		if row["bizId"] != records[i]["bizId"] || indexInteger(row["revision"]) != indexInteger(records[i]["revision"]) {
			return data, invalid
		}
		switch row["status"] {
		case "ACCEPTED":
			accepted++
		case "UNCHANGED":
		default:
			return data, invalid
		}
	}
	received := int64(len(items))
	if indexInteger(data["received"]) != received || indexInteger(data["accepted"]) != accepted || indexInteger(data["unchanged"]) != received-accepted || indexInteger(data["failed"]) != 0 {
		return data, invalid
	}
	return data, nil
}

func (b *BusinessIndex) Upsert(ctx context.Context, record map[string]any) (map[string]any, error) {
	return b.write(ctx, "upsert", []map[string]any{record})
}
func (b *BusinessIndex) BatchUpsert(ctx context.Context, records []map[string]any) (map[string]any, error) {
	return b.write(ctx, "batch", records)
}
func (b *BusinessIndex) Delete(ctx context.Context, bizID string, revision int64) (map[string]any, error) {
	return b.write(ctx, "delete", []map[string]any{{"bizId": bizID, "revision": revision}})
}

func (b *BusinessIndex) Deliver(ctx context.Context, event map[string]any) (map[string]any, error) {
	record, _ := event["record"].(map[string]any)
	switch event["operation"] {
	case "UPSERT":
		return b.Upsert(ctx, record)
	case "DELETE":
		return b.Delete(ctx, indexString(record["bizId"]), indexInteger(record["revision"]))
	default:
		return nil, errors.New("expected UPSERT or DELETE")
	}
}

func (b *BusinessIndex) Initialize(ctx context.Context, cursor string, loadPage func(context.Context, string) (IndexPage, error), checkpoint func(context.Context, string) error) (int, error) {
	seen := map[string]bool{cursor: true}
	count := 0
	for {
		if ctx.Err() != nil {
			return count, ctx.Err()
		}
		page, err := loadPage(ctx, cursor)
		if err != nil || len(page.Items) == 0 {
			return count, err
		}
		if strings.TrimSpace(page.NextCursor) == "" || seen[page.NextCursor] {
			return count, errors.New("page cursor did not advance")
		}
		if _, err = b.BatchUpsert(ctx, page.Items); err != nil {
			return count, err
		}
		if err = checkpoint(ctx, page.NextCursor); err != nil {
			return count, err
		}
		cursor = page.NextCursor
		seen[cursor] = true
		count += len(page.Items)
	}
}

func (b *BusinessIndex) Status(ctx context.Context, ids ...string) ([]map[string]any, error) {
	if len(ids) < 1 || len(ids) > 100 {
		return nil, errors.New("expected 1..100 IDs")
	}
	for _, id := range ids {
		if indexString(id) == "" {
			return nil, errors.New("invalid ID")
		}
	}
	data, err := b.send(ctx, "status", map[string]any{"bizIds": ids})
	if err != nil {
		return nil, err
	}
	items, _ := data["items"].([]any)
	if len(items) != len(ids) {
		return nil, errors.New("incomplete index status")
	}
	result := make([]map[string]any, len(items))
	for i, item := range items {
		row, _ := item.(map[string]any)
		if row["bizId"] != ids[i] {
			return nil, errors.New("mismatched index ID")
		}
		switch row["status"] {
		case "PENDING", "READY", "FAILED", "DELETED":
			if indexInteger(row["revision"]) < 1 {
				return nil, errors.New("invalid index revision")
			}
		case "MISSING":
		default:
			return nil, errors.New("invalid index status")
		}
		result[i] = row
	}
	return result, nil
}

func indexLimit(query map[string]any) int64 {
	if limit, ok := query["topK"]; ok {
		return indexInteger(limit)
	}
	return 10
}

func (b *BusinessIndex) Search(ctx context.Context, query map[string]any) ([]IndexCandidate, error) {
	return b.search(ctx, query, indexLimit(query))
}
func (b *BusinessIndex) Similar(ctx context.Context, bizID string, topK int) ([]IndexCandidate, error) {
	return b.search(ctx, map[string]any{"similarBizId": bizID}, int64(topK))
}

func (b *BusinessIndex) search(ctx context.Context, query map[string]any, limit int64) ([]IndexCandidate, error) {
	if limit < 1 || limit > 50 || (indexString(query["query"]) == "") == (indexString(query["similarBizId"]) == "") {
		return nil, errors.New("expected query or similarBizId and topK in 1..50")
	}
	body := make(map[string]any, len(query)+1)
	for k, v := range query {
		body[k] = v
	}
	body["topK"] = limit
	data, err := b.send(ctx, "search", body)
	if err != nil {
		return nil, err
	}
	rows, ok := data["results"].([]any)
	if !ok || int64(len(rows)) > limit || indexInteger(data["costMs"]) < 0 {
		return nil, errors.New("invalid search response")
	}
	hits := make([]IndexCandidate, len(rows))
	for i, item := range rows {
		row, _ := item.(map[string]any)
		score, _ := row["score"].(json.Number)
		value, err := score.Float64()
		key, version := indexString(row["bizId"]), indexString(row["sourceVersion"])
		if err != nil || key == "" || version == "" {
			return nil, errors.New("invalid index candidate")
		}
		hits[i] = IndexCandidate{key, value, version}
	}
	return hits, nil
}

// SearchVisible returns only authorized host rows, preserving the original candidate order.
func (b *BusinessIndex) SearchVisible(ctx context.Context, query map[string]any, loadVisible func(context.Context, []string) (map[string]any, error)) ([]any, error) {
	target := indexLimit(query)
	seen := map[string]bool{}
	result := []any{}
	for round, limit := 0, target; round < 3; round, limit = round+1, min(50, limit*2) {
		hits, err := b.search(ctx, query, limit)
		if err != nil {
			return nil, err
		}
		ids := []string{}
		for _, hit := range hits {
			if !seen[hit.BizID] {
				ids = append(ids, hit.BizID)
				seen[hit.BizID] = true
			}
		}
		if len(ids) > 0 {
			rows, err := loadVisible(ctx, append([]string(nil), ids...))
			if err != nil {
				return nil, err
			}
			for _, id := range ids {
				if row := rows[id]; row != nil {
					result = append(result, row)
				}
				if int64(len(result)) == target {
					return result, nil
				}
			}
		}
		if int64(len(hits)) < limit || limit == 50 {
			break
		}
	}
	return result, nil
}
