# GraphSpec and Patch Rules

## Source of Truth

- Runtime execution reads `GraphSpec` from `runtime_workflow.graph_spec_json`.
- Canvas layout lives in `runtime_workflow.canvas_json` and is kept in sync by patch operations.
- Never treat canvas-only changes as sufficient for runtime behavior.

## Build Materials From Context

Before patching, read:

`GET /api/workflows/{workflowId}/ai-coding/context`

Use these fields:

- `nodeTypes` identifies node types, canvas mappings, families and retry defaults.
- `availableModels`: pick `modelInstanceId` for LLM nodes and workflow default model
- `availableTools` supplies the exact TOOL `ref.qualifiedName` or project method `ref.name`.
- `validation`: current draft errors
- `workflow.updatedAt`: patch `baseRevision`

Never invent model ids or tool names when context lists are available.

## Node Types

Use the catalog available to the current task. A node name alone cannot establish whether the caller can author, publish or run it.

- A project REST context uses `AgentGraphNodeType.catalog()` for `nodeTypes`. These descriptors do not include authorization or variant flags. Keep the project credential in its own API scope. Check the proposed changes through validation and a dry-run patch.
- A page workbench task may supply `workflowAuthoring.nodeTypes`. A separately authorized platform MCP session can discover the capability catalog via `reachai_workflow_node_types`. Do not switch identities to obtain missing access.
- When a capability descriptor is available, check `aiAuthoringEnabled`, `runtimeExecutable` and `publishable` for the intended operation. Check `studioEnabled` for Studio editing. Respect `enabledVariants` and the target channel's restrictions. If support is unclear, report the missing evidence before saving or publishing.

`INTERACTION/PRESENT_OUTPUT` displays a result. A workflow waiting for input, a choice, confirmation or an edited value needs a supported blocking variant and a caller that can resume it. The variants are `COLLECT_INPUT`, `USER_CHOICE`, `CONFIRM_ACTION` and `REVIEW_EDIT`. Use only variants supported by the deployment. Avoid blocking interactions for automation, MCP execution, external Workflow API calls and evaluations. Keep structured page results on the display path described in `page-assistant.md`.

## Graph Boundaries

`START` and `END` are Studio-only canvas nodes. GraphSpec never stores them as nodes or edge endpoints.

Required shape:

- Create a real entry node, usually `USER_INPUT`.
- Set `graphSpec.entryNodeId` to that node id.
- Put every terminal branch node id in `graphSpec.exitNodeIds`.
- Keep `edges` limited to real GraphSpec nodes.

For branching flows, declare boundaries separately from topology:

```json
{
  "schemaVersion": 2,
  "entryNodeId": "user_input",
  "exitNodeIds": ["query_answer", "clarify_answer"],
  "edges": [
    { "from": "classifier", "to": "query_action", "condition": "route:query_intent" },
    { "from": "classifier", "to": "clarify_answer", "condition": "route:else" }
  ]
}
```

## Node Config Examples

### USER_INPUT

`USER_INPUT` is the designated writer for the reserved `params` namespace.
For a `PAGE_ASSISTANT`, it is not optional: the graph must contain exactly one
`USER_INPUT` node, `entryNodeId` must point to it, `outputAlias` must be
`params`, and every declared field must also appear in `graphSpec.inputSchema`.

Canonical entry node:

```json
{
  "op": "ADD_NODE",
  "node": {
    "id": "user_input",
    "type": "USER_INPUT",
    "name": "User Input",
    "config": {
      "outputAlias": "params",
      "fields": [
        {
          "name": "question",
          "type": "string",
          "required": true,
          "description": "User question",
          "source": "input.message"
        }
      ]
    }
  }
}
```

The matching graph-level schema is:

```json
{
  "type": "object",
  "properties": {
    "question": { "type": "string", "description": "User question" }
  },
  "required": ["question"],
  "additionalProperties": false
}
```

At Runtime this makes `params.question` available to subsequent templates,
parameter extraction and page-action argument mappings. Do not use a bare
`USER_INPUT` node without fields: Studio and Runtime release validation both
reject it for `PAGE_ASSISTANT`.

### LLM

Use a real model instance from `context.availableModels`:

```json
{
  "op": "ADD_NODE",
  "node": {
    "id": "answer",
    "type": "LLM",
    "name": "Answer",
    "config": {
      "modelInstanceId": "<availableModels[0].id>",
      "messages": [
        {"role": "system", "content": "请清晰回答用户的问题。"},
        {"role": "user", "content": "{{ input }}"}
      ]
    }
  }
}
```

