"""P1 developer-platform tests for Python SDK: cyclic graphs, reducers, dynamic map, time-travel, prompts, fallback, middleware/handoff, eval, tracing."""
from __future__ import annotations

import json
import httpx
import pytest

from reachai_fastapi import (
    ChatOptions,
    EvalCase,
    EvalOutcome,
    LocalGraphRunner,
    ReachAgent,
    ReachAiClient,
    ReachEvalRunner,
    ReachGraph,
    ReachTracer,
    WorkflowRunOptions,
    reach_traceable,
)


def test_graph_and_agent_p1_dsl_fields() -> None:
    graph = (
        ReachGraph("p1-py-flow")
        .state_reducer("tags", "append")
        .state_reducer("scoreSum", "sum")
        .dynamic_parallel("fan", "params.scores", item_alias="item", index_alias="idx", max_items=16, max_concurrency=4, join_node_id="join")
        .variable_assign("worker", operations=[{"target": "var.tags", "operator": "append", "value": "i={{ var.idx }}"}])
        .sub_workflow("child", "wf_child", version_id=2, allow_pause=True)
        .answer("join", "done")
        .edge("fan", "worker")
        .edge("worker", "join")
        .cyclic_edge("join", "worker", "route:retry", max_traversals=4)
        .edge("join", "child")
        .exits("child")
    )
    spec = graph.to_dict()
    assert spec["stateSchema"] == {"reducers": {"tags": "append", "scoreSum": "sum"}}
    fan_node = next(n for n in spec["nodes"] if n["id"] == "fan")
    assert fan_node["config"]["mode"] == "DYNAMIC_MAP"
    assert fan_node["config"]["maxItems"] == 16
    child_node = next(n for n in spec["nodes"] if n["id"] == "child")
    assert child_node["config"]["allowPause"] is True
    loop_edge = next(e for e in spec["edges"] if e.get("allowLoop"))
    assert loop_edge["maxTraversals"] == 4

    specialist = ReachAgent.define("refund_specialist").instructions("Handle refunds").model("primary_llm").build()
    triage = (
        ReachAgent.define("triage_agent")
        .instructions("Route requests")
        .model("primary_llm")
        .handoff(specialist)
        .context_prompt_template("User={{ userId }}")
        .allow_tools_for_role("support", "order_query")
        .deny_tools("wipe_db")
        .redact_pii("PHONE", "EMAIL")
        .output_blocked_keywords("INTERNAL_SECRET")
        .before_model_capability("orders.guard.before")
        .after_model_capability("orders.guard.after")
        .build()
    )
    payload = triage.to_dict()
    assert payload["handoffAgents"] == ["refund_specialist"]
    assert payload["middleware"]["redactPii"] == ["PHONE", "EMAIL"]
    assert payload["middleware"]["beforeModelCapability"] == "orders.guard.before"


def test_local_runner_cyclic_dynamic_map_reducers_and_time_travel() -> None:
    cyclic = (
        ReachGraph("py-cyclic")
        .variable_assign("inc", operations=[{"target": "var.count", "operator": "increment", "value": 1}])
        .if_else("check", [{"id": "done", "logic": "AND", "conditions": [{"left": "var.count", "operator": "gte", "right": 3}]}], default_route="retry")
        .answer("finish", "COUNT={{ var.count }}")
        .edge("inc", "check")
        .on_route("check", "done", "finish")
        .cyclic_edge("check", "inc", "route:retry", max_traversals=5)
        .exits("finish")
    )
    runner = LocalGraphRunner()
    res = runner.run_sync(cyclic, {})
    assert res.success, res.error_message
    assert res.answer == "COUNT=3"
    assert res.visited_node_ids == ["inc", "check", "inc", "check", "inc", "check", "finish"]

    dyn = (
        ReachGraph("py-dyn-map")
        .state_reducer("tags", "append")
        .state_reducer("scoreSum", "sum")
        .dynamic_parallel("fan", "params.scores", item_alias="item", index_alias="idx", join_node_id="join")
        .variable_assign(
            "worker",
            assignments={"var.scoreSum": "var.item"},
            operations=[{"target": "var.tags", "operator": "append", "value": "i{{ var.idx }}={{ var.item }}"}],
        )
        .answer("join", "SUM={{ var.scoreSum }};TAGS={{ var.tags }}")
        .edge("fan", "worker")
        .edge("worker", "join")
        .exits("join")
    )
    dyn_res = runner.run_sync(dyn, {"scores": [10, 20, 5]})
    assert dyn_res.success, dyn_res.error_message
    assert "SUM=35" in (dyn_res.answer or "")
    assert "i2=5" in (dyn_res.answer or "")

    # Breakpoints + resume + local time-travel fork
    tt_graph = (
        ReachGraph("py-tt")
        .variable_assign("s1", assignments={"var.tier": "STANDARD"})
        .variable_assign("s2", assignments={"var.note": "tier={{ var.tier }}"})
        .answer("done", "FINAL={{ var.note }}")
        .edge("s1", "s2")
        .edge("s2", "done")
        .exits("done")
    )
    paused = runner.run_sync(tt_graph, {}, interrupt_before=["s2"])
    assert paused.waiting
    assert paused.code == "LOCAL_GRAPH_INTERRUPTED_BEFORE"
    assert paused.waiting_node_id == "s2"
    resumed = runner.resume_sync(paused, values={"var.tier": "VIP"})
    assert resumed.success
    assert resumed.answer == "FINAL=tier=VIP"

    forked = runner.fork_and_replay_sync(tt_graph, resumed.step_checkpoints[0], {"var.tier": "ENTERPRISE"})
    assert forked.success
    assert forked.answer == "FINAL=tier=ENTERPRISE"


