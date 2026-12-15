import { AsyncLocalStorage } from 'node:async_hooks';
import { randomUUID } from 'node:crypto';
import { ReachWorkflowClient } from './workflow';

export interface EvalCase<O = unknown> {
  id: string;
  input: Record<string, unknown>;
  expectedOutput?: O;
  metadata?: Record<string, unknown>;
}

export interface EvalOutcome<O = unknown> {
  output?: O;
  visitedNodes?: string[];
  executionId?: string;
  metrics?: Record<string, unknown>;
}

export type CaseAssertion<O = unknown> = (testCase: EvalCase<O>, outcome: EvalOutcome<O>) => string | null | undefined;

export interface CaseResult<O = unknown> {
  caseId: string;
  passed: boolean;
  outcome: EvalOutcome<O>;
  failures: string[];
  durationMs: number;
}

export interface SuiteReport<O = unknown> {
  total: number;
  passed: number;
  passRate: number;
  results: CaseResult<O>[];
  assertPassRateAtLeast(minPassRate: number): void;
}

export class ReachEvalRunner {
  static exactMatch<O = unknown>(): CaseAssertion<O> {
    return (testCase, outcome) =>
      JSON.stringify(outcome.output) === JSON.stringify(testCase.expectedOutput)
        ? null
        : `Expected exact output ${JSON.stringify(testCase.expectedOutput)} but got ${JSON.stringify(outcome.output)}`;
  }

  static containsAll<O = unknown>(...substrings: string[]): CaseAssertion<O> {
    return (_testCase, outcome) => {
      const text = outcome.output === undefined || outcome.output === null ? '' : String(outcome.output);
      for (const sub of substrings) {
        if (!text.includes(sub)) return `Output did not contain required text: ${sub}`;
      }
      return null;
    };
  }

  static jsonFieldEquals<O = unknown>(fieldName: string, expectedValue: unknown): CaseAssertion<O> {
    return (_testCase, outcome) => {
      let obj: unknown = outcome.output;
      if (typeof obj === 'string') {
        try {
          obj = JSON.parse(obj);
        } catch (err) {
          return `Invalid JSON output: ${err instanceof Error ? err.message : String(err)}`;
        }
      }
      if (!obj || typeof obj !== 'object' || Array.isArray(obj)) {
        return `JSON output is not an object for field '${fieldName}'`;
      }
      const actual = (obj as Record<string, unknown>)[fieldName];
      if (actual === undefined) return `JSON output missing field '${fieldName}'`;
      return JSON.stringify(actual) === JSON.stringify(expectedValue)
        ? null
        : `Field '${fieldName}' expected ${JSON.stringify(expectedValue)} but got ${JSON.stringify(actual)}`;
    };
  }

  static visitedNodes<O = unknown>(...requiredNodes: string[]): CaseAssertion<O> {
    return (_testCase, outcome) => {
      const visited = outcome.visitedNodes || [];
      for (const req of requiredNodes) {
        if (!visited.includes(req)) {
          return `Expected trajectory to visit '${req}', visited=${JSON.stringify(visited)}`;
        }
      }
      return null;
    };
  }

  static didNotVisit<O = unknown>(...forbiddenNodes: string[]): CaseAssertion<O> {
    return (_testCase, outcome) => {
      const visited = outcome.visitedNodes || [];
      for (const bad of forbiddenNodes) {
        if (visited.includes(bad)) return `Trajectory unexpectedly visited forbidden node '${bad}'`;
      }
      return null;
    };
  }

  static stepCountAtMost<O = unknown>(maxSteps: number): CaseAssertion<O> {
    return (_testCase, outcome) => {
      const count = (outcome.visitedNodes || []).length;
      return count <= maxSteps ? null : `Trajectory step count ${count} exceeded limit ${maxSteps}`;
    };
  }

