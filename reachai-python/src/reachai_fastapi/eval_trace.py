"""CI evaluation assertions, trajectory verification, and lightweight OTLP-compatible client tracing for Python."""
from __future__ import annotations

import asyncio
import contextvars
import functools
import inspect
import json
import time
import uuid
from contextlib import contextmanager
from dataclasses import dataclass, field
from typing import Any, Callable, Generic, Iterator, TypeVar

from .workflow import ReachWorkflowClient

O = TypeVar("O")
F = TypeVar("F", bound=Callable[..., Any])


@dataclass(frozen=True)
class EvalCase(Generic[O]):
    id: str
    input: dict[str, Any]
    expected_output: O | None = None
    metadata: dict[str, Any] = field(default_factory=dict)


@dataclass(frozen=True)
class EvalOutcome(Generic[O]):
    output: O | None
    visited_nodes: tuple[str, ...] = ()
    execution_id: str | None = None
    metrics: dict[str, Any] = field(default_factory=dict)


@dataclass(frozen=True)
class CaseResult(Generic[O]):
    case_id: str
    passed: bool
    outcome: EvalOutcome[O]
    failures: tuple[str, ...] = ()
    duration_ms: int = 0


@dataclass(frozen=True)
class SuiteReport(Generic[O]):
    total: int
    passed: int
    results: tuple[CaseResult[O], ...]

    @property
    def pass_rate(self) -> float:
        return 1.0 if self.total == 0 else self.passed / self.total

    def assert_pass_rate_at_least(self, min_pass_rate: float) -> None:
        if self.pass_rate + 1e-9 < min_pass_rate:
            details = [f"[{r.case_id}: {list(r.failures)}]" for r in self.results if not r.passed]
            raise AssertionError(
                f"CI eval pass rate {self.pass_rate:.3f} < required {min_pass_rate:.3f}: {' '.join(details)}"
            )


AssertionFn = Callable[[EvalCase[Any], EvalOutcome[Any]], str | None]


class ReachEvalRunner:
    """Programmatic CI evaluation runner with trajectory assertions and optional platform feedback reporting."""

    @staticmethod
    def exact_match() -> AssertionFn:
        def _check(case: EvalCase[Any], outcome: EvalOutcome[Any]) -> str | None:
            if outcome.output == case.expected_output:
                return None
            return f"Expected exact output {case.expected_output!r} but got {outcome.output!r}"

        return _check

    @staticmethod
    def contains_all(*substrings: str) -> AssertionFn:
        def _check(_case: EvalCase[Any], outcome: EvalOutcome[Any]) -> str | None:
            text = "" if outcome.output is None else str(outcome.output)
            for sub in substrings:
                if sub not in text:
                    return f"Output did not contain required text: {sub!r}"
            return None

        return _check

    @staticmethod
    def json_field_equals(field_name: str, expected_value: Any) -> AssertionFn:
        def _check(_case: EvalCase[Any], outcome: EvalOutcome[Any]) -> str | None:
            obj = outcome.output
            if isinstance(obj, str):
                try:
                    obj = json.loads(obj)
                except Exception as exc:
                    return f"Invalid JSON output: {exc}"
            if not isinstance(obj, dict) or field_name not in obj:
                return f"JSON output missing field '{field_name}'"
            if obj[field_name] != expected_value:
                return f"Field '{field_name}' expected {expected_value!r} but got {obj[field_name]!r}"
            return None

        return _check

    @staticmethod
    def visited_nodes(*required_nodes: str) -> AssertionFn:
        def _check(_case: EvalCase[Any], outcome: EvalOutcome[Any]) -> str | None:
            for req in required_nodes:
                if req not in outcome.visited_nodes:
                    return f"Expected trajectory to visit '{req}', visited={list(outcome.visited_nodes)}"
            return None

        return _check

    @staticmethod
    def did_not_visit(*forbidden_nodes: str) -> AssertionFn:
        def _check(_case: EvalCase[Any], outcome: EvalOutcome[Any]) -> str | None:
            for bad in forbidden_nodes:
                if bad in outcome.visited_nodes:
                    return f"Trajectory unexpectedly visited forbidden node '{bad}'"
            return None

        return _check

    @staticmethod
    def step_count_at_most(max_steps: int) -> AssertionFn:
        def _check(_case: EvalCase[Any], outcome: EvalOutcome[Any]) -> str | None:
            if len(outcome.visited_nodes) > max_steps:
                return f"Trajectory step count {len(outcome.visited_nodes)} exceeded limit {max_steps}"
            return None

        return _check

    @classmethod
    async def evaluate(
        cls,
        cases: list[EvalCase[O]],
        executor: Callable[[EvalCase[O]], Any],
        assertions: list[AssertionFn],
        *,
        workflows: ReachWorkflowClient | None = None,
        eval_key: str = "ci_eval",
    ) -> SuiteReport[O]:
        results: list[CaseResult[O]] = []
        passed_count = 0
        for case in cases:
            started = time.monotonic()
            failures: list[str] = []
            try:
                raw = executor(case)
                outcome = await raw if inspect.isawaitable(raw) else raw
                if not isinstance(outcome, EvalOutcome):
                    outcome = EvalOutcome(output=outcome)
                for fn in assertions:
                    err = fn(case, outcome)
                    if err:
                        failures.append(str(err))
            except Exception as exc:
                outcome = EvalOutcome(output=None)
                failures.append(f"Exception: {exc}")
            duration_ms = max(0, int((time.monotonic() - started) * 1000))
            passed = not failures
            if passed:
                passed_count += 1
            results.append(CaseResult(case.id, passed, outcome, tuple(failures), duration_ms))
            if workflows is not None and outcome.execution_id:
                await workflows.submit_feedback(
                    outcome.execution_id,
                    eval_key or "ci_eval",
                    score=1.0 if passed else 0.0,
                    value="PASS" if passed else "FAIL",
                    source="CI_EVAL",
                    comment="CI evaluation passed" if passed else "; ".join(failures),
                )
        return SuiteReport(total=len(cases), passed=passed_count, results=tuple(results))

    @classmethod
    def evaluate_sync(
        cls,
        cases: list[EvalCase[O]],
        executor: Callable[[EvalCase[O]], Any],
        assertions: list[AssertionFn],
        *,
        workflows: ReachWorkflowClient | None = None,
        eval_key: str = "ci_eval",
    ) -> SuiteReport[O]:
        return asyncio.run(cls.evaluate(cases, executor, assertions, workflows=workflows, eval_key=eval_key))