Notes:

- `modelInstanceId` is required unless workflow `defaultModelInstanceId` is already set.
- Use the ordered `messages` list for all chat instructions and input templates. Preserve intentionally distinct system messages. Edit the content of the relevant message in place. Do not mirror it in `prompt`, `userPrompt` or `systemPrompt`.
- Put sampling options such as `temperature`, `topP` and `maxTokens` under `modelParams`. Do not use a second `options` object.

### IF_ELSE

Route by structured condition groups. Edge `condition` must match the selected group id (`lastRoute`).

```json
{
  "op": "ADD_NODE",
  "node": {
    "id": "judge",
    "type": "IF_ELSE",
    "name": "Judge Metro Topic",
    "config": {
      "conditionGroups": [
        {
          "id": "metro",
          "logic": "AND",
          "conditions": [
            {
              "left": "input",
              "operator": "contains",
              "right": "地铁"
            }
          ]
        }
      ],
      "defaultRoute": "reject"
    }
  }
}
```

Matching edges:

```json
{ "op": "ADD_EDGE", "edge": { "from": "judge", "to": "answer", "condition": "metro" } }
{ "op": "ADD_EDGE", "edge": { "from": "judge", "to": "reject", "condition": "reject" } }
```

Supported operators include: `contains`, `not_contains`, `equals`, `not_equals`, `empty`, `not_empty`, `gt`, `gte`, `lt`, `lte`.

Condition operands use runtime expressions such as `input`, `params.message`, `lastOutput`, or `nodeOutput.answer`.
Use unwrapped paths for condition operands. Template fields include LLM message `content` and ANSWER `template`.

### INTENT_CLASSIFIER

- `KEYWORD` uses class keywords and does not require a model.
- `LLM` always classifies with the node model or Workflow default model.
- `HYBRID` uses a keyword match first and falls back to the model. For model classification, use `llmPrompt` with `{{ classifierInput }}` to customize the instruction.
- Every class id and `defaultRoute` should have a matching outgoing edge such as `route:query` and `route:else`.
- Classification writes `route` / `lastRoute` without replacing the preceding business `lastOutput`.

### ANSWER

Fixed response template:

```json
{
  "op": "ADD_NODE",
  "node": {
    "id": "reject",
    "type": "ANSWER",
    "name": "Reject Non-Metro",
    "config": {
      "template": "抱歉，我只能回答与地铁相关的问题。"
    }
  }
}
```

### TOOL

Use a real tool from `context.availableTools`:

```json
{
  "op": "ADD_NODE",
  "node": {
    "id": "lookup",
    "type": "TOOL",
    "name": "查询记录",
    "ref": {
      "kind": "TOOL",
      "qualifiedName": "<availableTools[0].qualifiedName>"
    },
    "config": {
      "inputMapping": {}
    }
  }
}
```

Copy the exact reference from the selected tool. If the catalog supplies only a project method name, set `ref.name` and omit `ref.qualifiedName`. Never invent a reference or copy it into `config`. Runtime resolves the full name first and will not switch to a short name after a failed lookup. Keep version pins under platform control.

Use `config.inputMapping` to supply declared tool inputs. For example, `{"inputMapping":{"id":"params.id"}}` supplies an id. To pass the previous output explicitly use `{"inputMapping":{"input":"{{ lastOutput }}"}}`. A nonempty `inputMapping` takes precedence over `args`. Keep numbers, booleans, lists and objects in their original JSON types. Omitted inputs produce an empty object.

### PARAMETER_EXTRACT

Use `extractMode=expression` to project known runtime values without a model, or `extractMode=llm` to parse natural language with the node model / Workflow default model. Declare at least one uniquely named field. Structured results are published as `nodeOutput.<nodeId>.<fieldName>` and keep their number/boolean types for downstream Tool or PAGE_ACTION mappings.

When a detail Tool requires an opaque id but the user only knows a business name, never pass the name into the id field and never invent an id. Build a visible chain:

1. Extract the business name from `params.question`.
2. Call the list/query Tool with that name.
3. Add a `PARAMETER_EXTRACT` node after the query Tool. Use `extractMode=expression` when its declared output schema gives a stable id path; otherwise use `extractMode=llm`, set `inputExpression=nodeOutput.<queryNodeId>`, and use a rendered `userPrompt` containing both `{{ params.question }}` and `{{ nodeOutput.<queryNodeId> }}`. Require exactly one matching `id`; ambiguity or no match must fail instead of guessing.
4. Map `nodeOutput.<idExtractNodeId>.id` into the detail Tool's id argument.