  static async evaluate<O = unknown>(
    cases: EvalCase<O>[],
    executor: (testCase: EvalCase<O>) => EvalOutcome<O> | Promise<EvalOutcome<O>>,
    assertions: CaseAssertion<O>[],
    options: { workflows?: ReachWorkflowClient; evalKey?: string } = {},
  ): Promise<SuiteReport<O>> {
    const results: CaseResult<O>[] = [];
    let passedCount = 0;

    for (const c of cases) {
      const started = Date.now();
      const failures: string[] = [];
      let outcome: EvalOutcome<O> = {};
      try {
        outcome = (await executor(c)) || {};
        for (const fn of assertions) {
          const err = fn(c, outcome);
          if (err) failures.push(err);
        }
      } catch (err) {
        failures.push(`Exception: ${err instanceof Error ? err.message : String(err)}`);
      }
      const durationMs = Math.max(0, Date.now() - started);
      const passed = failures.length === 0;
      if (passed) passedCount++;
      results.push({ caseId: c.id, passed, outcome, failures, durationMs });

      if (options.workflows && outcome.executionId) {
        await options.workflows.submitFeedback(outcome.executionId, {
          key: options.evalKey || 'ci_eval',
          score: passed ? 1.0 : 0.0,
          value: passed ? 'PASS' : 'FAIL',
          source: 'CI_EVAL',
          comment: passed ? 'CI evaluation passed' : failures.join('; '),
        });
      }
    }

    const total = cases.length;
    const passRate = total === 0 ? 1.0 : passedCount / total;
    return {
      total,
      passed: passedCount,
      passRate,
      results,
      assertPassRateAtLeast(minPassRate: number): void {
        if (passRate + 1e-9 < minPassRate) {
          const details = results
            .filter((r) => !r.passed)
            .map((r) => `[${r.caseId}: ${r.failures.join('; ')}]`)
            .join(' ');
          throw new Error(`CI eval pass rate ${passRate.toFixed(3)} < required ${minPassRate.toFixed(3)}: ${details}`);
        }
      },
    };
  }
}

export class ReachTracer {
  private readonly spans: Array<Record<string, unknown>> = [];
  private readonly storage = new AsyncLocalStorage<string[]>();

  async trace<T>(
    name: string,
    fn: () => T | Promise<T>,
    attributes?: Record<string, unknown>,
  ): Promise<T> {
    const stack = this.storage.getStore() || [];
    const spanId = randomUUID().replace(/-/g, '').slice(0, 16);
    const parentSpanId = stack.length ? stack[stack.length - 1] : undefined;
    const started = Date.now();
    const record: Record<string, unknown> = {
      spanId,
      ...(parentSpanId ? { parentSpanId } : {}),
      name: (name || 'client.span').trim(),
      status: 'OK',
      startTimeEpochMs: started,
      ...(attributes && Object.keys(attributes).length ? { attributes: { ...attributes } } : {}),
    };

    try {
      return await this.storage.run([...stack, spanId], async () => await fn());
    } catch (err) {
      const errMsg = err instanceof Error ? err.message : String(err);
      record.status = 'ERROR';
      record.error = errMsg;
      const existingAttrs =
        record.attributes && typeof record.attributes === 'object' && !Array.isArray(record.attributes)
          ? (record.attributes as Record<string, unknown>)
          : {};
      record.attributes = { ...existingAttrs, 'exception.message': errMsg };
      throw err;
    } finally {
      const ended = Date.now();
      record.endTimeEpochMs = ended;
      record.durationMs = Math.max(0, ended - started);
      this.spans.push(record);
    }
  }

  snapshotSpans(): Array<Record<string, unknown>> {
    return this.spans.map((s) => ({ ...s }));
  }

  clear(): void {
    this.spans.length = 0;
  }

  async flushToExecution(workflows: ReachWorkflowClient, executionId: string): Promise<number> {
    if (!this.spans.length) return 0;
    const pending = this.spans.splice(0, this.spans.length);
    let sent = 0;
    for (let i = 0; i < pending.length; i += 64) {
      const batch = pending.slice(i, i + 64);
      await workflows.appendClientSpans(executionId, batch);
      sent += batch.length;
    }
    return sent;
  }
}