class ReachTracer:
    """Async-safe nested client span recorder compatible with ReachAI execution OTLP spans."""

    def __init__(self) -> None:
        self._spans: list[dict[str, Any]] = []
        self._stack: contextvars.ContextVar[tuple[str, ...]] = contextvars.ContextVar(
            f"reach_tracer_stack_{id(self)}", default=()
        )

    @contextmanager
    def span(self, name: str, attributes: dict[str, Any] | None = None) -> Iterator[dict[str, Any]]:
        span_id = uuid.uuid4().hex[:16]
        stack = self._stack.get()
        parent_id = stack[-1] if stack else None
        token = self._stack.set(stack + (span_id,))
        started_ms = int(time.time() * 1000)
        record: dict[str, Any] = {
            "spanId": span_id,
            "name": (name or "client.span").strip(),
            "status": "OK",
            "startTimeEpochMs": started_ms,
        }
        if parent_id:
            record["parentSpanId"] = parent_id
        if attributes:
            record["attributes"] = dict(attributes)
        try:
            yield record
        except Exception as exc:
            err_msg = str(exc) or type(exc).__name__
            record["status"] = "ERROR"
            record["error"] = err_msg
            attrs = dict(record["attributes"]) if isinstance(record.get("attributes"), dict) else {}
            attrs["exception.message"] = err_msg
            record["attributes"] = attrs
            raise
        finally:
            self._stack.reset(token)
            ended_ms = int(time.time() * 1000)
            record["endTimeEpochMs"] = ended_ms
            record["durationMs"] = max(0, ended_ms - started_ms)
            self._spans.append(record)

    def traceable(self, name: str | None = None, attributes: dict[str, Any] | None = None) -> Callable[[F], F]:
        def _decorator(func: F) -> F:
            span_name = name or func.__name__
            if inspect.iscoroutinefunction(func):
                @functools.wraps(func)
                async def _async_wrapper(*args: Any, **kwargs: Any) -> Any:
                    with self.span(span_name, attributes):
                        return await func(*args, **kwargs)

                return _async_wrapper  # type: ignore[return-value]

            @functools.wraps(func)
            def _sync_wrapper(*args: Any, **kwargs: Any) -> Any:
                with self.span(span_name, attributes):
                    return func(*args, **kwargs)

            return _sync_wrapper  # type: ignore[return-value]

        return _decorator

    def snapshot_spans(self) -> list[dict[str, Any]]:
        return [dict(s) for s in self._spans]

    def clear(self) -> None:
        self._spans.clear()

    async def flush_to_execution(self, workflows: ReachWorkflowClient, execution_id: str) -> int:
        if not self._spans:
            return 0
        pending = list(self._spans)
        self._spans.clear()
        sent = 0
        for i in range(0, len(pending), 64):
            batch = pending[i : i + 64]
            await workflows.append_client_spans(execution_id, batch)
            sent += len(batch)
        return sent


_DEFAULT_TRACER = ReachTracer()


def reach_traceable(
    name: str | None = None,
    *,
    tracer: ReachTracer | None = None,
    attributes: dict[str, Any] | None = None,
) -> Callable[[F], F]:
    """Decorator recording sync or async function invocations into a ReachTracer."""
    return (tracer or _DEFAULT_TRACER).traceable(name=name, attributes=attributes)