This is the canonical Tool-output-to-Tool-input pattern for “按名称查详情”. It keeps the list call and detail call independently visible in Run/Trace evidence.

### PAGE_ACTION inputs and confirmation

Set `config.routePattern` to the declared route string when needed. Set `config.confirm` to a boolean when specifying a node confirmation policy. The catalog may still require confirmation. Never put catalog fields such as `confirmRequired` into a node config.

For both `TOOL` and `PAGE_ACTION`, a nonempty `inputMapping` object supplies all inputs. Otherwise `args` supplies them. These objects are never merged. Keep trusted page draft mappings exactly aligned with the approved schema, using `params.<field>` per key and no extra arguments. Trusted drafts always require confirmation.

### INTERACTION / PRESENT_OUTPUT

Specify the interaction variant in `config.interactionType`. Omitted or blank values select `COLLECT_INPUT`, which needs fields and pauses for input. Set `PRESENT_OUTPUT` explicitly for a non-blocking card. Keep presentation preferences inside `config.presentation`.

For a bounded result with 1–12 rows and up to six scalar columns, use `component: "TABLE"`. Specify the visible keys in order in `renderSchema.columns`. For example, to compare durations, set `renderSchema` to `{"columns":["team","duration"],"resultView":{"type":"bar","labelIndex":0,"valueIndex":1}}`. Both indices are zero-based. Use distinct columns, comparable numeric values in a single unit, and `line` only for an ordered series. Omit `resultView` for a plain table. A host-specific view needs a key explicitly supplied by the integrator, such as `{"type":"component","key":"team.capacity"}`. Never put executable code or URLs in the graph. Keep the table usable when the host component is absent. These settings affect presentation only.

Keep existing Workflow input keys, actions, validation and routing intact. The platform supplies a compatible A2UI representation for supported forms, single choices, tables and details. Never synthesize surface messages or submit Agent input actions from a workflow.


`PRESENT_OUTPUT` is a non-blocking display node. It does not pause a Workflow and does not accept a user submission. Use it after a structured `PAGE_ACTION` or `TOOL` result so Embed clients receive a formal `ui.requested` event instead of relying on an LLM to turn data into Markdown.

```json
{
  "id": "present_teams",
  "type": "INTERACTION",
  "name": "展示班组列表",
  "config": {
    "interactionType": "PRESENT_OUTPUT",
    "component": "list_card",
    "dataExpression": "nodeOutput.read_table",
    "outputAlias": "presented_teams",
    "behavior": {
      "blocking": false,
      "readonly": true
    },
    "presentation": {
      "mode": "card_only"
    },
    "renderSchema": {
      "titleField": "teamName",
      "itemKey": "id",
      "totalPath": "total",
      "initialVisibleCount": 5,
      "showCount": true
    }
  }
}
```

Rules:

- List/page results use `list_card`; single objects use `output_card`, `card` or `detail`.
- Prefer `dataExpression=nodeOutput.<producerNodeId>` over `lastOutput`; the explicit source is required by business-page AI Coding acceptance.
- Use `card_only` to avoid duplicate Markdown plus card, or `text_and_card` when a short explanation is useful.
- For a display card use `PRESENT_OUTPUT` with non-blocking behavior. Keep any separate request for user input on a supported interaction path and verify its resume behavior.
- A successful debug node is not browser proof. Final acceptance must capture `ui.requested`, the visible card DOM, and the actual business result.

Preferred expression form:

```json
{
  "owner": "nodeOutput.extract_filters.owner",
  "status": "nodeOutput.extract_filters.status"
}
```

`{{ nodeOutput.extract_filters.owner }}` is also supported (rendered via template engine), but prefer the bare expression form above.

Do not hard-code `null` placeholders in setFilters args.

### CODE

Pure computation, no network or files. Use `javascript` for logic, or `expression` for simple field mapping.

```json
{
  "id": "count_items",
  "type": "CODE",
  "name": "统计数量",
  "config": {
    "language": "javascript",
    "inputs": { "items": "nodeOutput.query_stock" },
    "code": "function main(inputs) { return { total: inputs.items.length }; }",
    "outputs": { "total": "number" }
  }
}
```