@pytest.mark.asyncio
async def test_client_checkpoints_prompts_fallback_eval_and_tracer() -> None:
    seen: list[tuple[str, str, dict]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content.decode("utf-8")) if request.content else {}
        seen.append((request.method, request.url.path, body))
        p = request.url.path
        if p.endswith("/checkpoints"):
            return httpx.Response(200, json={"code": 200, "data": {"items": [{"id": "cp_1", "stepIndex": 1, "nodeId": "n1"}]}})
        if p.endswith("/checkpoints/cp_1"):
            return httpx.Response(200, json={"code": 200, "data": {"id": "cp_1", "stepIndex": 1, "context": {"var": {"x": 1}}}})
        if p.endswith("/state"):
            return httpx.Response(200, json={"code": 200, "data": {"checkpoint": {"id": "cp_2"}, "forkedExecution": {"executionId": "exec_fork", "status": "COMPLETED", "success": True, "answer": "ok"}}})
        if p.endswith("/recover"):
            return httpx.Response(200, json={"code": 200, "data": {"executionId": "exec_1", "status": "COMPLETED", "success": True, "answer": "recovered"}})
        if p.endswith("/feedback") and request.method == "POST":
            return httpx.Response(200, json={"code": 200, "data": {"id": "fb_1", "key": body["key"], "score": body.get("score")}})
        if p.endswith("/feedback") and request.method == "GET":
            return httpx.Response(200, json={"code": 200, "data": {"items": [{"id": "fb_1", "key": "ci_eval"}]}})
        if p.endswith("/spans"):
            return httpx.Response(200, json={"code": 200, "data": {"accepted": len(body.get("spans", []))}})
        if p.endswith("/prompts/get"):
            return httpx.Response(
                200,
                json={
                    "code": 200,
                    "data": {
                        "promptKey": "order_reply",
                        "version": 2,
                        "resolvedLabel": "production",
                        "modelAlias": "primary_llm",
                        "systemTemplate": "Sys",
                        "userTemplate": "Hi {{name}}",
                        "contentDigest": "dig_1",
                    },
                },
            )
        if p.endswith("/prompts/render"):
            if body.get("variables", {}).get("mode") == "multi":
                return httpx.Response(
                    200,
                    json={
                        "code": 200,
                        "data": {
                            "promptKey": "order_reply",
                            "version": 3,
                            "resolvedLabel": "canary",
                            "contentDigest": "dig_2",
                            "systemPrompt": "Sys",
                            "userPrompt": "Fallback",
                            "messages": [
                                {"role": "system", "content": "Sys"},
                                {"role": "user", "content": "Turn 1"},
                                {"role": "assistant", "content": "Ack"},
                                {"role": "user", "content": "Hi Multi"},
                            ],
                            "resolvedVariables": {"mode": "multi"},
                        },
                    },
                )
            return httpx.Response(200, json={"code": 200, "data": {"promptKey": "order_reply", "versionNo": 2, "label": "production", "modelAlias": "primary_llm", "systemPrompt": "Sys", "userPrompt": "Hi Alice", "digest": "dig_legacy"}})
        if p.endswith("/model/chat"):
            return httpx.Response(200, json={"code": 200, "data": {"content": "ok", "model": "backup"}})
        if p.endswith("/model/embed"):
            return httpx.Response(200, json={"code": 200, "data": {"model": "e", "provider": "p", "dimension": 2, "embeddings": [[0.1, 0.2]]}})
        if p.endswith("/model/rerank"):
            return httpx.Response(200, json={"code": 200, "data": {"results": [{"index": 0, "score": 0.9, "document": "d"}]}})
        return httpx.Response(200, json={"code": 200, "data": {"executionId": "exec_1", "status": "WAITING_INPUT", "waiting": True}})

    transport = httpx.MockTransport(handler)
    async with httpx.AsyncClient(transport=transport) as http:
        client = ReachAiClient("https://reach.example.com", "orders", "ak_1", "sk_1", http=http)

        run_res = await client.run_workflow("wf1", {"k": "v"}, WorkflowRunOptions(interrupt_before=["n2"]))
        assert run_res.waiting
        assert seen[0][2]["interruptBefore"] == ["n2"]

        cps = await client.workflows.list_checkpoints("exec_1")
        assert len(cps) == 1 and cps[0]["id"] == "cp_1"
        cp_detail = await client.workflows.get_checkpoint("exec_1", "cp_1")
        assert cp_detail["id"] == "cp_1"

        patched = await client.workflows.update_state("exec_1", checkpoint_id="cp_1", values={"x": 9}, fork_and_run=True)
        assert patched["forked_execution"].execution_id == "exec_fork"

        rec = await client.workflows.recover("exec_1", checkpoint_id="cp_1")
        assert rec.answer == "recovered"

        tpl = await client.get_prompt("order_reply", label="production")
        assert tpl.version == 2 and tpl.version_no == 2
        assert tpl.resolved_label == "production" and tpl.label == "production"
        assert tpl.system_template == "Sys" and tpl.system_prompt == "Sys"
        assert tpl.user_template == "Hi {{name}}" and tpl.user_prompt == "Hi {{name}}"
        assert tpl.content_digest == "dig_1" and tpl.digest == "dig_1"

        rendered = await client.render_prompt("order_reply", {"name": "Alice"}, label="production")
        assert rendered.version == 2 and rendered.content_digest == "dig_legacy"
        msgs = rendered.to_chat_messages()
        assert len(msgs) == 2 and msgs[1].content == "Hi Alice"

        multi_rendered = await client.render_prompt("order_reply", {"mode": "multi"}, label="canary")
        multi_msgs = multi_rendered.to_chat_messages()
        assert len(multi_msgs) == 4
        assert multi_msgs[2].role == "assistant" and multi_msgs[3].content == "Hi Multi"
        assert multi_rendered.resolved_label == "canary" and multi_rendered.label == "canary"

        await client.chat("primary_llm", msgs, ChatOptions(fallback_aliases=["backup_llm"]))
        await client.embed("emb_1", ["hi"], fallback_aliases=["emb_2"])
        await client.rerank("rr_1", "q", ["d"], 1, fallback_aliases=["rr_2"])
        assert any(path.endswith("/model/chat") and body.get("fallbackAliases") == ["backup_llm"] for _, path, body in seen)

        # EvalRunner + CI_EVAL feedback
        report = await ReachEvalRunner.evaluate(
            [EvalCase(id="c1", input={"q": "hi"}, expected_output="hello world")],
            lambda _c: EvalOutcome(output="hello world", visited_nodes=("n1", "n2"), execution_id="exec_1"),
            [
                ReachEvalRunner.exact_match(),
                ReachEvalRunner.visited_nodes("n1", "n2"),
                ReachEvalRunner.did_not_visit("bad"),
                ReachEvalRunner.step_count_at_most(4),
            ],
            workflows=client.workflows,
        )
        report.assert_pass_rate_at_least(1.0)
        assert len(await client.workflows.list_feedback("exec_1")) == 1

        # Tracer + @reach_traceable + flush
        tracer = ReachTracer()

        @reach_traceable("inner_op", tracer=tracer)
        async def _inner(x: int) -> int:
            return x * 2

        with tracer.span("outer_op", {"tenant": "t1"}):
            assert await _inner(21) == 42

        with pytest.raises(RuntimeError, match="py_boom"):
            with tracer.span("err_op"):
                raise RuntimeError("py_boom")

        snap = tracer.snapshot_spans()
        assert len(snap) == 3
        assert snap[0]["parentSpanId"] == snap[1]["spanId"]
        assert "startTimeEpochMs" in snap[0] and "endTimeEpochMs" in snap[0]
        assert snap[2]["attributes"]["exception.message"] == "py_boom"
        assert snap[2]["error"] == "py_boom"
        flushed = await tracer.flush_to_execution(client.workflows, "exec_1")
        assert flushed == 3
        assert tracer.snapshot_spans() == []