`{"language":"expression","outputs":{"name":"params.name"}}` maps fields without code.

### LIST_OPERATOR

```json
{
  "id": "low_stock",
  "type": "LIST_OPERATOR",
  "name": "筛选低库存",
  "config": {
    "source": "nodeOutput.query_stock",
    "outputAlias": "picked",
    "operations": [
      { "type": "filter", "logic": "AND", "conditions": [{ "left": "item.quantity", "operator": "lt", "right": "10" }] },
      { "type": "sort", "field": "quantity", "order": "asc" },
      { "type": "limit", "count": 20 }
    ]
  }
}
```

Output fields: `items`, `count`, `first`, `last`.

### LOOP

```json
{
  "id": "each_order",
  "type": "LOOP",
  "name": "逐个处理订单",
  "config": {
    "mode": "FOREACH",
    "collection": "params.orders",
    "itemAlias": "item",
    "indexAlias": "index",
    "outputAlias": "results",
    "bodyOutput": "lastOutput",
    "maxIterations": 100,
    "parallelism": 1,
    "errorMode": "TERMINATE",
    "bodyEntry": "handle_order",
    "bodyExit": "handle_order",
    "bodyNodeIds": ["handle_order"]
  }
}
```

Rules:

- Body nodes have no edges to or from nodes outside the loop. The LOOP node has one `always` edge to the next step.
- `errorMode`: `TERMINATE` (stop on first failure), `SKIP` (drop failed items) or `KEEP` (keep failed items in results).
- The loop output (`var.results`) is a list; follow it with `LIST_OPERATOR` to count or filter results.

### PARALLEL

`{"maxConcurrency":4,"failureMode":"FAIL_FAST"}`. Give it two or more `always` edges to branch nodes and join the branches on one `VARIABLE_AGGREGATOR` node. Give each branch tool its own `outputAlias`.

### HUMAN_APPROVAL

```json
{
  "id": "confirm_create",
  "type": "HUMAN_APPROVAL",
  "name": "确认新建客户",
  "config": {
    "title": "确认新建客户",
    "prompt": "将新建客户 {{ params.name }}，确认吗？",
    "timeoutSeconds": 3600
  }
}
```

Route outgoing edges with `route:approved` and `route:rejected`. Place the approval before the action it protects. To require named approvers on a supported channel, set `approverMode` to `ASSIGNED` and provide `approverUsers` or `approverRoles`. Preserve the authorized approver list and the absence of `timeoutSeconds` when editing. An omitted timeout allows 24 hours for named approval and one hour for runner confirmation. The example explicitly sets one hour.

`onTimeout` accepts only `fail` (default) or `route_timeout`. The latter requires a `route:timeout` edge. A timeout cannot grant approval.

### KNOWLEDGE_RETRIEVAL

Use an authorized `knowledgeBaseCodes` list and a `query` expression. Always write `evidencePolicy`. Use `REQUIRED` by default and connect both `route:evidence` and `route:no_evidence`. The second branch must lead to a deterministic `ANSWER` explaining that no usable evidence was found. Use `OPTIONAL` only when the workflow is explicitly allowed to continue without evidence.

### KNOWLEDGE_WRITE

`{"knowledgeBaseCode":"<code from context>","titleExpression":"标题模板","contentExpression":"lastOutput"}`. It is a write; only use it when the requirement asks to save content into a knowledge base.

### SUB_WORKFLOW

`{"workflowId":"<published workflow id>","versionId":<published version id>,"inputs":{"name":"params.name"}}`. The child must be published and both `workflowId` and `versionId` are required. When you don't know the id, emit a placeholder with `needsConfiguration=true` and a `placeholderReason` naming the workflow to choose.

### Variables

`params.<field>`, `nodeOutput.<nodeId>`, `var.<outputAlias>`, `sys.userId` / `sys.projectCode` / `sys.today` / `sys.now` / `sys.runId`, and `env.<name>` (workflow environment variables, read-only, set on the workflow, not from the request).

IF_ELSE operators: `equals`, `not_equals`, `contains`, `not_contains`, `starts_with`, `ends_with`, `in`, `not_in`, `regex`, `gt`, `gte`, `lt`, `lte`, `empty`, `not_empty`, `exists`, `is_number`, `is_text`, `is_list`, `is_object`, `is_boolean`.

## Patch Operations

### ADD_NODE

Requires `node.id` and supported `node.type`.

Optional fields: `name`, `description`, `ref`, `config`, schemas, retry/errorPolicy.

The canvas node is always projected from GraphSpec. With `layout.autoLayout=true` (default), the full canvas is rearranged; with `false`, existing coordinates are preserved and only nodes without coordinates are placed.

### UPDATE_NODE

Requires `nodeId`.

Provide either:

- `patch` map with partial fields, or
- `node` object (id ignored)

`config` and other nested maps merge deeply into the existing node. Updating `id` is rejected.

### DELETE_NODE

Requires `nodeId`.

Removes connected edges from GraphSpec and canvas.

### ADD_EDGE

Requires `edge.from` and `edge.to`.

Rules:

- both endpoints must be real node ids in the same GraphSpec
- `START` and `END` endpoints are rejected
- duplicate `(from,to,condition)` edges are rejected

Optional: `condition`, `sourceHandle`, `targetHandle`, `priority`, explicit `id`.

For `IF_ELSE`, set `condition` to the route id (`metro`, `reject`, etc.).

### DELETE_EDGE

Requires `edgeId`.

### UPDATE_EDGE

Requires `edgeId` plus a partial `patch`. Use canonical `from` / `to`; changing the edge id is rejected.

### SET_ENTRY_NODE

Requires `entryNodeId`, a node id that already exists.

### SET_EXIT_NODES

Requires `exitNodeIds`, an array of existing terminal node ids. The full list is replaced atomically.

## Validation Modes

Use release validation through AI Coding:

- current draft: `POST .../validate` with `mode=CURRENT`
- proposed graph: `POST .../validate` with `mode=PROPOSED` and `graphSpec`

Patch dry-run also returns `validation` for the proposed graph.

## Walkthrough: Metro-Only Q&A Workflow

Goal: if the user asks a metro-related question, call LLM to answer; otherwise reject.

Assumptions:

- You already created the workflow and read `/context`.
- `availableModels[0].id` is a valid LLM instance id.

Patch preview example:

```json
{
  "dryRun": true,
  "operations": [
    {
      "op": "ADD_NODE",
      "node": {
        "id": "input",
        "type": "USER_INPUT",
        "name": "Input",
        "config": {
          "outputAlias": "params",
          "fields": [
            { "name": "question", "type": "string", "required": true, "source": "input.message" }
          ]
        }
      }
    },
    {
      "op": "ADD_NODE",
      "node": {
        "id": "judge",
        "type": "IF_ELSE",
        "name": "Metro Topic Judge",
        "config": {
          "conditionGroups": [
            {
              "id": "metro",
              "logic": "AND",
              "conditions": [
                { "left": "input", "operator": "contains", "right": "地铁" }
              ]
            }
          ],
          "defaultRoute": "reject"
        }
      }
    },
    {
      "op": "ADD_NODE",
      "node": {
        "id": "answer",
        "type": "LLM",
        "name": "Metro Answer",
        "config": {
          "modelInstanceId": "<availableModels[0].id>",
          "messages": [
            {"role": "system", "content": "你是地铁问答助手，只回答与中国城市地铁相关的问题。"},
            {"role": "user", "content": "{{ input }}"}
          ]
        }
      }
    },
    {
      "op": "ADD_NODE",
      "node": {
        "id": "reject",
        "type": "ANSWER",
        "name": "Reject",
        "config": {
          "template": "抱歉，我只能回答与地铁相关的问题。"
        }
      }
    },
    { "op": "ADD_EDGE", "edge": { "from": "input", "to": "judge" } },
    { "op": "ADD_EDGE", "edge": { "from": "judge", "to": "answer", "condition": "metro" } },
    { "op": "ADD_EDGE", "edge": { "from": "judge", "to": "reject", "condition": "reject" } },
    { "op": "SET_ENTRY_NODE", "entryNodeId": "input" },
    { "op": "SET_EXIT_NODES", "exitNodeIds": ["answer", "reject"] }
  ]
}
```

Suggested debug cases after save:

- metro case: `"广州地铁末班车几点"`
- reject case: `"今天天气怎么样"`

## Common Failure Patterns

- missing `entryNodeId`
- unsupported node type
- dangling edge endpoint
- LLM node without `modelInstanceId` when workflow default model is absent
- invented `modelInstanceId` not present in `availableModels`
- IF_ELSE edge `condition` not matching route id
- PAGE_ACTION node with invalid page/action catalog mapping

Fix graph semantics first, then save.
